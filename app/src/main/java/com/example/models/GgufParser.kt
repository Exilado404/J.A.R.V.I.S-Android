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
 * Valida cabeçalho, pares KV, todos os descritores de tensores (dimensões, tipo GGML, offset e overflow),
 * alinhamento (general.alignment) e bounds dos dados contra o tamanho real do arquivo quando disponível.
 */
object GgufParser {
    private const val GGUF_MAGIC_LE = 0x46554747 // "GGUF"
    private const val MAX_REASONABLE_TENSORS = 2_000_000L
    private const val MAX_REASONABLE_KV = 500_000L
    private const val MAX_STRING_BYTES = 4 * 1024 * 1024 // 4 MB guard
    private const val MAX_ARRAY_ELEMENTS = 2_000_000L
    private const val MAX_TENSOR_DIMS = 4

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
        return file.inputStream().use { parseInternal(it, fileLength = file.length()) }
    }

    fun parse(inputStream: InputStream): GgufInspectionResult =
        parseInternal(inputStream, fileLength = null)

    fun parseInternal(inputStream: InputStream, fileLength: Long? = null): GgufInspectionResult {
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
            var alignment = 32L

            for (i in 0L until kvCount) {
                val key = reader.readGgufString()
                val valueType = reader.readUInt32AsInt()
                val value = reader.readGgufValue(valueType, keepScalar = shouldKeepMetadataKey(key))

                when {
                    key == "general.architecture" && value is String -> architecture = value.trim()
                    key == "general.name" && value is String -> modelName = value.trim()
                    key == "general.file_type" && value is Number -> fileTypeCode = value.toInt()
                    key == "general.alignment" && value is Number -> {
                        val parsedAlign = value.toLong()
                        if (parsedAlign <= 0L || (parsedAlign and (parsedAlign - 1L)) != 0L || parsedAlign > 65_536L) {
                            throw GgufFormatException("Alinhamento GGUF inválido (general.alignment=$parsedAlign).")
                        }
                        alignment = parsedAlign
                    }
                    key == "tokenizer.chat_template" && value is String -> chatTemplate = value
                    key.endsWith(".context_length") && value is Number -> {
                        val ctx = value.toInt()
                        if (ctx in 128..2_000_000) contextLengthHint = ctx
                    }
                }
            }

            // Valida todos os descritores de tensores após a seção KV
            var maxTensorEndOffset = 0L
            for (t in 0L until tensorCount) {
                val tensorName = reader.readGgufString()
                if (tensorName.isBlank()) {
                    throw GgufFormatException("Descritor de tensor #$t com nome vazio.")
                }
                val nDims = reader.readUInt32AsInt()
                if (nDims < 1 || nDims > MAX_TENSOR_DIMS) {
                    throw GgufFormatException("Tensor '$tensorName' possui n_dims inválido: $nDims.")
                }
                var ne0 = 1L
                var elementCount = 1L
                for (d in 0 until nDims) {
                    val dim = reader.readUInt64Raw()
                    if (dim <= 0L) {
                        throw GgufFormatException("Tensor '$tensorName' possui dimensão inválida ($dim).")
                    }
                    if (d == 0) ne0 = dim
                    elementCount = runCatching { Math.multiplyExact(elementCount, dim) }
                        .getOrElse { throw GgufFormatException("Overflow de dimensões no tensor '$tensorName'.") }
                }
                val ggmlType = reader.readUInt32AsInt()
                val tensorBytes = computeTensorByteSize(ggmlType, ne0, elementCount, tensorName)
                val tensorOffset = reader.readUInt64Raw()
                if (tensorOffset < 0L) {
                    throw GgufFormatException("Offset negativo no tensor '$tensorName': $tensorOffset.")
                }
                if (tensorOffset % alignment != 0L) {
                    throw GgufFormatException("Offset $tensorOffset do tensor '$tensorName' não alinhado a $alignment bytes.")
                }
                val endRel = runCatching { Math.addExact(tensorOffset, tensorBytes) }
                    .getOrElse { throw GgufFormatException("Overflow no intervalo de dados do tensor '$tensorName'.") }
                if (endRel > maxTensorEndOffset) {
                    maxTensorEndOffset = endRel
                }
            }

            if (fileLength != null) {
                val headerPlusDescriptors = reader.bytesRead
                val dataOffset = alignUp(headerPlusDescriptors, alignment)
                if (dataOffset > fileLength) {
                    throw GgufFormatException("Seção de dados GGUF ($dataOffset) excede tamanho do arquivo ($fileLength bytes).")
                }
                if (tensorCount > 0L) {
                    val requiredMinSize = runCatching { Math.addExact(dataOffset, maxTensorEndOffset) }
                        .getOrElse { throw GgufFormatException("Overflow ao calcular tamanho mínimo esperado do arquivo GGUF.") }
                    if (requiredMinSize > fileLength) {
                        throw GgufFormatException(
                            "Arquivo GGUF truncado: tensores exigem pelo menos $requiredMinSize bytes, arquivo tem $fileLength bytes.",
                        )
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
            invalidResult("Arquivo GGUF truncado ou incompleto antes do fim dos descritores/metadados.")
        } catch (t: Throwable) {
            invalidResult("Falha ao ler cabeçalho GGUF: ${t.message ?: t::class.java.simpleName}")
        }
    }

    private fun alignUp(offset: Long, alignment: Long): Long {
        val rem = offset % alignment
        return if (rem == 0L) offset else offset + (alignment - rem)
    }

    private fun computeTensorByteSize(
        ggmlType: Int,
        ne0: Long,
        elementCount: Long,
        tensorName: String,
    ): Long {
        // Bloco (blockElements, blockBytes) segundo ggml.h
        val (blockElems, blockBytes) = when (ggmlType) {
            0 -> 1L to 4L     // F32
            1 -> 1L to 2L     // F16
            2 -> 32L to 18L   // Q4_0
            3 -> 32L to 20L   // Q4_1
            6 -> 32L to 22L   // Q5_0
            7 -> 32L to 24L   // Q5_1
            8 -> 32L to 34L   // Q8_0
            9 -> 32L to 36L   // Q8_1
            10 -> 256L to 84L // Q2_K
            11 -> 256L to 110L // Q3_K
            12 -> 256L to 144L // Q4_K
            13 -> 256L to 176L // Q5_K
            14 -> 256L to 210L // Q6_K
            15 -> 256L to 292L // Q8_K
            16 -> 256L to 66L  // IQ2_XXS
            17 -> 256L to 74L  // IQ2_XS
            18 -> 256L to 50L  // IQ3_XXS
            19 -> 256L to 56L  // IQ1_S
            20 -> 32L to 18L   // IQ4_NL
            21 -> 256L to 110L // IQ3_S
            22 -> 256L to 82L  // IQ2_S
            23 -> 256L to 136L // IQ4_XS
            24 -> 1L to 1L     // I8
            25 -> 1L to 2L     // I16
            26 -> 1L to 4L     // I32
            27 -> 1L to 8L     // I64
            28 -> 1L to 8L     // F64
            29 -> 256L to 56L  // IQ1_M
            30 -> 1L to 2L     // BF16
            34 -> 32L to 18L   // TQ1_0 / Q4_0 compat
            35 -> 256L to 66L  // TQ2_0 compat
            else -> throw GgufFormatException("Tipo GGML desconhecido/não suportado ($ggmlType) no tensor '$tensorName'.")
        }
        if (ne0 % blockElems != 0L || elementCount % blockElems != 0L) {
            throw GgufFormatException("Tensor '$tensorName' incompatível com bloco GGML $blockElems (ne0=$ne0).")
        }
        val numBlocks = elementCount / blockElems
        return runCatching { Math.multiplyExact(numBlocks, blockBytes) }
            .getOrElse { throw GgufFormatException("Overflow de bytes no tensor '$tensorName'.") }
    }

    private fun shouldKeepMetadataKey(key: String): Boolean =
        key == "general.architecture" ||
            key == "general.name" ||
            key == "general.file_type" ||
            key == "general.alignment" ||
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
        var bytesRead: Long = 0L
            private set

        fun readExact(len: Int): ByteArray {
            val out = ByteArray(len)
            var offset = 0
            while (offset < len) {
                val n = stream.read(out, offset, len - offset)
                if (n < 0) throw EOFException("Unexpected EOF")
                offset += n
                bytesRead += n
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
                bytesRead += n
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
