package com.example.agent

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.example.data.local.entity.DiagnosticLogEntity
import com.example.data.local.entity.LogLevel
import com.example.data.repository.ConversationRepository
import com.example.data.repository.DiagnosticRepository
import com.example.data.repository.MemoryRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TaskRepository
import com.example.inference.EngineState
import com.example.inference.HardwareTelemetryCollector
import com.example.inference.InferenceEngine
import com.example.sync.MemorySyncPort
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class SystemDiagnosticsReport(
    val appInitialized: Boolean,
    val appVersionLabel: String,
    val androidVersionLabel: String,
    val databaseOperational: Boolean,
    val databaseProbeError: String?,
    val conversationCount: Int,
    val messageCount: Int,
    val taskCount: Int,
    val memoryCount: Int,
    val engineName: String,
    val engineState: EngineState,
    val preferredModelPath: String,
    val isModelLoaded: Boolean,
    val engineRamUsage: String,
    val thermalStatus: String,
    val inferenceThroughput: String,
    val syncStatusLabel: String,
    val pendingSharedMemories: Int,
    val deviceModelLabel: String = "Desconhecido",
    val supportedAbis: String = "Indisponível",
    val deviceRamSummary: String = "Indisponível",
    val appProcessMemorySummary: String = "Não medido",
    val internalStorageSummary: String = "Indisponível",
    val deviceThermalSummary: String = "Não medido",
    val engineLoadTimeLabel: String = "Indisponível",
    val engineTtftLabel: String = "Indisponível",
    val activeArchitectureLabel: String = "Indisponível",
    val syncDetailsNote: String = "",
)

