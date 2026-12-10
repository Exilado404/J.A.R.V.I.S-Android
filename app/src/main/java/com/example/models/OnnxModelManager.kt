package com.example.models

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

data class OnnxModelInfo(
    val fileName: String,
    val absolutePath: String,
    val sizeBytes: Long,
    val inputNames: List<String>,
    val outputNames: List<String>,
)

data class OnnxRuntimeStatus(
    val runtimeAvailable: Boolean,
    val runtimeVersion: String,
    val models: List<OnnxModelInfo> = emptyList(),
    val statusNote: String? = null,
)

/**
 * Gerenciador de runtime local ONNX Runtime (onnxruntime-android) para inspeção e execução
 * de modelos .onnx importados pelo usuário (embeddings, classificação ou áudio), sem vetores simulados.
 */
class OnnxModelManager(context: Context) {
    private val appContext = context.applicationContext
    private val onnxDir = File(appContext.filesDir, "onnx").apply { mkdirs() }

    private val _status = MutableStateFlow(collectSnapshot())
    val status: StateFlow<OnnxRuntimeStatus> = _status.asStateFlow()

    private fun collectSnapshot(note: String? = null): OnnxRuntimeStatus {
        val versionResult = runCatching { OrtEnvironment.getEnvironment().version }
        val models = onnxDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".onnx", ignoreCase = true) }
            ?.sortedBy { it.name.lowercase() }
            ?.map { file ->
                val metaFile = File(onnxDir, "${file.name}.meta.json")
                if (metaFile.exists()) {
                    parseMeta(file, metaFile)
                } else {
                    OnnxModelInfo(file.name, file.absolutePath, file.length(), emptyList(), emptyList())
                }
            }
            .orEmpty()

        return OnnxRuntimeStatus(
            runtimeAvailable = versionResult.isSuccess,
            runtimeVersion = versionResult.getOrElse { "Indisponível no host JVM (${it.javaClass.simpleName})" },
            models = models,
            statusNote = note,
        )
    }

    fun refresh() {
        _status.value = collectSnapshot()
    }

    suspend fun importOnnxModel(uri: Uri): Result<OnnxModelInfo> = withContext(Dispatchers.IO) {
        val fileName = resolveFileName(uri).ifBlank { "model.onnx" }
        if (!fileName.endsWith(".onnx", ignoreCase = true)) {
            return@withContext Result.failure(IllegalArgumentException("Selecione um arquivo com extensão .onnx."))
        }

        val partFile = File(onnxDir, "$fileName.part")
        val targetFile = File(onnxDir, fileName)

        runCatching {
            val input = appContext.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Não foi possível abrir o arquivo ONNX.")
            input.use { src ->
                FileOutputStream(partFile).use { dst ->
                    src.copyTo(dst, bufferSize = 64 * 1024)
                }
            }
            if (partFile.length() < 64L) {
                partFile.delete()
                throw IllegalArgumentException("Arquivo .onnx muito pequeno ou inválido.")
            }

            val env = OrtEnvironment.getEnvironment()
            val (inputs, outputs) = OrtSession.SessionOptions().use { opts ->
                opts.setIntraOpNumThreads(2)
                env.createSession(partFile.absolutePath, opts).use { session ->
                    session.inputNames.toList() to session.outputNames.toList()
                }
            }

            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }

            val info = OnnxModelInfo(
                fileName = targetFile.name,
                absolutePath = targetFile.absolutePath,
                sizeBytes = targetFile.length(),
                inputNames = inputs,
                outputNames = outputs,
            )
            writeMeta(File(onnxDir, "${targetFile.name}.meta.json"), info)
            _status.value = collectSnapshot("Modelo ONNX '${info.fileName}' validado (${inputs.size} entradas, ${outputs.size} saídas).")
            info
        }.onFailure { err ->
            partFile.delete()
            _status.value = collectSnapshot("Falha ao importar ONNX: ${err.message}")
        }
    }

    fun deleteModel(path: String) {
        File(path).delete()
        File("$path.meta.json").delete()
        _status.value = collectSnapshot("Modelo ONNX removido.")
    }

    private fun writeMeta(metaFile: File, info: OnnxModelInfo) {
        val json = JSONObject().apply {
            put("inputNames", JSONArray(info.inputNames))
            put("outputNames", JSONArray(info.outputNames))
        }
        metaFile.writeText(json.toString())
    }

    private fun parseMeta(file: File, metaFile: File): OnnxModelInfo {
        return runCatching {
            val json = JSONObject(metaFile.readText())
            val inputs = buildList {
                val arr = json.optJSONArray("inputNames") ?: JSONArray()
                for (i in 0 until arr.length()) add(arr.optString(i))
            }
            val outputs = buildList {
                val arr = json.optJSONArray("outputNames") ?: JSONArray()
                for (i in 0 until arr.length()) add(arr.optString(i))
            }
            OnnxModelInfo(file.name, file.absolutePath, file.length(), inputs, outputs)
        }.getOrElse {
            OnnxModelInfo(file.name, file.absolutePath, file.length(), emptyList(), emptyList())
        }
    }

    private fun resolveFileName(uri: Uri): String {
        val fromResolver = runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return fromResolver ?: File(uri.path ?: "model.onnx").name
    }
}
