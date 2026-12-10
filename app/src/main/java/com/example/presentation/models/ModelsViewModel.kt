package com.example.presentation.models

import android.app.Application
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import com.example.audio.WhisperVoiceManager
import com.example.audio.WhisperVoiceState
import com.example.data.local.entity.LocalModelEntity
import com.example.inference.EngineDiagnostics
import com.example.inference.HardwareTelemetryCollector
import com.example.inference.HardwareTelemetrySnapshot
import com.example.inference.InferenceEngine
import com.example.models.ModelImportWorker
import com.example.models.ModelManager
import com.example.models.OnnxModelManager
import com.example.models.OnnxRuntimeStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ImportProgressUi(
    val isRunning: Boolean = false,
    val percent: Int = 0,
    val bytesCopiedMb: Long = 0,
    val totalMb: Long = 0,
    val message: String? = null,
)

data class ModelsUiState(
    val models: List<LocalModelEntity> = emptyList(),
    val activeModel: LocalModelEntity? = null,
    val engineDiagnostics: EngineDiagnostics? = null,
    val hardwareSnapshot: HardwareTelemetrySnapshot? = null,
    val ramAdvisory: String? = null,
    val importProgress: ImportProgressUi = ImportProgressUi(),
    val statusNotice: String? = null,
    val isLoadingEngine: Boolean = false,
    val whisperState: WhisperVoiceState = WhisperVoiceState(),
    val onnxStatus: OnnxRuntimeStatus? = null,
)

class ModelsViewModel(
    private val app: Application,
    private val modelManager: ModelManager,
    private val inferenceEngine: InferenceEngine,
    private val telemetryCollector: HardwareTelemetryCollector,
    private val whisperVoiceManager: WhisperVoiceManager? = null,
    private val onnxModelManager: OnnxModelManager? = null,
) : ViewModel() {

    private val statusNoticeFlow = MutableStateFlow<String?>(null)
    private val loadingEngineFlow = MutableStateFlow(false)
    private val hardwareFlow = MutableStateFlow<HardwareTelemetrySnapshot?>(null)

    init {
        refreshHardwareAndIntegrity()
    }

    private val workFlow = ModelImportWorker.observeImportWork(app)

    private val secondaryRuntimesFlow = combine(
        whisperVoiceManager?.state ?: flowOf(WhisperVoiceState()),
        onnxModelManager?.status ?: flowOf(null),
    ) { whisper, onnx -> whisper to onnx }

    val uiState: StateFlow<ModelsUiState> = combine(
        modelManager.observeModels(),
        inferenceEngine.diagnostics,
        workFlow,
        hardwareFlow,
        combine(statusNoticeFlow, loadingEngineFlow, secondaryRuntimesFlow) { n, l, s -> Triple(n, l, s) },
    ) { models, engineDiag, workInfos, hw, (notice, isLoading, secondary) ->
        val (whisper, onnx) = secondary
        val latestWork = workInfos.firstOrNull()
        val importUi = when (latestWork?.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING -> {
                val pct = latestWork.progress.getInt(ModelImportWorker.KEY_PERCENT, 0)
                val copied = latestWork.progress.getLong(ModelImportWorker.KEY_BYTES_COPIED, 0L) / (1024L * 1024L)
                val total = latestWork.progress.getLong(ModelImportWorker.KEY_TOTAL_BYTES, 0L) / (1024L * 1024L)
                ImportProgressUi(
                    isRunning = true,
                    percent = pct,
                    bytesCopiedMb = copied,
                    totalMb = total,
                    message = "Copiando e calculando SHA-256 em segundo plano (WorkManager)…",
                )
            }
            WorkInfo.State.FAILED -> ImportProgressUi(
                isRunning = false,
                message = latestWork.outputData.getString(ModelImportWorker.KEY_ERROR) ?: "Falha na importação.",
            )
            else -> ImportProgressUi()
        }
        val active = models.firstOrNull { it.isActiveDefault }
        val advisory = active?.let { telemetryCollector.buildMemoryAdvisory(it.sizeBytes, 2048) }

        ModelsUiState(
            models = models,
            activeModel = active,
            engineDiagnostics = engineDiag,
            hardwareSnapshot = hw,
            ramAdvisory = advisory,
            importProgress = importUi,
            statusNotice = notice,
            isLoadingEngine = isLoading,
            whisperState = whisper,
            onnxStatus = onnx,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ModelsUiState(),
    )

    fun startImport(uri: Uri) {
        statusNoticeFlow.value = "Importação iniciada via SAF."
        ModelImportWorker.enqueue(app, uri)
    }

    fun cancelImport() {
        ModelImportWorker.cancelActiveImport(app)
        statusNoticeFlow.value = "Cancelamento solicitado; arquivo .part temporário será removido."
    }

    fun selectActiveModel(modelId: String) {
        viewModelScope.launch {
            modelManager.setActiveDefaultModel(modelId)
                .onSuccess { statusNoticeFlow.value = "Modelo '${it.displayName}' definido como padrão." }
                .onFailure { statusNoticeFlow.value = it.message }
        }
    }

    fun loadActiveModel() {
        viewModelScope.launch {
            loadingEngineFlow.value = true
            modelManager.loadActiveModelIntoEngine()
                .onSuccess { statusNoticeFlow.value = "Modelo carregado com sucesso no motor nativo (mmap)." }
                .onFailure { statusNoticeFlow.value = "Falha ao carregar modelo: ${it.message}" }
            refreshHardwareAndIntegrity()
            loadingEngineFlow.value = false
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            inferenceEngine.unload()
            statusNoticeFlow.value = "Modelo descarregado da memória."
            refreshHardwareAndIntegrity()
        }
    }

    fun deleteManagedModel(modelId: String) {
        viewModelScope.launch {
            modelManager.deleteManagedModel(modelId)
                .onSuccess { statusNoticeFlow.value = "Cópia gerenciada removida (arquivo externo original preservado)." }
                .onFailure { statusNoticeFlow.value = it.message }
        }
    }

    fun importWhisperModel(uri: Uri) {
        val mgr = whisperVoiceManager ?: return
        viewModelScope.launch {
            mgr.importWhisperModel(uri)
                .onSuccess { statusNoticeFlow.value = "Modelo Whisper '${it.fileName}' importado para voz offline." }
                .onFailure { statusNoticeFlow.value = "Erro Whisper: ${it.message}" }
        }
    }

    fun selectWhisperModel(path: String) {
        whisperVoiceManager?.selectActiveModel(path)
    }

    fun deleteWhisperModel(path: String) {
        whisperVoiceManager?.deleteModel(path)
        statusNoticeFlow.value = "Modelo Whisper removido."
    }

    fun importOnnxModel(uri: Uri) {
        val mgr = onnxModelManager ?: return
        viewModelScope.launch {
            mgr.importOnnxModel(uri)
                .onSuccess { statusNoticeFlow.value = "Modelo ONNX '${it.fileName}' validado e pronto." }
                .onFailure { statusNoticeFlow.value = "Erro ONNX: ${it.message}" }
        }
    }

    fun deleteOnnxModel(path: String) {
        onnxModelManager?.deleteModel(path)
        statusNoticeFlow.value = "Modelo ONNX removido."
    }

    fun refreshHardwareAndIntegrity() {
        viewModelScope.launch {
            modelManager.verifyIntegrity()
            whisperVoiceManager?.refreshModels()
            onnxModelManager?.refresh()
            hardwareFlow.value = telemetryCollector.collect()
        }
    }

    fun dismissNotice() {
        statusNoticeFlow.value = null
    }
}
