package com.example.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import dev.ffmpegkit.whisper.Whisper
import dev.ffmpegkit.whisper.WhisperConfig
import dev.ffmpegkit.whisper.WhisperModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class WhisperModelInfo(
    val fileName: String,
    val absolutePath: String,
    val sizeBytes: Long,
    val variantLabel: String = inferVariantLabel(fileName, sizeBytes),
) {
    companion object {
        fun inferVariantLabel(name: String, bytes: Long): String {
            val lower = name.lowercase()
            return when {
                lower.contains("tiny") -> "Tiny"
                lower.contains("base") -> "Base"
                lower.contains("small") -> "Small"
                lower.contains("medium") -> "Medium"
                bytes in 1L..95_000_000L -> "Tiny (~${bytes / (1024L * 1024L)} MB)"
                bytes in 95_000_001L..250_000_000L -> "Base (~${bytes / (1024L * 1024L)} MB)"
                else -> "GGML (${bytes / (1024L * 1024L)} MB)"
            }
        }
    }
}

data class WhisperVoiceState(
    val models: List<WhisperModelInfo> = emptyList(),
    val activeModelPath: String? = null,
    val isModelLoadedInRam: Boolean = false,
    val isRecording: Boolean = false,
    val isTranscribing: Boolean = false,
    val lastError: String? = null,
    val systemInfo: String? = null,
)

/**
 * Gerenciador offline de captura de voz (AudioRecord PCM 16 kHz WAV) e transcrição local via whisper-android.
 * Requer que o usuário importe um modelo Whisper GGML (.bin) e conceda RECORD_AUDIO em tempo de execução.
 */
class WhisperVoiceManager(context: Context) {
    private val appContext = context.applicationContext
    private val whisperDir = File(appContext.filesDir, "whisper").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(refreshModelsSnapshot())
    val state: StateFlow<WhisperVoiceState> = _state.asStateFlow()

    @Volatile
    private var loadedModel: WhisperModel? = null
    @Volatile
    private var loadedModelPath: String? = null
    @Volatile
    private var activeRecorder: AudioRecord? = null
    @Volatile
    private var recordingJob: Job? = null
    @Volatile
    private var transcriptionJob: Job? = null
    @Volatile
    private var activeWavFile: File? = null

    private fun refreshModelsSnapshot(
        current: WhisperVoiceState = WhisperVoiceState(),
    ): WhisperVoiceState {
        val list = whisperDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".bin", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            ?.map { WhisperModelInfo(it.name, it.absolutePath, it.length()) }
            .orEmpty()
        val active = current.activeModelPath?.takeIf { path -> list.any { it.absolutePath == path } }
            ?: list.firstOrNull()?.absolutePath
        val sysInfo = runCatching { Whisper.getSystemInfo() }.getOrNull()
        return current.copy(
            models = list,
            activeModelPath = active,
            isModelLoadedInRam = loadedModel != null,
            systemInfo = sysInfo,
        )
    }

