package com.example

import android.content.Context
import com.example.agent.AgentRuntime
import com.example.agent.AuditLogger
import com.example.agent.ConversationManager
import com.example.agent.DiagnosticManager
import com.example.agent.MemoryManager
import com.example.agent.PermissionManager
import com.example.agent.TaskManager
import com.example.audio.PiperTtsManager
import com.example.audio.WhisperVoiceManager
import com.example.crypto.JarvisSecretStore
import com.example.data.local.JarvisDatabase
import com.example.data.repository.ConversationRepository
import com.example.data.repository.DiagnosticRepository
import com.example.data.repository.MemoryRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TaskRepository
import com.example.files.DocumentIndexRepository
import com.example.files.RichDocumentExtractor
import com.example.files.SafFileManager
import com.example.inference.DefaultInferenceEngineFactory
import com.example.inference.EngineResourceCoordinator
import com.example.inference.HardwareTelemetryCollector
import com.example.inference.InferenceBackendType
import com.example.inference.InferenceEngine
import com.example.inference.InferenceEngineFactory
import com.example.models.ModelManager
import com.example.models.OnnxModelManager
import com.example.search.InternetSearchManager
import com.example.sync.CloudflareSyncClient
import com.example.sync.MemorySyncPort
import com.example.sync.SyncEngine
import com.example.tools.ToolFactory
import com.example.tools.ToolRegistry

class JarvisContainer(
    context: Context,
    val database: JarvisDatabase = JarvisDatabase.buildPersistent(context),
    val inferenceEngineFactory: InferenceEngineFactory = DefaultInferenceEngineFactory(context.applicationContext),
    preferredBackend: InferenceBackendType = InferenceBackendType.AUTO,
    val inferenceEngine: InferenceEngine = inferenceEngineFactory.create(preferredBackend),
) {
    private val appContext = context.applicationContext

    val conversationRepository = ConversationRepository(
        conversationDao = database.conversationDao(),
        messageDao = database.messageDao(),
    )
    val taskRepository = TaskRepository(database.taskDao())
    val memoryRepository = MemoryRepository(
        memoryDao = database.memoryDao(),
        memoryHistoryDao = database.memoryHistoryDao(),
        memoryConflictDao = database.memoryConflictDao(),
        syncTombstoneDao = database.syncTombstoneDao(),
        database = database,
    )
    val settingsRepository = SettingsRepository(database.appSettingsDao())
    val diagnosticRepository = DiagnosticRepository(database.diagnosticLogDao())

    val auditLogger = AuditLogger(
        context = appContext,
        operationLogDao = database.operationLogDao(),
    )

    val telemetryCollector = HardwareTelemetryCollector(appContext)

    val safFileManager = SafFileManager(
        context = appContext,
        safGrantDao = database.safGrantDao(),
        auditLogger = auditLogger,
    )

    val permissionManager = PermissionManager(
        pendingApprovalDao = database.pendingApprovalDao(),
        safCountProvider = { safFileManager.countAuthorizedTrees() },
    )

    val conversationManager = ConversationManager(conversationRepository)
    val taskManager = TaskManager(taskRepository)
    val memoryManager = MemoryManager(memoryRepository)
    val internetSearchManager = InternetSearchManager(settingsRepository = settingsRepository)

    val richDocumentExtractor = RichDocumentExtractor(appContext)
    val documentIndexRepository = DocumentIndexRepository(
        context = appContext,
        documentIndexDao = database.documentIndexDao(),
        safFileManager = safFileManager,
        extractor = richDocumentExtractor,
    )
    val whisperVoiceManager = WhisperVoiceManager(appContext)
    val piperTtsManager = PiperTtsManager(appContext)
    val onnxModelManager = OnnxModelManager(appContext)

    val engineResourceCoordinator = EngineResourceCoordinator(
        telemetryCollector = telemetryCollector,
        inferenceEngine = inferenceEngine,
        whisperVoiceManager = whisperVoiceManager,
        piperTtsManager = piperTtsManager,
    )

    val modelManager = ModelManager(
        context = appContext,
        localModelDao = database.localModelDao(),
        settingsRepository = settingsRepository,
        inferenceEngine = inferenceEngine,
        auditLogger = auditLogger,
    )

    val secretStore = JarvisSecretStore(appContext)
    val cloudflareSyncClient = CloudflareSyncClient()
    val syncEngine = SyncEngine(
        secretStore = secretStore,
        settingsRepository = settingsRepository,
        memoryRepository = memoryRepository,
        pairedDeviceDao = database.pairedDeviceDao(),
        syncEventDao = database.syncEventDao(),
        client = cloudflareSyncClient,
        auditLogger = auditLogger,
    )

    val memorySyncPort: MemorySyncPort = syncEngine

    val toolRegistry = ToolRegistry(
        tools = ToolFactory(
            safFileManager = safFileManager,
            internetSearchManager = internetSearchManager,
            memoryManager = memoryManager,
            taskManager = taskManager,
            documentIndexRepository = documentIndexRepository,
        ).buildAllTools(),
        permissionManager = permissionManager,
        auditLogger = auditLogger,
        settingsRepository = settingsRepository,
    )

    val diagnosticManager = DiagnosticManager(
        context = appContext,
        conversationRepository = conversationRepository,
        taskRepository = taskRepository,
        memoryRepository = memoryRepository,
        settingsRepository = settingsRepository,
        diagnosticRepository = diagnosticRepository,
        inferenceEngine = inferenceEngine,
        memorySyncPort = memorySyncPort,
        telemetryCollector = telemetryCollector,
        auditLogger = auditLogger,
    )

    val agentRuntime = AgentRuntime(
        conversationManager = conversationManager,
        settingsRepository = settingsRepository,
        inferenceEngine = inferenceEngine,
        diagnosticManager = diagnosticManager,
        memoryManager = memoryManager,
        taskManager = taskManager,
        toolRegistry = toolRegistry,
        permissionManager = permissionManager,
    )
}
