package com.example.inference

import android.content.Context
import android.net.Uri
import android.os.Build
import com.example.models.GgufParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.nehuatl.llamacpp.LlamaAndroid
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

interface NativeLlamaBridge {
    fun probeNativeSupport(): EngineAvailability
    fun startEngine(params: Map<String, Any>, onToken: (String) -> Unit): Map<String, Any>?
    suspend fun formatChat(contextId: Int, messages: List<Map<String, Any>>, template: String): String?
    fun launchCompletion(contextId: Int, params: Map<String, Any>): Map<String, Any>?
    suspend fun stopCompletion(contextId: Int)
    fun releaseContext(contextId: Int)
}

class LlamaAndroidBridge(
    context: Context,
) : NativeLlamaBridge {
    private val appContext = context.applicationContext
    @Volatile
    private var llamaAndroid: LlamaAndroid? = null
    private val initLock = Any()

    private fun getOrCreateClient(): LlamaAndroid? {
        llamaAndroid?.let { return it }
        return synchronized(initLock) {
            llamaAndroid ?: runCatching {
                LlamaAndroid(appContext.contentResolver).also {
                    it.setContextLimit(1)
                    llamaAndroid = it
                }
            }.getOrNull()
        }
    }

    override fun probeNativeSupport(): EngineAvailability {
        val abis = Build.SUPPORTED_ABIS.toList()
        val hasSupportedAbi = abis.any { it == "arm64-v8a" || it == "x86_64" }
        if (!hasSupportedAbi) {
            return EngineAvailability(
                isAvailable = false,
                reason = "ABI do dispositivo (${abis.joinToString()}) não suporta bibliotecas nativas ARM64/x86_64 do llama.cpp.",
                error = InferenceError(
                    code = InferenceErrorCode.NATIVE_RUNTIME_NOT_AVAILABLE,
                    message = "Arquitetura CPU incompatível para llama.cpp 64 bits.",
                    recoverable = false,
                ),
            )
        }
        return try {
            val client = getOrCreateClient()
            if (client == null) {
                EngineAvailability(
                    isAvailable = false,
                    reason = "Não foi possível inicializar a biblioteca nativa librnllama.so neste ambiente.",
                    error = InferenceError(
                        code = InferenceErrorCode.NATIVE_RUNTIME_NOT_AVAILABLE,
                        message = "Biblioteca nativa llama.cpp não carregada.",
                        recoverable = false,
                    ),
                )
            } else {
                EngineAvailability(
                    isAvailable = true,
                    reason = "Runtime nativo llama.cpp ARM64 disponível.",
                )
            }
        } catch (t: Throwable) {
            EngineAvailability(
                isAvailable = false,
                reason = "Biblioteca nativa llama.cpp indisponível neste ambiente (${t::class.java.simpleName}).",
                error = InferenceError(
                    code = InferenceErrorCode.NATIVE_RUNTIME_NOT_AVAILABLE,
                    message = t.message ?: "Falha ao carregar JNI llama.cpp.",
                    recoverable = false,
                ),
            )
        }
    }

    override fun startEngine(params: Map<String, Any>, onToken: (String) -> Unit): Map<String, Any>? {
        val client = getOrCreateClient() ?: return null
        return client.startEngine(params, onToken)
    }

    override suspend fun formatChat(
        contextId: Int,
        messages: List<Map<String, Any>>,
        template: String,
    ): String? {
        val client = getOrCreateClient() ?: return null
        var formatted: String? = null
        client.getFormattedChat(contextId, messages, template).collect { formatted = it }
        return formatted
    }

    override fun launchCompletion(contextId: Int, params: Map<String, Any>): Map<String, Any>? {
        val client = getOrCreateClient() ?: return null
        return client.launchCompletion(contextId, params)
    }

    override suspend fun stopCompletion(contextId: Int) {
        getOrCreateClient()?.stopCompletion(contextId)
    }

    override fun releaseContext(contextId: Int) {
        getOrCreateClient()?.releaseContext(contextId)
    }
}

