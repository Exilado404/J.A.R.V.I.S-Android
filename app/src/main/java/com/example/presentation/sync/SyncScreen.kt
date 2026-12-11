package com.example.presentation.sync

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.crypto.QrBitMatrixData
import com.example.data.local.entity.DevicePairingStatus
import com.example.data.local.entity.DeviceRole

@Composable
fun SyncScreen(
    uiState: SyncUiState,
    onTestHealth: (String) -> Unit,
    onBootstrapOwner: (String, String, String) -> Unit,
    onPreparePairQr: (String) -> Unit,
    onConfirmSas: (String) -> Unit,
    onDismissSas: () -> Unit,
    onAcceptPendingKeys: (String, String) -> Unit,
    onSyncNow: () -> Unit,
    onRevokeDevice: (String) -> Unit,
    onResolveKeepLocal: (String) -> Unit,
    onResolveAcceptRemote: (String) -> Unit,
    onToggleCloudSync: (Boolean) -> Unit,
    onDismissStatus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val clipboard = LocalClipboardManager.current
    var workerUrlDraft by remember(uiState.workerUrl) { mutableStateOf(uiState.workerUrl) }
    var vaultIdDraft by remember(uiState.vaultId) { mutableStateOf(uiState.vaultId) }
    var adminTokenDraft by remember { mutableStateOf("") }
    var peerQrDraft by remember { mutableStateOf("") }
    var sasInputDraft by remember { mutableStateOf("") }
    var confirmRevokeDeviceId by remember { mutableStateOf<String?>(null) }
    var showQrScanner by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text("Sincronização E2EE", style = MaterialTheme.typography.headlineMedium)
        Text(
            "XChaCha20-Poly1305 • X25519 • Ed25519 • Somente memórias SHARED",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (!uiState.statusMessage.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(uiState.statusMessage, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismissStatus) { Text("OK") }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        LazyColumn(
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().testTag("sync_list"),
        ) {
            item {
                Card(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.CloudDone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Servidor Cloudflare Worker", style = MaterialTheme.typography.titleMedium)
                        }
                        OutlinedTextField(
                            value = workerUrlDraft,
                            onValueChange = { workerUrlDraft = it },
                            label = { Text("URL HTTPS do Worker") },
                            placeholder = { Text("https://jarvis-sync-worker.seu-subdominio.workers.dev") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("sync_worker_url_input"),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalButton(
                                onClick = { onTestHealth(workerUrlDraft) },
                                enabled = workerUrlDraft.isNotBlank() && !uiState.isBusy,
                                modifier = Modifier.testTag("sync_test_connection_button"),
                            ) {
                                Text("Testar Conexão")
                            }
                            Button(
                                onClick = onSyncNow,
                                enabled = uiState.vaultId.isNotBlank() && uiState.cloudSyncEnabled && !uiState.isBusy,
                                modifier = Modifier.testTag("sync_now_button"),
                            ) {
                                Icon(Icons.Filled.Sync, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Sincronizar Agora")
                            }
                        }
                        uiState.healthStatus?.let { h ->
                            Text(
                                "Health OK • Cofres: ${h.vaultCount} • Época máx: ${h.currentEpoch ?: 0}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Sincronização ativa neste dispositivo", style = MaterialTheme.typography.bodyMedium)
                            Switch(checked = uiState.cloudSyncEnabled, onCheckedChange = onToggleCloudSync)
                        }
                    }
                }
            }

            item {
                Card(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Inicialização ou Ingresso no Cofre", style = MaterialTheme.typography.titleMedium)
                        }
                        OutlinedTextField(
                            value = vaultIdDraft,
                            onValueChange = { vaultIdDraft = it },
                            label = { Text("Vault ID (deixe vazio ao criar novo OWNER)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = adminTokenDraft,
                            onValueChange = { adminTokenDraft = it },
                            label = { Text("JARVIS_ADMIN_TOKEN (apenas para bootstrap OWNER)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onBootstrapOwner(workerUrlDraft, adminTokenDraft, vaultIdDraft) },
                                enabled = workerUrlDraft.isNotBlank() && adminTokenDraft.isNotBlank() && !uiState.isBusy,
                            ) {
                                Text("Criar Cofre OWNER")
                            }
                            OutlinedButton(
                                onClick = { onAcceptPendingKeys(workerUrlDraft, vaultIdDraft) },
                                enabled = workerUrlDraft.isNotBlank() && vaultIdDraft.isNotBlank() && !uiState.isBusy,
                            ) {
                                Text("Aceitar Chave (MEMBER)")
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Filled.QrCode2, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("QR Code e Pareamento SAS (6 dígitos)", style = MaterialTheme.typography.titleMedium)
                        }
                        Text(
                            "Device ID local: ${uiState.localDeviceId}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        )
                        uiState.localQrMatrix?.let { matrix ->
                            Surface(color = Color.White, shape = MaterialTheme.shapes.small) {
                                QrMatrixCanvas(
                                    matrix = matrix,
                                    modifier = Modifier.size(168.dp).padding(8.dp),
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(uiState.localQrJson)) },
                            enabled = uiState.localQrJson.isNotBlank(),
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Copiar JSON de Pareamento")
                        }
                        OutlinedTextField(
                            value = peerQrDraft,
                            onValueChange = { peerQrDraft = it },
                            label = { Text("Colar payload QR de outro dispositivo") },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { showQrScanner = true },
                                enabled = uiState.vaultId.isNotBlank() && !uiState.isBusy,
                                modifier = Modifier.testTag("sync_scan_qr_button"),
                            ) {
                                Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Escanear QR")
                            }
                            FilledTonalButton(
                                onClick = { onPreparePairQr(peerQrDraft) },
                                enabled = peerQrDraft.isNotBlank() && uiState.vaultId.isNotBlank() && !uiState.isBusy,
                            ) {
                                Text("Validar QR e SAS")
                            }
                        }
                    }
                }
            }

            if (uiState.conflicts.isNotEmpty()) {
                item {
                    Text("Conflitos de Memória SHARED (${uiState.conflicts.size})", style = MaterialTheme.typography.titleMedium)
                }
                items(uiState.conflicts, key = { it.globalId }) { conflict ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Conflito: ${conflict.localTitle}", style = MaterialTheme.typography.titleSmall)
                            Text("Local: ${conflict.localContent.take(120)}", style = MaterialTheme.typography.bodySmall)
                            Text("Remota (v${conflict.remoteVersion}): ${conflict.remoteContent.take(120)}", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { onResolveKeepLocal(conflict.globalId) }) { Text("Manter local") }
                                OutlinedButton(onClick = { onResolveAcceptRemote(conflict.globalId) }) { Text("Usar remota") }
                            }
                        }
                    }
                }
            }

            item {
                Text("Dispositivos Pareados (${uiState.devices.size})", style = MaterialTheme.typography.titleMedium)
            }
            items(uiState.devices, key = { it.deviceId }) { dev ->
                Card(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "${dev.deviceName} (${dev.role.name})" + if (dev.isLocalDevice) " • Este aparelho" else "",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AssistChip(onClick = {}, label = { Text(dev.status.labelPtBr) })
                            AssistChip(onClick = {}, label = { Text("Época ack: ${dev.confirmedEpoch}") })
                        }
                        if (!dev.isLocalDevice && dev.status != DevicePairingStatus.REVOKED && dev.role != DeviceRole.OWNER) {
                            OutlinedButton(onClick = { confirmRevokeDeviceId = dev.deviceId }) {
                                Text("Revogar e Rotacionar Chave")
                            }
                        }
                    }
                }
            }

            item {
                Text("Outbox Criptografada (${uiState.outboxEvents.size})", style = MaterialTheme.typography.titleMedium)
            }
            items(uiState.outboxEvents, key = { it.eventId }) { ev ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("${ev.op} • ${ev.status.name} • ep ${ev.keyEpoch} • clientSeq=${ev.clientSeq}", style = MaterialTheme.typography.labelMedium)
                        Text(
                            "SHA-256: ${ev.ciphertextSha256.take(24)}…",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            }
        }
    }

    uiState.pendingSasChallenge?.let { ch ->
        AlertDialog(
            onDismissRequest = onDismissSas,
            title = { Text("Confirmar Código SAS") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Dispositivo: ${ch.peerPayload.deviceName}")
                    Text("Código SAS calculado para verificação visual: ${ch.expectedSas}", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = sasInputDraft,
                        onValueChange = { sasInputDraft = it },
                        label = { Text("Digite os 6 dígitos exibidos no outro aparelho") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onConfirmSas(sasInputDraft); sasInputDraft = "" },
                    enabled = sasInputDraft.isNotBlank(),
                ) { Text("Confirmar e Enviar Chave") }
            },
            dismissButton = { TextButton(onClick = onDismissSas) { Text("Cancelar") } },
        )
    }

    val revokeTarget = confirmRevokeDeviceId
    if (revokeTarget != null) {
        AlertDialog(
            onDismissRequest = { confirmRevokeDeviceId = null },
            title = { Text("Revogar dispositivo e rotacionar época?") },
            text = { Text("O dispositivo '$revokeTarget' perderá acesso imediato e uma nova VaultKey será distribuída aos dispositivos ativos.") },
            confirmButton = {
                TextButton(onClick = { onRevokeDevice(revokeTarget); confirmRevokeDeviceId = null }) { Text("Revogar") }
            },
            dismissButton = { TextButton(onClick = { confirmRevokeDeviceId = null }) { Text("Cancelar") } },
        )
    }

    if (showQrScanner) {
        QrCameraScannerDialog(
            onQrDecoded = { decoded ->
                showQrScanner = false
                peerQrDraft = decoded
                onPreparePairQr(decoded)
            },
            onDismiss = { showQrScanner = false },
        )
    }
}

@Composable
private fun QrMatrixCanvas(
    matrix: QrBitMatrixData,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val cellW = size.width / matrix.width.toFloat()
        val cellH = size.height / matrix.height.toFloat()
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix.modules[y * matrix.width + x]) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(x * cellW, y * cellH),
                        size = Size(cellW + 0.5f, cellH + 0.5f),
                    )
                }
            }
        }
    }
}
