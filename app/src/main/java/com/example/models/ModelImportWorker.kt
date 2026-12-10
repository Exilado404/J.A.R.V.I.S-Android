package com.example.models

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.JarvisApplication
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class ModelImportWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val rawUri = inputData.getString(KEY_SOURCE_URI)
            ?: return Result.failure(workDataOf(KEY_ERROR to "URI de origem ausente."))

        val app = applicationContext as? JarvisApplication
            ?: return Result.failure(workDataOf(KEY_ERROR to "JarvisApplication indisponível."))

        val uri = Uri.parse(rawUri)
        val result = app.container.modelManager.importFromUri(uri) { progress ->
            setProgress(
                workDataOf(
                    KEY_BYTES_COPIED to progress.bytesCopied,
                    KEY_TOTAL_BYTES to progress.totalBytes,
                    KEY_PERCENT to progress.percent,
                ),
            )
        }

        return result.fold(
            onSuccess = { imported ->
                Result.success(
                    workDataOf(
                        KEY_MODEL_ID to imported.id,
                        KEY_MODEL_NAME to imported.displayName,
                        KEY_PERCENT to 100,
                    ),
                )
            },
            onFailure = { err ->
                Result.failure(
                    workDataOf(
                        KEY_ERROR to (err.message ?: "Falha na importação do modelo GGUF."),
                    ),
                )
            },
        )
    }

    companion object {
        const val KEY_SOURCE_URI = "source_uri"
        const val KEY_BYTES_COPIED = "bytes_copied"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_PERCENT = "percent"
        const val KEY_MODEL_ID = "model_id"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_ERROR = "error"
        private const val UNIQUE_IMPORT_WORK_NAME = "jarvis_gguf_model_import"

        fun enqueue(context: Context, uri: Uri): UUID {
            val request = OneTimeWorkRequestBuilder<ModelImportWorker>()
                .setInputData(Data.Builder().putString(KEY_SOURCE_URI, uri.toString()).build())
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_IMPORT_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request,
            )
            return request.id
        }

        fun observeImportWork(context: Context): Flow<List<WorkInfo>> =
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .getWorkInfosForUniqueWorkFlow(UNIQUE_IMPORT_WORK_NAME)
            }.getOrElse { kotlinx.coroutines.flow.flowOf(emptyList()) }

        fun cancelActiveImport(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(UNIQUE_IMPORT_WORK_NAME)
            }
        }
    }
}
