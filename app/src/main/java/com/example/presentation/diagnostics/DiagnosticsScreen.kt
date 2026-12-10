package com.example.presentation.diagnostics

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.DiagnosticLogEntity
import com.example.data.local.entity.LogLevel
import com.example.data.local.entity.OperationLogEntity
import com.example.inference.EngineState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    uiState: DiagnosticsUiState,
    onRefresh: () -> Unit,
    onClearLogs: () -> Unit,
    onExportJson: () -> Unit = {},
    onDismissExport: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val report = uiState.report
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text = "Diagnóstico", style = MaterialTheme.typography.headlineMedium)
        Text(
            text = "Telemetria verificável de hardware, motor GGUF, banco e auditoria",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = onRefresh,
                enabled = !uiState.isRefreshing,
                modifier = Modifier.testTag("diagnostics_refresh_button"),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Atualizar")
            }
            FilledTonalButton(
                onClick = onExportJson,
                modifier = Modifier.testTag("diagnostics_export_json_button"),
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Exportar JSON")
            }
            OutlinedButton(
                onClick = onClearLogs,
                enabled = uiState.logs.isNotEmpty(),
                modifier = Modifier.testTag("diagnostics_clear_logs_button"),
            ) {
                Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Limpar logs")
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (report == null && uiState.isRefreshing) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().testTag("diagnostics_list"),
            ) {
                if (report != null) {
                    item {
                        DiagnosticSectionCard(title = "Aplicação e Persistência Local", icon = Icons.Filled.Storage) {
                            DiagnosticRow("App inicializado", if (report.appInitialized) "Sim" else "Não")
                            DiagnosticRow("Versão do app", report.appVersionLabel)
                            DiagnosticRow("Aparelho / ABI", "${report.deviceModelLabel} • ${report.supportedAbis}")
                            DiagnosticRow("Sistema", report.androidVersionLabel)
                            DiagnosticRow(
                                label = "Banco SQLite/Room",
                                value = if (report.databaseOperational) "Operacional" else "Falha",
                                valueModifier = Modifier.testTag("diag_db_status"),
                            )
                            DiagnosticRow(
                                label = "Registros locais",
                                value = "${report.conversationCount} conv. • ${report.messageCount} msg • ${report.taskCount} tarefas • ${report.memoryCount} mem.",
                            )
                        }
                    }

                    item {
                        DiagnosticSectionCard(title = "Motor de IA e Telemetria", icon = Icons.Filled.Memory) {
                            DiagnosticRow("Implementação", report.engineName)
                            DiagnosticRow(
                                label = "Estado do motor",
                                value = report.engineState.labelPtBr,
                                highlight = report.engineState == EngineState.READY,
                                valueModifier = Modifier.testTag("diag_engine_state"),
                            )
                            DiagnosticRow("Modelo carregado", if (report.isModelLoaded) "Sim (${report.activeArchitectureLabel})" else "Não")
                            DiagnosticRow("RAM do sistema", report.deviceRamSummary)
                            DiagnosticRow("Memória do processo", report.appProcessMemorySummary)
                            DiagnosticRow("Armazenamento interno", report.internalStorageSummary)
                            DiagnosticRow("RAM do motor", report.engineRamUsage)
                            DiagnosticRow("Estado térmico", report.thermalStatus)
                            DiagnosticRow("Tempo de carga / TTFT", "${report.engineLoadTimeLabel} / ${report.engineTtftLabel}")
                            DiagnosticRow("Taxa de geração", report.inferenceThroughput)
                            DiagnosticRow("Caminho ativo", report.preferredModelPath, monospace = true)
                        }
                    }

                    item {
                        DiagnosticSectionCard(title = "Sincronização e Política de Permissões", icon = Icons.Filled.Security) {
                            DiagnosticRow("Sincronização", report.syncStatusLabel)
                            DiagnosticRow("Memórias pendentes de sync", report.pendingSharedMemories.toString())
                            if (report.syncDetailsNote.isNotBlank()) {
                                DiagnosticRow("Detalhe sync", report.syncDetailsNote)
                            }
                            DiagnosticRow("Executor autônomo", if (uiState.permissionSnapshot.autonomousExecutorActive) "Ativo" else "Desativado")
                            DiagnosticRow("Terminal local", if (uiState.permissionSnapshot.terminalEnabled) "Ativo" else "Bloqueado")
                            DiagnosticRow("Pastas SAF autorizadas", uiState.permissionSnapshot.safTreeAuthorizedCount.toString())
                            DiagnosticRow("Alteração de sistema", if (uiState.permissionSnapshot.systemSettingsModificationAllowed) "Permitida" else "Bloqueada")
                        }
                    }
                }

                if (uiState.auditedOperations.isNotEmpty()) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.FactCheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Auditoria de Ferramentas (${uiState.auditedOperations.size})", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    items(uiState.auditedOperations, key = { it.id }) { op ->
                        AuditedOperationCard(op)
                    }
                }

                item {
                    Text("Eventos e Erros Recentes (${uiState.logs.size})", style = MaterialTheme.typography.titleMedium)
                }

                if (uiState.logs.isEmpty()) {
                    item {
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Nenhum evento registrado no histórico de diagnóstico.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                } else {
                    items(uiState.logs, key = { it.id }) { log ->
                        DiagnosticLogCard(log = log)
                    }
                }
            }
        }
    }

    val exported = uiState.exportedJsonPreview
    if (exported != null) {
        AlertDialog(
            onDismissRequest = onDismissExport,
            title = { Text("Diagnóstico JSON Sanitizado (sem segredos)") },
            text = {
                LazyColumn(modifier = Modifier.height(320.dp)) {
                    item {
                        Text(
                            text = exported,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { clipboard.setText(AnnotatedString(exported)) }) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copiar JSON")
                }
            },
            dismissButton = { TextButton(onClick = onDismissExport) { Text("Fechar") } },
        )
    }
}

