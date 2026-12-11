package com.example.inference

import com.example.audio.PiperTtsManager
import com.example.audio.WhisperVoiceManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ResourceCoordinatorSnapshot(
    val availableRamMb: Long?,
    val isLowMemory: Boolean,
    val qwenLoaded: Boolean,
    val whisperLoaded: Boolean,
    val piperLoaded: Boolean,
    val lastEvictionNote: String? = null,
)

/**
 * Coordenador central de memória RAM entre Qwen3.5 (llama.cpp), Whisper (.bin) e Piper TTS (.onnx).
 * Descarrega motores secundários ociosos automaticamente quando há pressão de RAM no dispositivo (ex.: 6 GB RAM).
 */
class EngineResourceCoordinator(
    private val telemetryCollector: HardwareTelemetryCollector,
    private val inferenceEngine: InferenceEngine,
    private val whisperVoiceManager: WhisperVoiceManager? = null,
    private val piperTtsManager: PiperTtsManager? = null,
) {
    private val _snapshot = MutableStateFlow(buildSnapshot(null))
    val snapshot: StateFlow<ResourceCoordinatorSnapshot> = _snapshot.asStateFlow()

    private fun buildSnapshot(note: String?): ResourceCoordinatorSnapshot {
        val hw = telemetryCollector.collect()
        return ResourceCoordinatorSnapshot(
            availableRamMb = hw.availableRamMb,
            isLowMemory = hw.isLowMemory,
            qwenLoaded = inferenceEngine.getDiagnostics().isModelLoaded,
            whisperLoaded = whisperVoiceManager?.state?.value?.isModelLoadedInRam ?: false,
            piperLoaded = piperTtsManager?.state?.value?.isSessionLoaded ?: false,
            lastEvictionNote = note,
        )
    }

    fun collectSnapshot(note: String? = _snapshot.value.lastEvictionNote): ResourceCoordinatorSnapshot =
        buildSnapshot(note).also { _snapshot.value = it }

    /**
     * Chamado antes de carregar o Qwen3.5 GGUF: se RAM disponível estiver abaixo do limiar seguro,
     * descarrega sessões secundárias ociosas (Whisper / Piper) para evitar OOM killer.
     */
    fun prepareForPrimaryLlmLoad(minRecommendedRamMb: Long = 1800L): ResourceCoordinatorSnapshot {
        val hw = telemetryCollector.collect()
        val freed = mutableListOf<String>()
        if (hw.isLowMemory || (hw.availableRamMb != null && hw.availableRamMb < minRecommendedRamMb)) {
            val wState = whisperVoiceManager?.state?.value
            if (wState?.isModelLoadedInRam == true && !wState.isRecording && !wState.isTranscribing) {
                whisperVoiceManager.releaseLoadedModel()
                freed.add("Whisper")
            }
            val pState = piperTtsManager?.state?.value
            if (pState?.isSessionLoaded == true && !pState.isSpeaking) {
                piperTtsManager.unload()
                freed.add("Piper TTS")
            }
        }
        val note = if (freed.isNotEmpty()) {
            "Pressão de RAM (${hw.availableRamMb ?: "?"} MB livres): ${freed.joinToString(" + ")} descarregados antes do Qwen3.5."
        } else {
            null
        }
        return collectSnapshot(note)
    }

    /**
     * Chamado antes de usar voz (Whisper) ou fala (Piper): libera o motor secundário oposto caso a RAM esteja apertada.
     */
    fun ensureSecondaryHeadroom(forWhisper: Boolean, minRamMb: Long = 1000L): ResourceCoordinatorSnapshot {
        val hw = telemetryCollector.collect()
        val freed = mutableListOf<String>()
        if (hw.isLowMemory || (hw.availableRamMb != null && hw.availableRamMb < minRamMb)) {
            if (forWhisper) {
                val pState = piperTtsManager?.state?.value
                if (pState?.isSessionLoaded == true && !pState.isSpeaking) {
                    piperTtsManager.unload()
                    freed.add("Piper TTS")
                }
            } else {
                val wState = whisperVoiceManager?.state?.value
                if (wState?.isModelLoadedInRam == true && !wState.isRecording && !wState.isTranscribing) {
                    whisperVoiceManager.releaseLoadedModel()
                    freed.add("Whisper")
                }
            }
        }
        val note = if (freed.isNotEmpty()) {
            "Memória liberada (${freed.joinToString(", ")}) para execução de áudio local."
        } else {
            null
        }
        return collectSnapshot(note)
    }
}
