package com.example.models

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class GgufInspectionResult(
    val isStructurallyValid: Boolean,
    val isRuntimeCompatible: Boolean,
    val magicValid: Boolean,
    val ggufVersion: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val architecture: String,
    val modelName: String?,
    val fileTypeCode: Int?,
    val quantizationLabel: String,
    val contextLengthHint: Int?,
    val hasChatTemplate: Boolean,
    val supportsThinkingHint: Boolean,
    val compatibilityNote: String,
    val failureReason: String? = null,
)

/**
 * Parser binário independente do formato GGUF (little-endian).
 * Separa explicitamente:
 *  - validade estrutural do arquivo GGUF (magic, versão, contagens, bounds/overflow);
 *  - compatibilidade esperada com o runtime llama.cpp embarcado (arquiteturas suportadas, ex.: qwen35).
 */
object GgufParser {
    private const val GGUF_MAGIC_LE = 0x46554747 // "GGUF"
    private const val MAX_REASONABLE_TENSORS = 2_000_000L
    private const val MAX_REASONABLE_KV = 500_000L
    private const val MAX_STRING_BYTES = 4 * 1024 * 1024 // 4 MB guard
    private const val MAX_ARRAY_ELEMENTS = 2_000_000L

    private val SUPPORTED_ARCHITECTURES = setOf(
        "qwen35",
        "qwen35moe",
        "qwen3",
        "qwen2",
        "qwen2moe",
        "llama",
        "gemma",
        "gemma2",
        "gemma3",
        "phi3",
        "mistral",
        "smollm3",
        "starcoder2",
        "deepseek2",
        "command-r",
    )

    fun parse(file: File): GgufInspectionResult {
        if (!file.exists() || !file.isFile) {
            return invalidResult("Arquivo não encontrado: ${file.absolutePath}")
        }
        return file.inputStream().use { parse(it) }
    }

    fun parse(inputStream: InputStream): GgufInspectionResult {
        val stream = if (inputStream is BufferedInputStream) inputStream else BufferedInputStream(inputStream, 64 * 1024)
        val reader = LittleEndianStreamReader(stream)

        return try {
            val magic = reader.readInt32()
            if (magic != GGUF_MAGIC_LE) {
                return GgufInspectionResult(
                    isStructurallyValid = false,
                    isRuntimeCompatible = false,
                    magicValid = false,
                    ggufVersion = 0,
                    tensorCount = 0L,
                    kvCount = 0L,
                    architecture = "desconhecida",
                    modelName = null,
                    fileTypeCode = null,
                    quantizationLabel = "Desconhecida",
                    contextLengthHint = null,
                    hasChatTemplate = false,
                    supportsThinkingHint = false,
                    compatibilityNote = "Assinatura GGUF ausente.",
                    failureReason = "Cabeçalho mágico inválido (esperado 'GGUF').",
                )
            }

            val version = reader.readUInt32AsInt()
            if (version < 2 || version > 3) {
                return invalidResult(
                    reason = "Versão GGUF não suportada: $version (suportadas: 2 e 3).",
                    magicValid = true,
                    version = version,
                )
            }

            val tensorCount = reader.readUInt64Bounded(MAX_REASONABLE_TENSORS, "tensor_count")
            val kvCount = reader.readUInt64Bounded(MAX_REASONABLE_KV, "kv_count")

            var architecture = ""
            var modelName: String? = null
            var fileTypeCode: Int? = null
            var contextLengthHint: Int? = null
            var chatTemplate: String? = null

            for (i in 0L until kvCount) {
                val key = reader.readGgufString()
                val valueType = reader.readUInt32AsInt()
                val value = reader.readGgufValue(valueType, keepScalar = shouldKeepMetadataKey(key))

                when {
                    key == "general.architecture" && value is String -> architecture = value.trim()
                    key == "general.name" && value is String -> modelName = value.trim()
                    key == "general.file_type" && value is Number -> fileTypeCode = value.toInt()
                    key == "tokenizer.chat_template" && value is String -> chatTemplate = value
                    key.endsWith(".context_length") && value is Number -> {
                        val ctx = value.toInt()
                        if (ctx in 128..2_000_000) contextLengthHint = ctx
                    }
                }
            }

            val normalizedArch = architecture.lowercase().ifBlank { "desconhecida" }
            val quantLabel = mapFileTypeToLabel(fileTypeCode)
            val hasTemplate = !chatTemplate.isNullOrBlank()
            val supportsThinking = (chatTemplate?.contains("<think>") == true) ||
                normalizedArch.startsWith("qwen3")

            val runtimeCompatible = normalizedArch in SUPPORTED_ARCHITECTURES
            val note = when {
                normalizedArch == "desconhecida" ->
                    "GGUF estruturalmente válido, porém sem general.architecture declarada."
                runtimeCompatible ->
                    "GGUF v$version válido ($normalizedArch • $quantLabel) e compatível com o runtime llama.cpp ARM64."
                else ->
                    "GGUF v$version estruturalmente válido, mas arquitetura '$normalizedArch' não confirmada na lista de compatibilidade."
            }

            GgufInspectionResult(
                isStructurallyValid = true,
                isRuntimeCompatible = runtimeCompatible,
                magicValid = true,
                ggufVersion = version,
                tensorCount = tensorCount,
                kvCount = kvCount,
                architecture = normalizedArch,
                modelName = modelName,
                fileTypeCode = fileTypeCode,
                quantizationLabel = quantLabel,
                contextLengthHint = contextLengthHint,
                hasChatTemplate = hasTemplate,
                supportsThinkingHint = supportsThinking,
                compatibilityNote = note,
                failureReason = null,
            )
        } catch (e: GgufFormatException) {
            invalidResult(e.message ?: "Erro de formato GGUF.")
        } catch (_: EOFException) {
            invalidResult("Arquivo GGUF truncado ou incompleto antes do fim dos metadados.")
        } catch (t: Throwable) {
            invalidResult("Falha ao ler cabeçalho GGUF: ${t.message ?: t::class.java.simpleName}")
        }
    }

