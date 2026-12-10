package com.example.inference

import android.content.Context

interface NativeRuntimeProbe {
    fun isNativeRuntimeAvailable(): Boolean
    fun unavailabilityReason(): String
}

interface InferenceEngineFactory {
    fun create(preferredBackend: InferenceBackendType = InferenceBackendType.AUTO): InferenceEngine
}

class DefaultInferenceEngineFactory(
    private val context: Context? = null,
    private val nativeRuntimeProbe: NativeRuntimeProbe? = null,
    private val nativeEngineProvider: (() -> InferenceEngine)? = null,
) : InferenceEngineFactory {

    override fun create(preferredBackend: InferenceBackendType): InferenceEngine {
        return when (preferredBackend) {
            InferenceBackendType.UNAVAILABLE -> UnavailableInferenceEngine(
                reason = nativeRuntimeProbe?.unavailabilityReason()
                    ?: "Motor desabilitado por configuração.",
            )
            InferenceBackendType.AUTO, InferenceBackendType.LLAMA_CPP_NATIVE -> {
                if (nativeRuntimeProbe != null) {
                    return if (nativeRuntimeProbe.isNativeRuntimeAvailable() && nativeEngineProvider != null) {
                        nativeEngineProvider.invoke()
                    } else {
                        UnavailableInferenceEngine(reason = nativeRuntimeProbe.unavailabilityReason())
                    }
                }
                if (context == null) {
                    return UnavailableInferenceEngine(
                        reason = "Biblioteca nativa llama.cpp ausente neste ambiente.",
                    )
                }
                val bridge = LlamaAndroidBridge(context.applicationContext)
                val probe = bridge.probeNativeSupport()
                if (!probe.isAvailable) {
                    UnavailableInferenceEngine(reason = probe.reason)
                } else {
                    LlamaCppInferenceEngine(
                        context = context.applicationContext,
                        bridge = bridge,
                    )
                }
            }
        }
    }
}
