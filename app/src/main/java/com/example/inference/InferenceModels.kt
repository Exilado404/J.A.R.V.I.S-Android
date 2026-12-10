package com.example.inference

enum class InferenceBackendType(val labelPtBr: String) {
    AUTO("Automático"),
    LLAMA_CPP_NATIVE("llama.cpp Nativo (ARM64 JNI)"),
    UNAVAILABLE("Sem backend nativo"),
}

enum class EngineState(val labelPtBr: String) {
    UNAVAILABLE("Indisponível"),
    NOT_LOADED("Não carregado"),
    LOADING("Carregando modelo"),
    READY("Pronto"),
    GENERATING("Gerando"),
    CANCELLING("Cancelando"),
    UNLOADING("Descarregando"),
    ERROR("Erro"),
}

enum class InferenceErrorCode {
    NATIVE_RUNTIME_NOT_AVAILABLE,
    MODEL_PATH_EMPTY,
    MODEL_FILE_NOT_FOUND,
    INVALID_GGUF_MODEL,
    MODEL_NOT_LOADED,
    INSUFFICIENT_MEMORY,
    CONTEXT_OVERFLOW,
    GENERATION_CANCELLED,
    INTERNAL_ENGINE_ERROR,
}

data class InferenceError(
    val code: InferenceErrorCode,
    val message: String,
    val recoverable: Boolean = true,
    val causeDetails: String? = null,
)

data class EngineAvailability(
    val isAvailable: Boolean,
    val reason: String,
    val error: InferenceError? = null,
)

data class ModelConfig(
    val modelPath: String,
    val contextLength: Int = 2048,
    val threads: Int = 4,
    val temperature: Float = 0.7f,
    val maxTokens: Int = 512,
    val enableThinking: Boolean = false,
    val useMmap: Boolean = true,
)

data class GenerationParameters(
    val temperature: Float = 0.7f,
    val maxTokens: Int = 512,
    val contextLength: Int = 2048,
    val threads: Int = 4,
    val enableThinking: Boolean = false,
    val modelPath: String = "",
    val conversationId: String = "",
    val stopSequences: List<String> = emptyList(),
) {
    companion object {
        fun fromConfig(config: ModelConfig, conversationId: String = ""): GenerationParameters =
            GenerationParameters(
                temperature = config.temperature,
                maxTokens = config.maxTokens,
                contextLength = config.contextLength,
                threads = config.threads,
                enableThinking = config.enableThinking,
                modelPath = config.modelPath,
                conversationId = conversationId,
            )
    }
}

data class PromptMessage(
    val role: String,
    val content: String,
)

data class InferenceRequest(
    val conversationId: String,
    val messages: List<PromptMessage>,
    val config: ModelConfig,
)

sealed interface InferenceChunk {
    data class Token(val text: String) : InferenceChunk
    data class Completed(val finishReason: String) : InferenceChunk
    data object Cancelled : InferenceChunk
    data class Error(val error: InferenceError) : InferenceChunk
}

data class EngineMetrics(
    val loadTimeMs: Long? = null,
    val lastTtftMs: Long? = null,
    val lastGenerationDurationMs: Long? = null,
    val lastGeneratedTokens: Int? = null,
    val lastTokensPerSecond: Double? = null,
    val supportsThinking: Boolean = false,
    val activeArchitecture: String? = null,
    val effectiveThreads: Int? = null,
    val contextLength: Int? = null,
)

data class EngineDiagnostics(
    val engineId: String,
    val engineName: String,
    val backendType: InferenceBackendType,
    val state: EngineState,
    val isNativeLibraryLoaded: Boolean,
    val activeModelPath: String?,
    val isModelLoaded: Boolean,
    val lastError: InferenceError?,
    val hardwareTelemetryNote: String,
    val metrics: EngineMetrics = EngineMetrics(),
)
