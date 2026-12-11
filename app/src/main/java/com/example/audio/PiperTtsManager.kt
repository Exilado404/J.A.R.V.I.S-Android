package com.example.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Locale

data class PiperVoiceConfig(
    val sampleRate: Int,
    val noiseScale: Float,
    val lengthScale: Float,
    val noiseW: Float,
    val numSpeakers: Int,
    val languageCode: String,
    val phonemeIdMap: Map<String, LongArray>,
)

data class PiperVoiceInfo(
    val voiceName: String,
    val onnxPath: String,
    val configPath: String,
    val onnxSizeBytes: Long,
    val hasConfigJson: Boolean,
    val sampleRate: Int?,
    val languageCode: String?,
)

data class PiperTtsState(
    val voices: List<PiperVoiceInfo> = emptyList(),
    val activeVoicePath: String? = null,
    val isSessionLoaded: Boolean = false,
    val isSpeaking: Boolean = false,
    val lastError: String? = null,
)

/**
 * Síntese de voz neural local 100% offline usando Piper TTS (.onnx + .onnx.json) sobre ONNX Runtime.
 * Nunca sintetiza beeps falsos quando nenhuma voz Piper está instalada.
 */
class PiperTtsManager(context: Context) {
    private val appContext = context.applicationContext
    private val piperDir = File(appContext.filesDir, "piper").apply { mkdirs() }

    private val _state = MutableStateFlow(refreshSnapshot())
    val state: StateFlow<PiperTtsState> = _state.asStateFlow()

    @Volatile
    private var loadedSession: OrtSession? = null
    @Volatile
    private var loadedVoicePath: String? = null
    @Volatile
    private var loadedConfig: PiperVoiceConfig? = null
    @Volatile
    private var activeTrack: AudioTrack? = null
    @Volatile
    private var stopRequested: Boolean = false

    fun refreshVoices() {
        _state.value = refreshSnapshot(_state.value)
    }

    private fun refreshSnapshot(current: PiperTtsState = PiperTtsState()): PiperTtsState {
        val onnxFiles = piperDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase(Locale.ROOT) }
            .orEmpty()

