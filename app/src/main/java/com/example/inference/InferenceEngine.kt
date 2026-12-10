package com.example.inference

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Contrato independente do provedor de IA.
 * Permite trocar backends (ex.: LlamaCppAndroidEngine via JNI/NDK, motores de teste ou fallback indisponível)
 * através de InferenceEngineFactory sem acoplar o AgentRuntime ou a interface Compose.
 */
interface InferenceEngine {
    val backendType: InferenceBackendType
    val state: StateFlow<EngineState>
    val diagnostics: StateFlow<EngineDiagnostics>

    suspend fun checkAvailability(): EngineAvailability

    suspend fun load(model: ModelConfig): Result<Unit>

    fun generate(
        messages: List<PromptMessage>,
        parameters: GenerationParameters,
    ): Flow<InferenceChunk>

    suspend fun cancelGeneration()

    suspend fun unload(): Result<Unit>

    fun getDiagnostics(): EngineDiagnostics
}
