package com.example.presentation.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agent.AuditLogger
import com.example.agent.DiagnosticManager
import com.example.agent.PermissionManager
import com.example.agent.PermissionPolicySnapshot
import com.example.agent.SystemDiagnosticsReport
import com.example.data.local.entity.DiagnosticLogEntity
import com.example.data.local.entity.OperationLogEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DiagnosticsUiState(
    val report: SystemDiagnosticsReport? = null,
    val logs: List<DiagnosticLogEntity> = emptyList(),
    val auditedOperations: List<OperationLogEntity> = emptyList(),
    val permissionSnapshot: PermissionPolicySnapshot = PermissionPolicySnapshot(
        autonomousExecutorActive = false,
        terminalEnabled = false,
        safTreeAuthorizedCount = 0,
        systemSettingsModificationAllowed = false,
    ),
    val exportedJsonPreview: String? = null,
    val isRefreshing: Boolean = false,
)

class DiagnosticsViewModel(
    private val diagnosticManager: DiagnosticManager,
    private val permissionManager: PermissionManager,
    private val auditLogger: AuditLogger? = null,
) : ViewModel() {

    private val reportFlow = MutableStateFlow<SystemDiagnosticsReport?>(null)
    private val snapshotFlow = MutableStateFlow(permissionManager.getPolicySnapshot())
    private val exportedJsonFlow = MutableStateFlow<String?>(null)
    private val refreshingFlow = MutableStateFlow(false)

    val uiState: StateFlow<DiagnosticsUiState> = combine(
        reportFlow,
        diagnosticManager.observeRecentLogs(50),
        auditLogger?.observeRecentOperations(40) ?: flowOf(emptyList()),
        snapshotFlow,
        combine(exportedJsonFlow, refreshingFlow, ::Pair),
    ) { report, logs, ops, permSnapshot, (exportedJson, refreshing) ->
        DiagnosticsUiState(
            report = report,
            logs = logs,
            auditedOperations = ops,
            permissionSnapshot = permSnapshot,
            exportedJsonPreview = exportedJson,
            isRefreshing = refreshing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DiagnosticsUiState(isRefreshing = true),
    )

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            refreshingFlow.value = true
            try {
                reportFlow.value = diagnosticManager.collectReport()
                snapshotFlow.value = permissionManager.collectPolicySnapshot()
            } finally {
                refreshingFlow.value = false
            }
        }
    }

    fun exportSanitizedJson() {
        viewModelScope.launch {
            exportedJsonFlow.value = diagnosticManager.exportDiagnosticsJson(30)
        }
    }

    fun dismissExportPreview() {
        exportedJsonFlow.value = null
    }

    fun clearLogs() {
        viewModelScope.launch {
            diagnosticManager.clearLogs()
            reportFlow.value = diagnosticManager.collectReport()
        }
    }
}