class LlamaCppInferenceEngine(
    private val context: Context,
    private val bridge: NativeLlamaBridge = LlamaAndroidBridge(context),
    private val telemetryCollector: HardwareTelemetryCollector = HardwareTelemetryCollector(context),
) : InferenceEngine {

    override val backendType: InferenceBackendType = InferenceBackendType.LLAMA_CPP_NATIVE

    private val engineMutex = Mutex()
    private var activeContextId: Int? = null
    private var activeConfig: ModelConfig? = null
    private var activeArchitecture: String? = null
    private var supportsThinking: Boolean = false
    private val cancelRequested = AtomicBoolean(false)
    private val activeGenerations = AtomicInteger(0)

    @Volatile
    private var tokenListener: ((String) -> Unit)? = null

    private val _state = MutableStateFlow(EngineState.NOT_LOADED)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _diagnostics = MutableStateFlow(
        EngineDiagnostics(
            engineId = "llama-cpp-android-v0.4",
            engineName = "llama.cpp ARM64 (Qwen3.5/GGUF)",
            backendType = backendType,
            state = EngineState.NOT_LOADED,
            isNativeLibraryLoaded = false,
            activeModelPath = null,
            isModelLoaded = false,
            lastError = null,
            hardwareTelemetryNote = "Motor aguardando seleção e carregamento de modelo GGUF.",
        ),
    )
    override val diagnostics: StateFlow<EngineDiagnostics> = _diagnostics.asStateFlow()

    override suspend fun checkAvailability(): EngineAvailability = withContext(Dispatchers.IO) {
        val nativeProbe = bridge.probeNativeSupport()
        if (!nativeProbe.isAvailable) {
            updateDiagnostics(
                state = EngineState.UNAVAILABLE,
                isNativeLoaded = false,
                lastError = nativeProbe.error,
                note = nativeProbe.reason,
            )
            return@withContext nativeProbe
        }
        if (_state.value == EngineState.UNAVAILABLE) {
            updateDiagnostics(
                state = EngineState.NOT_LOADED,
                isNativeLoaded = true,
                lastError = null,
                note = nativeProbe.reason,
            )
        }
        nativeProbe
    }

    override suspend fun load(model: ModelConfig): Result<Unit> = withContext(Dispatchers.IO) {
        engineMutex.withLock {
            val availability = bridge.probeNativeSupport()
            if (!availability.isAvailable) {
                updateDiagnostics(
                    state = EngineState.UNAVAILABLE,
                    isNativeLoaded = false,
                    lastError = availability.error,
                    note = availability.reason,
                )
                return@withContext Result.failure(IllegalStateException(availability.reason))
            }

            if (model.modelPath.isBlank()) {
                val err = InferenceError(
                    code = InferenceErrorCode.MODEL_PATH_EMPTY,
                    message = "Nenhum modelo GGUF configurado. Importe ou selecione um arquivo na tela Modelos.",
                )
                updateDiagnostics(state = EngineState.NOT_LOADED, isNativeLoaded = true, lastError = err)
                return@withContext Result.failure(IllegalArgumentException(err.message))
            }

            val file = File(model.modelPath)
            if (!file.exists() || !file.isFile) {
                val err = InferenceError(
                    code = InferenceErrorCode.MODEL_FILE_NOT_FOUND,
                    message = "Arquivo do modelo não encontrado em: ${model.modelPath}",
                )
                updateDiagnostics(state = EngineState.ERROR, isNativeLoaded = true, lastError = err)
                return@withContext Result.failure(IllegalStateException(err.message))
            }

            val ggufInfo = GgufParser.parse(file)
            if (!ggufInfo.isStructurallyValid) {
                val err = InferenceError(
                    code = InferenceErrorCode.INVALID_GGUF_MODEL,
                    message = ggufInfo.failureReason ?: "Arquivo GGUF inválido ou corrompido.",
                )
                updateDiagnostics(state = EngineState.ERROR, isNativeLoaded = true, lastError = err)
                return@withContext Result.failure(IllegalArgumentException(err.message))
            }

            if (activeGenerations.get() > 0) {
                cancelGeneration()
                var waitedMs = 0L
                while (activeGenerations.get() > 0 && waitedMs < UNLOAD_WAIT_TIMEOUT_MS) {
                    delay(25L)
                    waitedMs += 25L
                }
                if (activeGenerations.get() > 0) {
                    return@withContext Result.failure(
                        IllegalStateException("Aguarde a conclusão ou cancelamento da geração ativa antes de trocar o modelo."),
                    )
                }
            }

            activeContextId?.let { existingId ->
                runCatching { bridge.releaseContext(existingId) }
                activeContextId = null
            }

            updateDiagnostics(
                state = EngineState.LOADING,
                isNativeLoaded = true,
                activeModelPath = file.absolutePath,
                isModelLoaded = false,
                lastError = null,
                note = telemetryCollector.buildMemoryAdvisory(file.length(), model.contextLength),
            )

            val effectiveThreads = if (model.threads <= 0) 4 else model.threads.coerceIn(1, 8)
            val effectiveCtx = model.contextLength.coerceIn(512, 16384)
            val startMs = System.currentTimeMillis()
            val params = mapOf<String, Any>(
                "model" to Uri.fromFile(file).toString(),
                "n_ctx" to effectiveCtx,
                "n_batch" to 512,
                "n_threads" to effectiveThreads,
                "n_gpu_layers" to 0,
                "use_mmap" to model.useMmap,
                "use_mlock" to false,
                "embedding" to false,
                "vocab_only" to false,
            )

            val resultMap = runCatching {
                bridge.startEngine(params) { token ->
                    tokenListener?.invoke(token)
                }
            }.getOrNull()

            if (resultMap == null || resultMap["contextId"] !is Number) {
                val err = InferenceError(
                    code = InferenceErrorCode.INTERNAL_ENGINE_ERROR,
                    message = "Falha ao carregar contexto llama.cpp para '${file.name}'. Verifique memória disponível e formato GGUF.",
                )
                updateDiagnostics(
                    state = EngineState.ERROR,
                    isNativeLoaded = true,
                    activeModelPath = file.absolutePath,
                    isModelLoaded = false,
                    lastError = err,
                )
                return@withContext Result.failure(IllegalStateException(err.message))
            }

            val contextId = (resultMap["contextId"] as Number).toInt()
            val loadTimeMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            activeContextId = contextId
            activeConfig = model.copy(contextLength = effectiveCtx, threads = effectiveThreads)
            activeArchitecture = ggufInfo.architecture
            supportsThinking = ggufInfo.supportsThinkingHint

            val snap = telemetryCollector.collect()
            val newMetrics = _diagnostics.value.metrics.copy(
                loadTimeMs = loadTimeMs,
                supportsThinking = supportsThinking,
                activeArchitecture = ggufInfo.architecture,
                effectiveThreads = effectiveThreads,
                contextLength = effectiveCtx,
            )
            updateDiagnostics(
                state = EngineState.READY,
                isNativeLoaded = true,
                activeModelPath = file.absolutePath,
                isModelLoaded = true,
                lastError = null,
                note = "Carregado em ${loadTimeMs} ms • CPU ARM64 (${effectiveThreads} threads, mmap=${model.useMmap}) • RAM livre: ${snap.availableRamMb ?: "?"} MB",
                metrics = newMetrics,
            )
            Result.success(Unit)
        }
    }

    override fun generate(
        messages: List<PromptMessage>,
        parameters: GenerationParameters,
    ): Flow<InferenceChunk> = flow {
        val availability = checkAvailability()
        if (!availability.isAvailable) {
            emit(
                InferenceChunk.Error(
                    availability.error ?: InferenceError(
                        code = InferenceErrorCode.NATIVE_RUNTIME_NOT_AVAILABLE,
                        message = availability.reason,
                        recoverable = false,
                    ),
                ),
            )
            return@flow
        }

        val targetPath = parameters.modelPath.ifBlank { activeConfig?.modelPath.orEmpty() }
        if (targetPath.isBlank()) {
            val err = InferenceError(
                code = InferenceErrorCode.MODEL_NOT_LOADED,
                message = "Nenhum modelo GGUF selecionado. Importe e ative um modelo na tela Modelos.",
            )
            emit(InferenceChunk.Error(err))
            return@flow
        }

        val targetCtx = parameters.contextLength.coerceIn(512, MAX_CONTEXT_LENGTH)
        val effectiveThreads = if (parameters.threads <= 0) 4 else parameters.threads.coerceIn(1, 8)
        val needsLoad = activeContextId == null ||
            activeConfig?.modelPath != targetPath ||
            activeConfig?.contextLength != targetCtx ||
            activeConfig?.threads != effectiveThreads

        if (needsLoad) {
            val loadRes = load(
                ModelConfig(
                    modelPath = targetPath,
                    contextLength = targetCtx,
                    threads = effectiveThreads,
                    temperature = parameters.temperature,
                    maxTokens = parameters.maxTokens,
                    enableThinking = parameters.enableThinking,
                ),
            )
            if (loadRes.isFailure) {
                emit(
                    InferenceChunk.Error(
                        _diagnostics.value.lastError ?: InferenceError(
                            code = InferenceErrorCode.MODEL_NOT_LOADED,
                            message = loadRes.exceptionOrNull()?.message ?: "Falha ao carregar modelo.",
                        ),
                    ),
                )
                return@flow
            }
        }

        val contextId = activeContextId ?: run {
            emit(
                InferenceChunk.Error(
                    InferenceError(
                        code = InferenceErrorCode.MODEL_NOT_LOADED,
                        message = "Contexto llama.cpp não inicializado.",
                    ),
                ),
            )
            return@flow
        }

        cancelRequested.set(false)
        updateDiagnostics(state = EngineState.GENERATING, isNativeLoaded = true, isModelLoaded = true)

        val trimmedMessages = trimMessagesForContext(messages, parameters.contextLength, parameters.maxTokens)
        val formattedPrompt = buildPromptForContext(contextId, trimmedMessages, parameters.enableThinking)

        val tokenChannel = Channel<String>(Channel.UNLIMITED)
        tokenListener = { token ->
            tokenChannel.trySend(token)
        }

        val startMs = System.currentTimeMillis()
        var firstTokenMs: Long? = null
        var emittedChars = 0
        var emittedChunks = 0
        var completionResult: Map<String, Any>? = null
        var completionFailure: Throwable? = null

        activeGenerations.incrementAndGet()
        try {
            coroutineScope {
                val job = launch(Dispatchers.IO) {
                    try {
                        val effectiveThreads = if (parameters.threads <= 0) 4 else parameters.threads.coerceIn(1, 8)
                        val stopList = (parameters.stopSequences + listOf("<|im_end|>", "<|endoftext|>")).distinct()
                        val params = mapOf<String, Any>(
                            "prompt" to formattedPrompt,
                            "temperature" to parameters.temperature.toDouble(),
                            "n_threads" to effectiveThreads,
                            "n_predict" to parameters.maxTokens.coerceIn(32, 4096),
                            "top_k" to 40,
                            "top_p" to 0.9,
                            "min_p" to 0.05,
                            "penalty_repeat" to 1.08,
                            "stop" to stopList,
                            "ignore_eos" to false,
                            "emit_partial_completion" to true,
                        )
                        completionResult = bridge.launchCompletion(contextId, params)
                    } catch (t: Throwable) {
                        completionFailure = t
                    } finally {
                        tokenChannel.close()
                    }
                }

                for (token in tokenChannel) {
                    if (cancelRequested.get()) break
                    if (firstTokenMs == null) {
                        firstTokenMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    }
                    emittedChunks += 1
                    emittedChars += token.length
                    emit(InferenceChunk.Token(token))
                }
                job.join()
            }

            if (cancelRequested.get()) {
                updateDiagnostics(state = EngineState.READY, isNativeLoaded = true, isModelLoaded = true)
                emit(InferenceChunk.Cancelled)
                return@flow
            }

            if (completionFailure != null) {
                val err = InferenceError(
                    code = InferenceErrorCode.INTERNAL_ENGINE_ERROR,
                    message = completionFailure?.message ?: "Erro durante inferência local.",
                )
                updateDiagnostics(state = EngineState.ERROR, isNativeLoaded = true, isModelLoaded = true, lastError = err)
                emit(InferenceChunk.Error(err))
                return@flow
            }

            val totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val resultText = completionResult?.get("text") as? String
            if (emittedChunks == 0 && !resultText.isNullOrEmpty()) {
                firstTokenMs = totalMs
                emit(InferenceChunk.Token(resultText))
            }

            val predictedTokens = (completionResult?.get("tokens_predicted") as? Number)?.toInt()
                ?: maxOf(1, emittedChunks)
            val tps = (completionResult?.get("timings") as? Map<*, *>)
                ?.let { (it["predicted_per_second"] as? Number)?.toDouble() }
                ?: (predictedTokens.toDouble() / (totalMs.toDouble() / 1000.0))

            val snap = telemetryCollector.collect()
            val updatedMetrics = _diagnostics.value.metrics.copy(
                lastTtftMs = firstTokenMs ?: totalMs,
                lastGenerationDurationMs = totalMs,
                lastGeneratedTokens = predictedTokens,
                lastTokensPerSecond = tps,
            )
            updateDiagnostics(
                state = EngineState.READY,
                isNativeLoaded = true,
                isModelLoaded = true,
                lastError = null,
                note = String.format(
                    java.util.Locale.US,
                    "Última resposta: %d tokens em %d ms (%.1f tok/s, TTFT %d ms) • RAM livre: %s MB",
                    predictedTokens,
                    totalMs,
                    tps,
                    firstTokenMs ?: totalMs,
                    snap.availableRamMb?.toString() ?: "?",
                ),
                metrics = updatedMetrics,
            )
            emit(InferenceChunk.Completed(finishReason = "stop"))
        } catch (ce: CancellationException) {
            cancelRequested.set(true)
            runCatching { bridge.stopCompletion(contextId) }
            updateDiagnostics(state = EngineState.READY, isNativeLoaded = true, isModelLoaded = true)
            throw ce
        } finally {
            tokenListener = null
            activeGenerations.decrementAndGet()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun cancelGeneration() {
        cancelRequested.set(true)
        val ctxId = activeContextId ?: return
        _state.value = EngineState.CANCELLING
        runCatching { bridge.stopCompletion(ctxId) }
        updateDiagnostics(
            state = EngineState.READY,
            isNativeLoaded = true,
            isModelLoaded = activeContextId != null,
        )
    }

    override suspend fun unload(): Result<Unit> = withContext(Dispatchers.IO) {
        if (activeGenerations.get() > 0) {
            cancelGeneration()
            var waitedMs = 0L
            while (activeGenerations.get() > 0 && waitedMs < UNLOAD_WAIT_TIMEOUT_MS) {
                delay(25L)
                waitedMs += 25L
            }
            if (activeGenerations.get() > 0) {
                return@withContext Result.failure(
                    IllegalStateException("Geração ativa não encerrou a tempo para descarregar o contexto com segurança."),
                )
            }
        }
        engineMutex.withLock {
            _state.value = EngineState.UNLOADING
            activeContextId?.let { id ->
                runCatching { bridge.releaseContext(id) }
            }
            activeContextId = null
            activeConfig = null
            updateDiagnostics(
                state = EngineState.NOT_LOADED,
                isNativeLoaded = true,
                activeModelPath = null,
                isModelLoaded = false,
                lastError = null,
                note = "Modelo descarregado da memória.",
            )
            Result.success(Unit)
        }
    }

    override fun getDiagnostics(): EngineDiagnostics = _diagnostics.value

    private suspend fun buildPromptForContext(
        contextId: Int,
        messages: List<PromptMessage>,
        enableThinking: Boolean,
    ): String {
        val mapped = messages.map { msg ->
            mapOf("role" to msg.role, "content" to msg.content)
        }
        val nativeFormatted = runCatching {
            bridge.formatChat(contextId, mapped, "")
        }.getOrNull()

        if (!nativeFormatted.isNullOrBlank()) {
            return if (!enableThinking && supportsThinking && !nativeFormatted.contains("<think>") && !nativeFormatted.contains("/no_think")) {
                if (nativeFormatted.endsWith("<|im_start|>assistant\n") || nativeFormatted.endsWith("<|im_start|>assistant")) {
                    nativeFormatted.trimEnd('\n') + "\n<think>\n</think>\n"
                } else {
                    nativeFormatted + "\n<think>\n</think>\n"
                }
            } else {
                nativeFormatted
            }
        }

        // Fallback seguro ChatML compatível com Qwen2.5/Qwen3/Qwen3.5
        return buildString {
            messages.forEach { msg ->
                append("<|im_start|>").append(msg.role).append('\n')
                append(msg.content).append("<|im_end|>\n")
            }
            append("<|im_start|>assistant\n")
            if (!enableThinking && supportsThinking) {
                append("<think>\n</think>\n")
            }
        }
    }

    internal fun trimMessagesForContext(
        messages: List<PromptMessage>,
        contextLength: Int,
        maxOutputTokens: Int,
    ): List<PromptMessage> {
        if (messages.isEmpty()) return emptyList()
        val promptTokenBudget = maxOf(256, contextLength - maxOutputTokens - 128)
        val approxCharBudget = promptTokenBudget * 3
        val systemMessages = messages.filter { it.role.equals("system", ignoreCase = true) }
        val nonSystem = messages.filterNot { it.role.equals("system", ignoreCase = true) }

        var usedChars = systemMessages.sumOf { it.content.length + 32 }
        val keptReversed = mutableListOf<PromptMessage>()
        for (msg in nonSystem.asReversed()) {
            val cost = msg.content.length + 32
            if (keptReversed.isNotEmpty() && usedChars + cost > approxCharBudget) {
                break
            }
            keptReversed.add(msg)
            usedChars += cost
        }
        return systemMessages + keptReversed.asReversed()
    }

    private fun updateDiagnostics(
        state: EngineState,
        isNativeLoaded: Boolean = _diagnostics.value.isNativeLibraryLoaded,
        activeModelPath: String? = _diagnostics.value.activeModelPath,
        isModelLoaded: Boolean = _diagnostics.value.isModelLoaded,
        lastError: InferenceError? = _diagnostics.value.lastError,
        note: String = _diagnostics.value.hardwareTelemetryNote,
        metrics: EngineMetrics = _diagnostics.value.metrics,
    ) {
        _state.value = state
        _diagnostics.value = _diagnostics.value.copy(
            state = state,
            isNativeLibraryLoaded = isNativeLoaded,
            activeModelPath = activeModelPath,
            isModelLoaded = isModelLoaded,
            lastError = lastError,
            hardwareTelemetryNote = note,
            metrics = metrics,
        )
    }

    companion object {
        const val MAX_CONTEXT_LENGTH = 16384
        private const val UNLOAD_WAIT_TIMEOUT_MS = 5000L
    }
}
