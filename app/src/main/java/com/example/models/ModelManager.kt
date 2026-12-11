package com.example.models

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.agent.AuditLogger
import com.example.data.local.dao.LocalModelDao
import com.example.data.local.entity.LocalModelEntity
import com.example.data.local.entity.ModelImportState
import com.example.data.repository.SettingsRepository
import com.example.inference.InferenceEngine
import com.example.inference.ModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

data class SourceModelMetadata(
    val displayName: String,
    val sizeBytes: Long,
    val mimeType: String?,
)

data class ModelImportProgress(
    val bytesCopied: Long,
    val totalBytes: Long,
    val percent: Int,
)

class ModelManager(
    private val context: Context,
    private val localModelDao: LocalModelDao,
    private val settingsRepository: SettingsRepository,
    private val inferenceEngine: InferenceEngine,
    private val auditLogger: AuditLogger,
) {
    private val modelsDir: File
        get() = File(context.applicationContext.filesDir, "models").apply {
            if (!exists()) mkdirs()
        }

    fun observeModels(): Flow<List<LocalModelEntity>> = localModelDao.observeAll()

    fun observeActiveModel(): Flow<LocalModelEntity?> = localModelDao.observeActiveDefault()

    suspend fun getActiveModel(): LocalModelEntity? = localModelDao.getActiveDefault()

    fun readSourceMetadata(uri: Uri): SourceModelMetadata {
        val resolver = context.contentResolver
        var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "modelo.gguf"
        var sizeBytes = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) {
                            cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }
        }
        val mime = runCatching { resolver.getType(uri) }.getOrNull()
        return SourceModelMetadata(
            displayName = displayName,
            sizeBytes = sizeBytes,
            mimeType = mime,
        )
    }

    suspend fun importFromUri(
        uri: Uri,
        onProgress: suspend (ModelImportProgress) -> Unit = {},
    ): Result<LocalModelEntity> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val meta = readSourceMetadata(uri)
        val modelId = UUID.randomUUID().toString()
        val partFile = File(modelsDir, "$modelId.gguf.part")
        val finalFile = File(modelsDir, "$modelId.gguf")

        try {
            val requiredFreeBytes = if (meta.sizeBytes > 0) {
                meta.sizeBytes + SAFETY_MARGIN_BYTES
            } else {
                SAFETY_MARGIN_BYTES
            }
            val freeBytes = runCatching { StatFs(modelsDir.absolutePath).availableBytes }
                .getOrElse { err ->
                    return@withContext Result.failure(
                        IllegalStateException(
                            "Não foi possível verificar o espaço disponível no armazenamento interno: ${err.message ?: err::class.java.simpleName}",
                        ),
                    )
                }
            if (freeBytes < requiredFreeBytes) {
                val neededMb = requiredFreeBytes / (1024L * 1024L)
                val freeMb = freeBytes / (1024L * 1024L)
                return@withContext Result.failure(
                    IllegalStateException(
                        "Espaço insuficiente no armazenamento interno: disponível ${freeMb} MB, necessário ${neededMb} MB (tamanho do modelo + 1 GB de margem).",
                    ),
                )
            }

            val inputStream = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(
                    IllegalStateException("Não foi possível abrir o arquivo selecionado via SAF."),
                )

            val digest = MessageDigest.getInstance("SHA-256")
            var totalCopied = 0L
            val buffer = ByteArray(COPY_BUFFER_BYTES)

            inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        if (!coroutineContext.isActive) {
                            throw CancellationException("Importação cancelada pelo usuário.")
                        }
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            totalCopied += read
                            if (totalCopied % PROGRESS_EMIT_INTERVAL_BYTES < COPY_BUFFER_BYTES || read < COPY_BUFFER_BYTES) {
                                val pct = if (meta.sizeBytes > 0) {
                                    ((totalCopied * 100L) / meta.sizeBytes).toInt().coerceIn(0, 100)
                                } else {
                                    0
                                }
                                onProgress(ModelImportProgress(totalCopied, meta.sizeBytes, pct))
                            }
                        }
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                }
            }

            onProgress(ModelImportProgress(totalCopied, maxOf(totalCopied, meta.sizeBytes), 100))

            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            val streamSha256Hex = digest.digest().joinToString("") { "%02x".format(it) }
            val diskSha256Hex = computeFileSha256(finalFile)
            if (diskSha256Hex != streamSha256Hex) {
                finalFile.delete()
                auditLogger.recordOperation(
                    toolName = "model_import",
                    riskLevel = "LEVEL_1_CONTROLLED_CREATE",
                    decision = "ABORTED_INTEGRITY",
                    targetSummary = meta.displayName,
                    outcome = "SHA256_POST_SYNC_MISMATCH",
                    verified = false,
                    durationMs = System.currentTimeMillis() - startMs,
                )
                return@withContext Result.failure(
                    IllegalStateException("Verificação SHA-256 em disco divergiu após sincronização do arquivo."),
                )
            }
            val sha256Hex = diskSha256Hex
            val gguf = GgufParser.parse(finalFile)
            if (!gguf.isStructurallyValid) {
                finalFile.delete()
                val reason = gguf.failureReason ?: "Arquivo não é um GGUF válido."
                auditLogger.recordOperation(
                    toolName = "model_import",
                    riskLevel = "LEVEL_1_CONTROLLED_CREATE",
                    decision = "ALLOWED",
                    targetSummary = meta.displayName,
                    outcome = "REJECTED_INVALID_GGUF: $reason",
                    verified = true,
                    durationMs = System.currentTimeMillis() - startMs,
                )
                return@withContext Result.failure(IllegalArgumentException(reason))
            }

            val existingDefault = localModelDao.getActiveDefault()
            val shouldBeDefault = existingDefault == null
            val now = System.currentTimeMillis()
            val entity = LocalModelEntity(
                id = modelId,
                displayName = gguf.modelName?.takeIf { it.isNotBlank() }
                    ?: meta.displayName.removeSuffix(".gguf").removeSuffix(".GGUF"),
                sourceFileName = meta.displayName,
                managedFilePath = finalFile.absolutePath,
                sizeBytes = totalCopied,
                sha256 = sha256Hex,
                architecture = gguf.architecture,
                quantizationLabel = gguf.quantizationLabel,
                ggufFileType = gguf.fileTypeCode,
                ggufVersion = gguf.ggufVersion,
                tensorCount = gguf.tensorCount,
                kvCount = gguf.kvCount,
                contextLengthHint = gguf.contextLengthHint,
                hasChatTemplate = gguf.hasChatTemplate,
                supportsThinkingHint = gguf.supportsThinkingHint,
                isStructurallyValid = gguf.isStructurallyValid,
                isRuntimeCompatible = gguf.isRuntimeCompatible,
                compatibilityNote = gguf.compatibilityNote,
                importState = ModelImportState.READY,
                isActiveDefault = shouldBeDefault,
                createdAt = now,
                updatedAt = now,
            )

            localModelDao.upsert(entity)
            if (shouldBeDefault) {
                setActiveDefaultModel(entity.id)
            }

            auditLogger.recordOperation(
                toolName = "model_import",
                riskLevel = "LEVEL_1_CONTROLLED_CREATE",
                decision = "ALLOWED",
                targetSummary = entity.displayName,
                outcome = "IMPORTED_READY (${entity.architecture} ${entity.quantizationLabel})",
                verified = finalFile.exists() && finalFile.length() == totalCopied,
                durationMs = System.currentTimeMillis() - startMs,
                details = mapOf("sha256" to sha256Hex, "sizeBytes" to totalCopied),
            )
            Result.success(entity)
        } catch (ce: CancellationException) {
            partFile.delete()
            auditLogger.recordOperation(
                toolName = "model_import",
                riskLevel = "LEVEL_1_CONTROLLED_CREATE",
                decision = "CANCELLED",
                targetSummary = meta.displayName,
                outcome = "CANCELLED_PART_CLEANED",
                verified = !partFile.exists(),
                durationMs = System.currentTimeMillis() - startMs,
            )
            throw ce
        } catch (t: Throwable) {
            partFile.delete()
            auditLogger.recordOperation(
                toolName = "model_import",
                riskLevel = "LEVEL_1_CONTROLLED_CREATE",
                decision = "ERROR",
                targetSummary = meta.displayName,
                outcome = "FAILED: ${t.message}",
                verified = !partFile.exists(),
                durationMs = System.currentTimeMillis() - startMs,
            )
            Result.failure(t)
        }
    }

    suspend fun setActiveDefaultModel(modelId: String): Result<LocalModelEntity> = withContext(Dispatchers.IO) {
        val model = localModelDao.getById(modelId)
            ?: return@withContext Result.failure(IllegalArgumentException("Modelo não encontrado."))
        val file = File(model.managedFilePath)
        if (!file.exists()) {
            localModelDao.updateImportState(modelId, ModelImportState.MISSING_FILE, System.currentTimeMillis())
            return@withContext Result.failure(
                IllegalStateException("Arquivo gerenciado ausente no disco: ${model.managedFilePath}"),
            )
        }
        val now = System.currentTimeMillis()
        localModelDao.setSingleActiveDefault(modelId, now)
        settingsRepository.updateSettings(
            activeModelId = modelId,
            preferredModelPath = model.managedFilePath,
        )
        Result.success(model.copy(isActiveDefault = true, updatedAt = now))
    }

    suspend fun loadActiveModelIntoEngine(): Result<Unit> {
        val settings = settingsRepository.getSettings()
        val activeModel = localModelDao.getActiveDefault()
        val targetPath = activeModel?.managedFilePath?.takeIf { it.isNotBlank() }
            ?: settings.preferredModelPath
        if (targetPath.isBlank()) {
            return Result.failure(IllegalStateException("Nenhum modelo ativo selecionado."))
        }
        return inferenceEngine.load(
            ModelConfig(
                modelPath = targetPath,
                contextLength = settings.contextLength,
                threads = settings.threadsCount,
                temperature = settings.temperature,
                maxTokens = settings.maxOutputTokens,
                enableThinking = settings.enableThinkingMode,
                useMmap = true,
            ),
        )
    }

    suspend fun verifyIntegrity(): List<LocalModelEntity> = withContext(Dispatchers.IO) {
        val all = localModelDao.getAllOnce()
        val now = System.currentTimeMillis()
        all.map { item ->
            val exists = File(item.managedFilePath).exists()
            val expectedState = if (exists) ModelImportState.READY else ModelImportState.MISSING_FILE
            if (item.importState != expectedState) {
                localModelDao.updateImportState(item.id, expectedState, now)
                item.copy(importState = expectedState, updatedAt = now)
            } else {
                item
            }
        }
    }

    /**
     * Exclui exclusivamente a cópia gerenciada em filesDir/models/, nunca arquivos externos originais.
     */
    suspend fun deleteManagedModel(modelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val model = localModelDao.getById(modelId)
            ?: return@withContext Result.failure(IllegalArgumentException("Modelo não encontrado."))

        if (model.isActiveDefault) {
            val unloadRes = runCatching { inferenceEngine.unload() }.getOrElse { Result.failure(it) }
            if (unloadRes.isFailure) {
                return@withContext Result.failure(
                    unloadRes.exceptionOrNull() ?: IllegalStateException("Não foi possível descarregar o modelo ativo."),
                )
            }
            settingsRepository.updateSettings(activeModelId = "", preferredModelPath = "")
        }

        val managedFile = File(model.managedFilePath)
        val isInsideManagedDir = managedFile.canonicalPath.startsWith(modelsDir.canonicalPath)
        val deletedFile = if (isInsideManagedDir && managedFile.exists()) {
            managedFile.delete() && !managedFile.exists()
        } else {
            true
        }
        if (!deletedFile) {
            auditLogger.recordOperation(
                toolName = "model_delete",
                riskLevel = "LEVEL_3_DESTRUCTIVE_OR_EXEC",
                decision = "FAILED_FILE_LOCKED",
                targetSummary = model.displayName,
                outcome = "DELETE_ABORTED_FILE_STILL_EXISTS",
                verified = false,
                durationMs = System.currentTimeMillis() - startMs,
            )
            return@withContext Result.failure(
                IllegalStateException("Não foi possível excluir '${managedFile.name}' do disco (arquivo em uso ou bloqueado)."),
            )
        }
        localModelDao.deleteById(modelId)

        auditLogger.recordOperation(
            toolName = "model_delete",
            riskLevel = "LEVEL_3_DESTRUCTIVE_OR_EXEC",
            decision = "ALLOWED_CONFIRMED",
            targetSummary = model.displayName,
            outcome = "MANAGED_COPY_DELETED",
            verified = !managedFile.exists(),
            durationMs = System.currentTimeMillis() - startMs,
        )
        Result.success(Unit)
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(COPY_BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val SAFETY_MARGIN_BYTES = 1_073_741_824L // 1 GB
        private const val COPY_BUFFER_BYTES = 256 * 1024
        private const val PROGRESS_EMIT_INTERVAL_BYTES = 4L * 1024L * 1024L
    }
}