    fun refreshModels() {
        _state.value = refreshModelsSnapshot(_state.value)
    }

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    suspend fun importWhisperModel(uri: Uri): Result<WhisperModelInfo> = withContext(Dispatchers.IO) {
        val fileName = resolveFileName(uri).ifBlank { "whisper-model.bin" }
        if (!fileName.endsWith(".bin", ignoreCase = true)) {
            return@withContext Result.failure(
                IllegalArgumentException("Selecione um arquivo GGML Whisper (.bin), ex.: ggml-tiny-q5_1.bin ou ggml-base.bin."),
            )
        }
        val partFile = File(whisperDir, "$fileName.part")
        val targetFile = File(whisperDir, fileName)
        runCatching {
            val input = appContext.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Não foi possível abrir o arquivo selecionado.")
            input.use { src ->
                FileOutputStream(partFile).use { dst ->
                    src.copyTo(dst, bufferSize = 64 * 1024)
                }
            }
            if (partFile.length() < 1024L) {
                partFile.delete()
                throw IllegalArgumentException("Arquivo .bin inválido ou vazio.")
            }
            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }
            val info = WhisperModelInfo(targetFile.name, targetFile.absolutePath, targetFile.length())
            _state.value = refreshModelsSnapshot(_state.value.copy(activeModelPath = targetFile.absolutePath, lastError = null))
            info
        }.onFailure { err ->
            partFile.delete()
            _state.value = _state.value.copy(lastError = err.message)
        }
    }

    fun selectActiveModel(path: String) {
        if (_state.value.models.any { it.absolutePath == path }) {
            _state.value = _state.value.copy(activeModelPath = path, lastError = null)
        }
    }

    fun releaseLoadedModel() {
        val current = loadedModel
        if (current != null) {
            runCatching { Whisper.releaseModel(current) }
            loadedModel = null
            loadedModelPath = null
            _state.value = _state.value.copy(isModelLoadedInRam = false)
        }
    }

    fun deleteModel(path: String) {
        if (loadedModelPath == path) {
            releaseLoadedModel()
        }
        File(path).delete()
        _state.value = refreshModelsSnapshot(_state.value)
    }

    @SuppressLint("MissingPermission")
    fun startRecording(): Result<Unit> {
        if (!hasRecordAudioPermission()) {
            return Result.failure(SecurityException("Permissão de microfone (RECORD_AUDIO) não concedida."))
        }
        if (_state.value.isRecording) {
            return Result.success(Unit)
        }
        val modelPath = _state.value.activeModelPath
            ?: return Result.failure(
                IllegalStateException("Nenhum modelo Whisper (.bin) importado. Importe um modelo na aba Modelos antes de gravar voz offline."),
            )
        if (!File(modelPath).exists()) {
            return Result.failure(IllegalStateException("Arquivo do modelo Whisper não encontrado em $modelPath."))
        }

        val sampleRate = 16_000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            return Result.failure(IllegalStateException("Hardware de gravação de áudio indisponível neste dispositivo."))
        }

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return Result.failure(IllegalStateException("Falha ao inicializar AudioRecord em 16 kHz."))
        }

        val wavFile = File(appContext.cacheDir, "jarvis_voice_${System.currentTimeMillis()}.wav")
        activeWavFile = wavFile
        activeRecorder = recorder
        recorder.startRecording()
        _state.value = _state.value.copy(isRecording = true, lastError = null)

        recordingJob = scope.launch {
            val buf = ByteArray(minBuf)
            var pcmBytes = 0L
            FileOutputStream(wavFile).use { fos ->
                fos.write(buildWavHeader(0L, sampleRate, 1, 16))
                while (isActive && _state.value.isRecording) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        fos.write(buf, 0, read)
                        pcmBytes += read
                    }
                }
            }
            patchWavHeader(wavFile, pcmBytes, sampleRate, 1, 16)
        }

        return Result.success(Unit)
    }

    suspend fun cancelRecording() = withContext(Dispatchers.IO) {
        _state.value = _state.value.copy(isRecording = false)
        runCatching { activeRecorder?.stop() }
        recordingJob?.cancel()
        runCatching { recordingJob?.join() }
        recordingJob = null
        runCatching { activeRecorder?.release() }
        activeRecorder = null
        activeWavFile?.delete()
        activeWavFile = null
    }

    fun cancelTranscription() {
        transcriptionJob?.cancel()
        transcriptionJob = null
        _state.value = _state.value.copy(isTranscribing = false)
    }

    suspend fun stopRecordingAndTranscribe(language: String = "pt"): Result<String> = withContext(Dispatchers.IO) {
        _state.value = _state.value.copy(isRecording = false)
        runCatching { activeRecorder?.stop() }
        recordingJob?.join()
        recordingJob = null
        runCatching { activeRecorder?.release() }
        activeRecorder = null

        val wav = activeWavFile
        activeWavFile = null
        if (wav == null || !wav.exists() || wav.length() <= 44L) {
            wav?.delete()
            return@withContext Result.failure(IllegalStateException("Nenhum áudio capturado na gravação."))
        }

        try {
            transcribeWavFile(wav.absolutePath, language)
        } finally {
            wav.delete()
        }
    }

    suspend fun transcribeWavFile(wavPath: String, language: String = "pt"): Result<String> = withContext(Dispatchers.IO) {
        val modelPath = _state.value.activeModelPath
            ?: return@withContext Result.failure(IllegalStateException("Nenhum modelo Whisper (.bin) selecionado."))
        _state.value = _state.value.copy(isTranscribing = true, lastError = null)
        val job = coroutineContext[Job]
        transcriptionJob = job

        runCatching {
            val model = ensureModelLoaded(modelPath)
            val result = Whisper.transcribe(
                model,
                wavPath,
                WhisperConfig(
                    language = language,
                    translate = false,
                    threads = 4,
                    maxSegmentLength = 0,
                    printTimestamps = false,
                ),
            )
            result.text.trim()
        }.onFailure { err ->
            _state.value = _state.value.copy(lastError = err.message)
        }.also {
            if (transcriptionJob == job) transcriptionJob = null
            _state.value = _state.value.copy(isTranscribing = false, isModelLoadedInRam = loadedModel != null)
        }
    }

    private suspend fun ensureModelLoaded(path: String): WhisperModel {
        val current = loadedModel
        if (current != null && loadedModelPath == path && current.isValid) {
            return current
        }
        if (current != null) {
            runCatching { Whisper.releaseModel(current) }
            loadedModel = null
            loadedModelPath = null
        }
        val model = Whisper.loadModel(appContext, path)
        loadedModel = model
        loadedModelPath = path
        _state.value = _state.value.copy(isModelLoadedInRam = true)
        return model
    }

    private fun resolveFileName(uri: Uri): String {
        val fromResolver = runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return fromResolver ?: File(uri.path ?: "whisper.bin").name
    }

    companion object {
        fun buildWavHeader(pcmDataBytes: Long, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
            val byteRate = sampleRate * channels * bitsPerSample / 8
            val blockAlign = channels * bitsPerSample / 8
            val totalDataLen = pcmDataBytes + 36L
            return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(totalDataLen.toInt())
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16) // PCM subchunk size
                putShort(1.toShort()) // AudioFormat = PCM
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign.toShort())
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(pcmDataBytes.toInt())
            }.array()
        }

        fun patchWavHeader(wavFile: File, pcmDataBytes: Long, sampleRate: Int, channels: Int, bitsPerSample: Int) {
            if (!wavFile.exists() || wavFile.length() < 44L) return
            RandomAccessFile(wavFile, "rw").use { raf ->
                raf.seek(0L)
                raf.write(buildWavHeader(pcmDataBytes, sampleRate, channels, bitsPerSample))
            }
        }
    }
}