@Composable
private fun AuditedOperationCard(op: OperationLogEntity) {
    Card(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${op.toolName} • ${op.decision}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(formatLogTimestamp(op.createdAt), style = MaterialTheme.typography.labelSmall)
            }
            Text("Alvo: ${op.targetSummary}", style = MaterialTheme.typography.bodySmall)
            Text(
                "Resultado: ${op.outcome} • verificada=${op.verified} (${op.durationMs}ms)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DiagnosticSectionCard(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    Card(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(text = title, style = MaterialTheme.typography.titleMedium)
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
            content()
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
    highlight: Boolean = false,
    monospace: Boolean = false,
    valueModifier: Modifier = Modifier,
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.45f))
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = if (monospace) FontFamily.Monospace else MaterialTheme.typography.bodySmall.fontFamily,
            ),
            color = if (highlight) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface,
            modifier = valueModifier.weight(0.55f),
        )
    }
}

@Composable
private fun DiagnosticLogCard(log: DiagnosticLogEntity) {
    val badgeColor = when (log.level) {
        LogLevel.ERROR -> MaterialTheme.colorScheme.errorContainer
        LogLevel.WARN -> MaterialTheme.colorScheme.secondaryContainer
        LogLevel.INFO -> MaterialTheme.colorScheme.surfaceVariant
    }
    val badgeTextColor = when (log.level) {
        LogLevel.ERROR -> MaterialTheme.colorScheme.onErrorContainer
        LogLevel.WARN -> MaterialTheme.colorScheme.onSecondaryContainer
        LogLevel.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().testTag("diagnostic_log_${log.id}"),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Surface(color = badgeColor, shape = MaterialTheme.shapes.small) {
                    Text(
                        text = buildString {
                            append(log.level.labelPtBr)
                            append(" • ")
                            append(log.component)
                            if (!log.errorCode.isNullOrBlank()) append(" (${log.errorCode})")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeTextColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(formatLogTimestamp(log.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(log.message, style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun formatLogTimestamp(epochMillis: Long): String =
    SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date(epochMillis))