class DiagnosticManager(
    private val context: Context,
    private val conversationRepository: ConversationRepository,
    private val taskRepository: TaskRepository,
    private val memoryRepository: MemoryRepository,
    private val settingsRepository: SettingsRepository,
    private val diagnosticRepository: DiagnosticRepository,
    private val inferenceEngine: InferenceEngine,
    private val memorySyncPort: MemorySyncPort,
    private val telemetryCollector: HardwareTelemetryCollector = HardwareTelemetryCollector(context),
    private val auditLogger: AuditLogger? = null,
) {
    fun observeRecentLogs(limit: Int = 50): Flow<List<DiagnosticLogEntity>> =
        diagnosticRepository.observeRecentLogs(limit)

    suspend fun recordEvent(
        level: LogLevel,
        component: String,
        message: String,
        errorCode: String? = null,
    ) {
        diagnosticRepository.record(
            level = level,
            component = component,
            message = message,
            errorCode = errorCode,
        )
    }

    suspend fun clearLogs() {
        diagnosticRepository.clearAll()
    }

    suspend fun collectReport(): SystemDiagnosticsReport {
        val appVersion = readAppVersion()
        val settings = settingsRepository.getSettings()
        val engineDiag = inferenceEngine.getDiagnostics()
        val syncSnapshot = memorySyncPort.getSnapshot()
        val hw = telemetryCollector.collect()

        var dbOk = true
        var dbError: String? = null
        var conversations = 0
        var messages = 0
        var tasks = 0
        var memories = 0

        try {
            conversations = conversationRepository.countConversations()
            messages = conversationRepository.countMessages()
            tasks = taskRepository.countTasks()
            memories = memoryRepository.countAll()
        } catch (t: Throwable) {
            dbOk = false
            dbError = t.message ?: t::class.java.simpleName
        }

        val activeModelDisplay = engineDiag.activeModelPath
            ?: settings.preferredModelPath.ifBlank { "Nenhum modelo configurado" }

        val deviceRamSummary = if (hw.totalRamMb != null && hw.availableRamMb != null) {
            "${hw.availableRamMb} MB livres de ${hw.totalRamMb} MB" + if (hw.isLowMemory) " (Memória baixa!)" else ""
        } else {
            "Indisponível"
        }

        val appMemorySummary = buildString {
            hw.appPssMb?.let { append(String.format(Locale.US, "PSS %.1f MB", it)) }
            hw.appRssMb?.let {
                if (isNotEmpty()) append(" • ")
                append(String.format(Locale.US, "RSS %.1f MB", it))
            }
        }.ifBlank { "Não medido" }

        val storageSummary = if (hw.internalFreeBytes != null && hw.internalTotalBytes != null) {
            val freeGb = hw.internalFreeBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = hw.internalTotalBytes / (1024.0 * 1024.0 * 1024.0)
            String.format(Locale.US, "%.2f GB livres de %.2f GB", freeGb, totalGb)
        } else {
            "Indisponível"
        }

        val modelFileSizeMb = engineDiag.activeModelPath?.let { path ->
            runCatching { File(path).takeIf { it.exists() }?.length()?.div(1024L * 1024L) }.getOrNull()
        }

        val engineRamLabel = if (engineDiag.state != EngineState.UNAVAILABLE && engineDiag.isModelLoaded) {
            buildString {
                append(appMemorySummary)
                if (modelFileSizeMb != null) append(" (GGUF ${modelFileSizeMb} MB mmap)")
            }
        } else {
            "Não medido"
        }

        val engineThermalLabel = if (engineDiag.state != EngineState.UNAVAILABLE && engineDiag.isModelLoaded) {
            hw.thermalStatusLabel
        } else {
            "Não medido"
        }

        val throughputLabel = engineDiag.metrics.lastTokensPerSecond?.let { tps ->
            String.format(Locale.US, "%.2f tok/s (%d tokens)", tps, engineDiag.metrics.lastGeneratedTokens ?: 0)
        } ?: "Indisponível"

        val loadTimeLabel = engineDiag.metrics.loadTimeMs?.let { "${it} ms" } ?: "Indisponível"
        val ttftLabel = engineDiag.metrics.lastTtftMs?.let { "${it} ms" } ?: "Indisponível"

        return SystemDiagnosticsReport(
            appInitialized = true,
            appVersionLabel = appVersion,
            androidVersionLabel = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            databaseOperational = dbOk,
            databaseProbeError = dbError,
            conversationCount = conversations,
            messageCount = messages,
            taskCount = tasks,
            memoryCount = memories,
            engineName = engineDiag.engineName,
            engineState = engineDiag.state,
            preferredModelPath = activeModelDisplay,
            isModelLoaded = engineDiag.isModelLoaded,
            engineRamUsage = engineRamLabel,
            thermalStatus = engineThermalLabel,
            inferenceThroughput = throughputLabel,
            syncStatusLabel = syncSnapshot.status.labelPtBr,
            pendingSharedMemories = syncSnapshot.pendingSharedCount,
            deviceModelLabel = hw.deviceModelLabel,
            supportedAbis = hw.supportedAbis,
            deviceRamSummary = deviceRamSummary,
            appProcessMemorySummary = appMemorySummary,
            internalStorageSummary = storageSummary,
            deviceThermalSummary = hw.thermalStatusLabel,
            engineLoadTimeLabel = loadTimeLabel,
            engineTtftLabel = ttftLabel,
            activeArchitectureLabel = engineDiag.metrics.activeArchitecture ?: "Não detectada",
            syncDetailsNote = syncSnapshot.note,
        )
    }

    /**
     * Exporta JSON de diagnóstico seguro para suporte/auditoria.
     * Não inclui chaves criptográficas, tokens administrativos, histórico privado nem memórias PRIVATE.
     */
    suspend fun exportDiagnosticsJson(recentLogsLimit: Int = 30): String {
        val report = collectReport()
        val ops = auditLogger?.getRecentOperationsOnce(recentLogsLimit).orEmpty()
        val settings = settingsRepository.getSettings()
        return JSONObject().apply {
            put("generatedAt", System.currentTimeMillis())
            put("appVersion", report.appVersionLabel)
            put("androidVersion", report.androidVersionLabel)
            put("deviceModel", report.deviceModelLabel)
            put("supportedAbis", report.supportedAbis)
            put("database", JSONObject().apply {
                put("operational", report.databaseOperational)
                put("conversations", report.conversationCount)
                put("messages", report.messageCount)
                put("tasks", report.taskCount)
                put("memories", report.memoryCount)
            })
            put("hardware", JSONObject().apply {
                put("ram", report.deviceRamSummary)
                put("processMemory", report.appProcessMemorySummary)
                put("internalStorage", report.internalStorageSummary)
                put("thermalStatus", report.deviceThermalSummary)
            })
            put("engine", JSONObject().apply {
                put("name", report.engineName)
                put("state", report.engineState.name)
                put("modelLoaded", report.isModelLoaded)
                put("architecture", report.activeArchitectureLabel)
                put("contextLength", settings.contextLength)
                put("threadsCount", settings.threadsCount)
                put("loadTime", report.engineLoadTimeLabel)
                put("ttft", report.engineTtftLabel)
                put("throughput", report.inferenceThroughput)
            })
            put("sync", JSONObject().apply {
                put("status", report.syncStatusLabel)
                put("pendingSharedCount", report.pendingSharedMemories)
                put("workerConfigured", settings.cloudflareWorkerUrl.isNotBlank())
                put("vaultConfigured", settings.vaultId.isNotBlank())
            })
            put("recentAuditedOperations", JSONArray().apply {
                ops.forEach { op ->
                    put(JSONObject().apply {
                        put("tool", op.toolName)
                        put("riskLevel", op.riskLevel)
                        put("decision", op.decision)
                        put("outcome", op.outcome)
                        put("verified", op.verified)
                        put("durationMs", op.durationMs)
                        put("createdAt", op.createdAt)
                    })
                }
            })
        }.toString(2)
    }

    private fun readAppVersion(): String {
        return try {
            val packageManager = context.packageManager
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(context.packageName, 0)
            }
            val versionName = packageInfo.versionName ?: "1.0"
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
            "$versionName ($versionCode)"
        } catch (_: Throwable) {
            "Indisponível"
        }
    }
}