    private fun shouldKeepMetadataKey(key: String): Boolean =
        key == "general.architecture" ||
            key == "general.name" ||
            key == "general.file_type" ||
            key == "tokenizer.chat_template" ||
            key.endsWith(".context_length")

    private fun invalidResult(
        reason: String,
        magicValid: Boolean = false,
        version: Int = 0,
    ): GgufInspectionResult = GgufInspectionResult(
        isStructurallyValid = false,
        isRuntimeCompatible = false,
        magicValid = magicValid,
        ggufVersion = version,
        tensorCount = 0L,
        kvCount = 0L,
        architecture = "desconhecida",
        modelName = null,
        fileTypeCode = null,
        quantizationLabel = "Desconhecida",
        contextLengthHint = null,
        hasChatTemplate = false,
        supportsThinkingHint = false,
        compatibilityNote = reason,
        failureReason = reason,
    )

    fun mapFileTypeToLabel(fileType: Int?): String = when (fileType) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q5_0"
        9 -> "Q5_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        24 -> "IQ4_NL"
        25 -> "IQ3_S"
        30 -> "BF16"
        32 -> "Q4_K"
        null -> "Não informada"
        else -> "Tipo $fileType"
    }

    private class GgufFormatException(message: String) : IllegalArgumentException(message)

    private class LittleEndianStreamReader(private val stream: InputStream) {
        private val scratch = ByteArray(8)

        fun readExact(len: Int): ByteArray {
            val out = ByteArray(len)
            var offset = 0
            while (offset < len) {
                val n = stream.read(out, offset, len - offset)
                if (n < 0) throw EOFException("Unexpected EOF")
                offset += n
            }
            return out
        }

        fun skipExact(len: Long) {
            var remaining = len
            val buf = ByteArray(8192)
            while (remaining > 0) {
                val chunk = minOf(remaining, buf.size.toLong()).toInt()
                val n = stream.read(buf, 0, chunk)
                if (n < 0) throw EOFException("Unexpected EOF while skipping")
                remaining -= n
            }
        }

        fun readInt32(): Int {
            val b = readExact(4)
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
        }

        fun readUInt32AsInt(): Int {
            val raw = readInt32().toLong() and 0xFFFF_FFFFL
            if (raw > Int.MAX_VALUE) throw GgufFormatException("Inteiro uint32 acima do limite seguro: $raw")
            return raw.toInt()
        }

        fun readUInt64Raw(): Long {
            val b = readExact(8)
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
        }

        fun readUInt64Bounded(maxAllowed: Long, fieldName: String): Long {
            val value = readUInt64Raw()
            if (value < 0 || value > maxAllowed) {
                throw GgufFormatException("Campo GGUF '$fieldName' fora do limite seguro: $value")
            }
            return value
        }

        fun readGgufString(): String {
            val len = readUInt64Bounded(MAX_STRING_BYTES.toLong(), "string_len").toInt()
            val bytes = readExact(len)
            return String(bytes, Charsets.UTF_8)
        }

        fun readGgufValue(type: Int, keepScalar: Boolean): Any? {
            return when (type) {
                0, 1, 7 -> { // uint8, int8, bool
                    val b = readExact(1)[0].toInt() and 0xFF
                    if (keepScalar) b else null
                }
                2, 3 -> { // uint16, int16
                    val b = readExact(2)
                    val v = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                    if (keepScalar) (if (type == 2) v and 0xFFFF else v) else null
                }
                4 -> { // uint32
                    val v = readInt32().toLong() and 0xFFFF_FFFFL
                    if (keepScalar) v else null
                }
                5 -> { // int32
                    val v = readInt32()
                    if (keepScalar) v else null
                }
                6 -> { // float32
                    val b = readExact(4)
                    val v = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).float
                    if (keepScalar) v else null
                }
                8 -> { // string
                    val len = readUInt64Bounded(MAX_STRING_BYTES.toLong(), "string_val_len").toInt()
                    if (keepScalar) {
                        String(readExact(len), Charsets.UTF_8)
                    } else {
                        skipExact(len.toLong())
                        null
                    }
                }
                9 -> { // array
                    val elemType = readUInt32AsInt()
                    val count = readUInt64Bounded(MAX_ARRAY_ELEMENTS, "array_count")
                    skipArrayElements(elemType, count)
                    null
                }
                10, 11 -> { // uint64, int64
                    val v = readUInt64Raw()
                    if (keepScalar) v else null
                }
                12 -> { // float64
                    val b = readExact(8)
                    val v = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).double
                    if (keepScalar) v else null
                }
                else -> throw GgufFormatException("Tipo de metadado GGUF desconhecido: $type")
            }
        }

        private fun skipArrayElements(elemType: Int, count: Long) {
            val fixedWidth = when (elemType) {
                0, 1, 7 -> 1L
                2, 3 -> 2L
                4, 5, 6 -> 4L
                10, 11, 12 -> 8L
                else -> -1L
            }
            if (fixedWidth > 0) {
                val totalBytes = runCatching { Math.multiplyExact(count, fixedWidth) }
                    .getOrElse { throw GgufFormatException("Overflow no tamanho do array GGUF.") }
                skipExact(totalBytes)
                return
            }
            for (i in 0L until count) {
                readGgufValue(elemType, keepScalar = false)
            }
        }
    }
}