        val voices = onnxFiles.map { onnx ->
            val cfgFile = File(piperDir, "${onnx.name}.json")
            val parsedCfg = if (cfgFile.exists()) runCatching { parseVoiceConfig(cfgFile.readText()) }.getOrNull() else null
            PiperVoiceInfo(
                voiceName = onnx.nameWithoutExtension,
                onnxPath = onnx.absolutePath,
                configPath = cfgFile.absolutePath,
                onnxSizeBytes = onnx.length(),
                hasConfigJson = parsedCfg != null,
                sampleRate = parsedCfg?.sampleRate,
                languageCode = parsedCfg?.languageCode,
            )
        }
        val active = current.activeVoicePath?.takeIf { path -> voices.any { it.onnxPath == path } }
            ?: voices.firstOrNull { it.hasConfigJson }?.onnxPath
            ?: voices.firstOrNull()?.onnxPath
        return current.copy(
            voices = voices,
            activeVoicePath = active,
            isSessionLoaded = loadedSession != null,
        )
    }

    suspend fun importVoiceFiles(uris: List<Uri>): Result<PiperVoiceInfo> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Nenhum arquivo selecionado para voz Piper."))
        }
        val copied = mutableListOf<File>()
        runCatching {
            for (uri in uris) {
                val fileName = resolveFileName(uri)
                val lower = fileName.lowercase(Locale.ROOT)
                if (!lower.endsWith(".onnx") && !lower.endsWith(".onnx.json") && !lower.endsWith(".json")) {
                    throw IllegalArgumentException("Arquivo '$fileName' inválido: selecione os arquivos .onnx e .onnx.json da voz Piper.")
                }
                val normalizedName = if (lower.endsWith(".json") && !lower.endsWith(".onnx.json")) {
                    "${fileName.removeSuffix(".json")}.onnx.json"
                } else {
                    fileName
                }
                val part = File(piperDir, "$normalizedName.part")
                val dest = File(piperDir, normalizedName)
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Não foi possível abrir '$fileName'.")
                input.use { src ->
                    FileOutputStream(part).use { dst -> src.copyTo(dst, bufferSize = 64 * 1024) }
                }
                if (normalizedName.endsWith(".json", ignoreCase = true)) {
                    parseVoiceConfig(part.readText())
                } else if (part.length() < 64L) {
                    part.delete()
                    throw IllegalArgumentException("Arquivo .onnx muito pequeno ou inválido.")
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) {
                    part.copyTo(dest, overwrite = true)
                    part.delete()
                }
                copied.add(dest)
            }

            val updated = refreshSnapshot(_state.value.copy(lastError = null))
            val targetOnnx = copied.firstOrNull { it.name.endsWith(".onnx", ignoreCase = true) }?.absolutePath
                ?: copied.firstOrNull { it.name.endsWith(".onnx.json", ignoreCase = true) }
                    ?.let { File(piperDir, it.name.removeSuffix(".json")).absolutePath }
                ?: updated.activeVoicePath
            val selectedInfo = updated.voices.firstOrNull { it.onnxPath == targetOnnx }
                ?: updated.voices.firstOrNull()
                ?: throw IllegalStateException("Arquivo .onnx da voz Piper ainda precisa ser importado.")

            _state.value = updated.copy(activeVoicePath = selectedInfo.onnxPath)
            selectedInfo
        }.onFailure { err ->
            copied.forEach { if (it.name.endsWith(".part")) it.delete() }
            _state.value = _state.value.copy(lastError = err.message)
        }
    }

    fun selectVoice(onnxPath: String) {
        if (_state.value.voices.any { it.onnxPath == onnxPath }) {
            _state.value = _state.value.copy(activeVoicePath = onnxPath, lastError = null)
        }
    }

    fun deleteVoice(onnxPath: String) {
        if (loadedVoicePath == onnxPath) {
            unload()
        }
        File(onnxPath).delete()
        File("$onnxPath.json").delete()
        _state.value = refreshSnapshot(_state.value)
    }

    fun unload() {
        stop()
        runCatching { loadedSession?.close() }
        loadedSession = null
        loadedVoicePath = null
        loadedConfig = null
        _state.value = _state.value.copy(isSessionLoaded = false)
    }

    fun stop() {
        stopRequested = true
        runCatching {
            activeTrack?.pause()
            activeTrack?.flush()
            activeTrack?.stop()
        }
        runCatching { activeTrack?.release() }
        activeTrack = null
        _state.value = _state.value.copy(isSpeaking = false)
    }

    suspend fun speak(text: String, speakerId: Long = 0L): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Texto vazio para síntese."))
        }
        val voicePath = _state.value.activeVoicePath
            ?: return@withContext Result.failure(
                IllegalStateException("Nenhuma voz Piper (.onnx + .onnx.json) configurada. Importe uma voz na aba Modelos."),
            )
        val configFile = File("$voicePath.json")
        if (!File(voicePath).exists() || !configFile.exists()) {
            return@withContext Result.failure(
                IllegalStateException("Voz Piper incompleta: faltam arquivos .onnx e .onnx.json correspondentes."),
            )
        }

        stop()
        stopRequested = false
        _state.value = _state.value.copy(isSpeaking = true, lastError = null)

        try {
            val (session, config) = ensureSessionLoaded(voicePath, configFile)
            val phonemeIds = textToPhonemeIds(cleanText, config.phonemeIdMap)
            if (phonemeIds.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Não foi possível mapear fonemas do texto para este voice map."))
            }

            val env = OrtEnvironment.getEnvironment()
            val inputTensor = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(phonemeIds),
                longArrayOf(1L, phonemeIds.size.toLong()),
            )
            val lengthsTensor = OnnxTensor.createTensor(
                env,
                LongBuffer.wrap(longArrayOf(phonemeIds.size.toLong())),
                longArrayOf(1L),
            )
            val scalesTensor = OnnxTensor.createTensor(
                env,
                FloatBuffer.wrap(floatArrayOf(config.noiseScale, config.lengthScale, config.noiseW)),
                longArrayOf(3L),
            )
            val sidTensor = if (session.inputNames.contains("sid")) {
                OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(speakerId)), longArrayOf(1L))
            } else {
                null
            }

            val pcmBytes = try {
                val inputs = linkedMapOf<String, OnnxTensor>(
                    "input" to inputTensor,
                    "input_lengths" to lengthsTensor,
                    "scales" to scalesTensor,
                )
                if (sidTensor != null) inputs["sid"] = sidTensor

                session.run(inputs).use { result ->
                    val outputTensor = result[0] as? OnnxTensor
                        ?: throw IllegalStateException("Saída inesperada do modelo Piper ONNX.")
                    val floats = extractFloatArray(outputTensor)
                    floatsToPcm16Bytes(floats)
                }
            } finally {
                inputTensor.close()
                lengthsTensor.close()
                scalesTensor.close()
                sidTensor?.close()
            }

            if (stopRequested || !coroutineContext.isActive) {
                return@withContext Result.success(Unit)
            }

            playPcm16(pcmBytes, config.sampleRate)
            Result.success(Unit)
        } catch (ce: CancellationException) {
            stop()
            throw ce
        } catch (t: Throwable) {
            _state.value = _state.value.copy(lastError = t.message)
            Result.failure(t)
        } finally {
            _state.value = _state.value.copy(isSpeaking = false, isSessionLoaded = loadedSession != null)
        }
    }

    private fun ensureSessionLoaded(voicePath: String, configFile: File): Pair<OrtSession, PiperVoiceConfig> {
        val currentSession = loadedSession
        val currentCfg = loadedConfig
        if (currentSession != null && loadedVoicePath == voicePath && currentCfg != null) {
            return currentSession to currentCfg
        }
        runCatching { currentSession?.close() }
        val cfg = parseVoiceConfig(configFile.readText())
        val env = OrtEnvironment.getEnvironment()
        val session = OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(2)
            env.createSession(voicePath, opts)
        }
        loadedSession = session
        loadedVoicePath = voicePath
        loadedConfig = cfg
        _state.value = _state.value.copy(isSessionLoaded = true)
        return session to cfg
    }

    private fun extractFloatArray(tensor: OnnxTensor): FloatArray {
        val fb = tensor.floatBuffer
        val arr = FloatArray(fb.remaining())
        fb.get(arr)
        return arr
    }

    private fun playPcm16(pcmBytes: ByteArray, sampleRate: Int) {
        if (pcmBytes.isEmpty()) return
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        activeTrack = track
        try {
            track.play()
            var offset = 0
            while (offset < pcmBytes.size && !stopRequested) {
                val len = minOf(minBuf, pcmBytes.size - offset)
                val written = track.write(pcmBytes, offset, len)
                if (written <= 0) break
                offset += written
            }
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
            if (activeTrack == track) activeTrack = null
        }
    }

    private fun resolveFileName(uri: Uri): String {
        val fromResolver = runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return fromResolver ?: File(uri.path ?: "voice.onnx").name
    }

    companion object {
        fun parseVoiceConfig(jsonText: String): PiperVoiceConfig {
            val root = JSONObject(jsonText)
            val audio = root.optJSONObject("audio")
            val inference = root.optJSONObject("inference")
            val langObj = root.optJSONObject("language")
            val espeakObj = root.optJSONObject("espeak")
            val phonemeJson = root.optJSONObject("phoneme_id_map")
                ?: throw IllegalArgumentException("Arquivo .onnx.json sem 'phoneme_id_map'.")

            val map = linkedMapOf<String, LongArray>()
            val keys = phonemeJson.keys()
            while (keys.hasNext()) {
                val sym = keys.next()
                val arr = phonemeJson.optJSONArray(sym) ?: continue
                val ids = LongArray(arr.length()) { idx -> arr.optLong(idx, 0L) }
                if (ids.isNotEmpty()) map[sym] = ids
            }
            require(map.isNotEmpty()) { "Mapa 'phoneme_id_map' vazio." }

            return PiperVoiceConfig(
                sampleRate = audio?.optInt("sample_rate", 22050) ?: 22050,
                noiseScale = inference?.optDouble("noise_scale", 0.667)?.toFloat() ?: 0.667f,
                lengthScale = inference?.optDouble("length_scale", 1.0)?.toFloat() ?: 1.0f,
                noiseW = inference?.optDouble("noise_w", 0.8)?.toFloat() ?: 0.8f,
                numSpeakers = root.optInt("num_speakers", 1),
                languageCode = langObj?.optString("code").orEmpty()
                    .ifBlank { espeakObj?.optString("voice").orEmpty() }
                    .ifBlank { "pt-br" },
                phonemeIdMap = map,
            )
        }

        fun floatsToPcm16Bytes(floats: FloatArray): ByteArray {
            val out = ByteBuffer.allocate(floats.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (sample in floats) {
                val clamped = sample.coerceIn(-1.0f, 1.0f)
                val s = (clamped * Short.MAX_VALUE).toInt().toShort()
                out.putShort(s)
            }
            return out.array()
        }

        /**
         * Conversor determinístico G2P (PT-BR -> símbolos IPA compatíveis com Piper phoneme_id_map).
         */
        fun textToPhonemeIds(text: String, phonemeIdMap: Map<String, LongArray>): LongArray {
            val padIds = phonemeIdMap["_"] ?: longArrayOf(0L)
            val bosIds = phonemeIdMap["^"]
            val eosIds = phonemeIdMap["$"]
            val spaceIds = phonemeIdMap[" "] ?: padIds

            val symbols = portugueseTextToIpaSymbols(text)
            val out = ArrayList<Long>(symbols.size * 2 + 8)
            if (bosIds != null) {
                bosIds.forEach { out.add(it) }
                padIds.forEach { out.add(it) }
            }
            for (sym in symbols) {
                val mapped = phonemeIdMap[sym]
                    ?: if (sym == " ") spaceIds else phonemeIdMap[sym.lowercase(Locale.ROOT)]
                if (mapped != null) {
                    mapped.forEach { out.add(it) }
                    padIds.forEach { out.add(it) }
                }
            }
            if (eosIds != null) {
                eosIds.forEach { out.add(it) }
            }
            return out.toLongArray()
        }

        internal fun portugueseTextToIpaSymbols(text: String): List<String> {
            val lower = text.lowercase(Locale("pt", "BR")).trim()
            val out = ArrayList<String>(lower.length * 2)
            var i = 0
            while (i < lower.length) {
                val ch = lower[i]
                val next = lower.getOrNull(i + 1)
                val prev = lower.getOrNull(i - 1)

                if (ch.isWhitespace()) {
                    if (out.lastOrNull() != " ") out.add(" ")
                    i += 1
                    continue
                }
                if (ch in ".,!?;:-") {
                    out.add(ch.toString())
                    i += 1
                    continue
                }
                // Dígrafos PT-BR
                if (ch == 'c' && next == 'h') { out.add("ʃ"); i += 2; continue }
                if (ch == 'l' && next == 'h') { out.add("ʎ"); i += 2; continue }
                if (ch == 'n' && next == 'h') { out.add("ɲ"); i += 2; continue }
                if (ch == 'r' && next == 'r') { out.add("ʁ"); i += 2; continue }
                if (ch == 's' && next == 's') { out.add("s"); i += 2; continue }
                if (ch == 'q' && next == 'u') {
                    out.add("k")
                    if (lower.getOrNull(i + 2) !in setOf('e', 'i', 'é', 'ê', 'í')) out.add("w")
                    i += 2
                    continue
                }
                if (ch == 'ã' && next == 'o') { out.add("ɐ"); out.add("̃"); out.add("w"); i += 2; continue }

                when (ch) {
                    'a', 'á', 'à' -> out.add("a")
                    'â', 'ã' -> out.add("ɐ")
                    'e', 'é', 'ê' -> out.add(if (ch == 'é') "ɛ" else "e")
                    'i', 'í' -> out.add("i")
                    'o', 'ó', 'ô', 'õ' -> out.add(if (ch == 'ó') "ɔ" else "o")
                    'u', 'ú' -> out.add("u")
                    'b' -> out.add("b")
                    'c' -> out.add(if (next in setOf('e', 'i', 'é', 'ê', 'í')) "s" else "k")
                    'ç' -> out.add("s")
                    'd' -> if (next in setOf('i', 'í')) { out.add("d"); out.add("ʒ") } else out.add("d")
                    'f' -> out.add("f")
                    'g' -> out.add(if (next in setOf('e', 'i', 'é', 'ê', 'í')) "ʒ" else "ɡ")
                    'h' -> Unit
                    'j' -> out.add("ʒ")
                    'k' -> out.add("k")
                    'l' -> out.add(if (next == null || next.isWhitespace() || next in ".,!?;:") "w" else "l")
                    'm' -> out.add("m")
                    'n' -> out.add("n")
                    'p' -> out.add("p")
                    'r' -> out.add(if (prev == null || prev.isWhitespace()) "ʁ" else "ɾ")
                    's' -> {
                        val intervocalic = prev != null && next != null &&
                            prev in "aeiouáéíóúâêôãõ" && next in "aeiouáéíóúâêôãõ"
                        out.add(if (intervocalic) "z" else "s")
                    }
                    't' -> if (next in setOf('i', 'í')) { out.add("t"); out.add("ʃ") } else out.add("t")
                    'v' -> out.add("v")
                    'w' -> out.add("w")
                    'x' -> out.add("ʃ")
                    'y' -> out.add("i")
                    'z' -> out.add(if (next == null || next.isWhitespace()) "s" else "z")
                    in '0'..'9' -> out.add(ch.toString())
                }
                i += 1
            }
            return out
        }
    }
}
