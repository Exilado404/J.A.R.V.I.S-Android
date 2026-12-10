package com.example.inference

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/**
 * Implementação honesta quando nenhum runtime nativo funcional está disponível na compilação atual.
 * Nunca fabrica respostas simuladas nem aciona APIs externas.
 */
class UnavailableInferenceEngine(
    reason: String = DEFAULT_REASON,
    causeDetails: String? = DEFAULT_CAUSE_DETAILS,
) : InferenceEngine {

    private val defaultError = InferenceError(
        code = InferenceErrorCode.NATIVE_RUNTIME_NOT_AVAILABLE,
        message = reason,
        recoverable = false,
        causeDetails = causeDetails,
    )

    override val backendType: InferenceBackendType = InferenceBackendType.UNAVAILABLE

    private val _state = MutableStateFlow(EngineState.UNAVAILABLE)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private val _diagnostics = MutableStateFlow(
        EngineDiagnostics(
            engineId = "unavailable_runtime",
            engineName = "Nenhum runtime nativo disponível",
            backendType = InferenceBackendType.UNAVAILABLE,
            state = EngineState.UNAVAILABLE,
            isNativeLibraryLoaded = false,
            activeModelPath = null,
            isModelLoaded = false,
            lastError = defaultError,
            hardwareTelemetryNote = "Não medido",
        ),
    )
    override val diagnostics: StateFlow<EngineDiagnostics> = _diagnostics.asStateFlow()

    override suspend fun checkAvailability(): EngineAvailability {
        return EngineAvailability(
            isAvailable = false,
            reason = defaultError.message,
            error = defaultError,
        )
    }

    override suspend fun load(model: ModelConfig): Result<Unit> {
        _diagnostics.value = _diagnostics.value.copy(
            activeModelPath = model.modelPath.ifBlank { null },
            isModelLoaded = false,
            lastError = defaultError,
        )
        return Result.failure(IllegalStateException(defaultError.message))
    }

    override fun generate(
        messages: List<PromptMessage>,
        parameters: GenerationParameters,
    ): Flow<InferenceChunk> = flow {
        emit(InferenceChunk.Error(defaultError))
    }

    override suspend fun cancelGeneration() {
        // Nenhuma geração ativa quando o runtime nativo não está disponível.
    }

    override suspend fun unload(): Result<Unit> {
        return Result.success(Unit)
    }

    override fun getDiagnostics(): EngineDiagnostics = _diagnostics.value

    companion object {
        const val DEFAULT_REASON =
            "Runtime nativo de inferência (llama.cpp JNI/arm64-v8a) não disponível nesta compilação."
        const val DEFAULT_CAUSE_DETAILS =
            "A integração nativa do modelo Qwen3.5-4B (GGUF) será acoplada na Etapa 4."
    }
}
