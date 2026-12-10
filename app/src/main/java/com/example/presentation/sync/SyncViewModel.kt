package com.example.presentation.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.crypto.PairingQrPayload
import com.example.crypto.QrBitMatrixData
import com.example.crypto.QrPairingCodec
import com.example.data.local.entity.MemoryConflictEntity
import com.example.data.local.entity.PairedDeviceEntity
import com.example.data.local.entity.SyncEventEntity
import com.example.data.repository.MemoryRepository
import com.example.data.repository.SettingsRepository
import com.example.sync.SyncEngine
import com.example.sync.WorkerHealthStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PendingSasChallenge(
    val peerPayload: PairingQrPayload,
    val expectedSas: String,
)

data class SyncUiState(
    val workerUrl: String = "",
    val vaultId: String = "",
    val localDeviceId: String = "",
    val cloudSyncEnabled: Boolean = false,
    val localQrJson: String = "",
    val localQrMatrix: QrBitMatrixData? = null,
    val healthStatus: WorkerHealthStatus? = null,
    val devices: List<PairedDeviceEntity> = emptyList(),
    val outboxEvents: List<SyncEventEntity> = emptyList(),
    val conflicts: List<MemoryConflictEntity> = emptyList(),
    val pendingSasChallenge: PendingSasChallenge? = null,
    val statusMessage: String? = null,
    val isBusy: Boolean = false,
)

class SyncViewModel(
    private val syncEngine: SyncEngine,
    private val settingsRepository: SettingsRepository,
    private val memoryRepository: MemoryRepository,
) : ViewModel() {

    private val localQrJsonFlow = MutableStateFlow("")
    private val localQrMatrixFlow = MutableStateFlow<QrBitMatrixData?>(null)
    private val healthFlow = MutableStateFlow<WorkerHealthStatus?>(null)
    private val sasChallengeFlow = MutableStateFlow<PendingSasChallenge?>(null)
    private val statusMessageFlow = MutableStateFlow<String?>(null)
    private val busyFlow = MutableStateFlow(false)

    init {
        refreshLocalQr()
    }

    private val dataSourcesFlow = combine(
        settingsRepository.observeSettings(),
        syncEngine.observeDevices(),
        syncEngine.observeSyncEvents(40),
        syncEngine.observeConflicts(),
    ) { settings, devices, events, conflicts ->
        SyncSources(settings, devices, events, conflicts)
    }

    val uiState: StateFlow<SyncUiState> = combine(
        dataSourcesFlow,
        localQrJsonFlow,
        localQrMatrixFlow,
        healthFlow,
        combine(sasChallengeFlow, statusMessageFlow, busyFlow, ::Triple),
    ) { sources, qrJson, qrMatrix, health, (challenge, msg, busy) ->
        val localId = runCatching { syncEngine.getOrCreateLocalIdentity().deviceId }.getOrDefault(sources.settings.localDeviceId)
        SyncUiState(
            workerUrl = sources.settings.cloudflareWorkerUrl,
            vaultId = sources.settings.vaultId,
            localDeviceId = localId,
            cloudSyncEnabled = sources.settings.cloudSyncEnabled,
            localQrJson = qrJson,
            localQrMatrix = qrMatrix,
            healthStatus = health,
            devices = sources.devices,
            outboxEvents = sources.events,
            conflicts = sources.conflicts,
            pendingSasChallenge = challenge,
            statusMessage = msg,
            isBusy = busy,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SyncUiState(),
    )

    fun refreshLocalQr() {
        viewModelScope.launch {
            runCatching {
                val payload = syncEngine.buildLocalPairingQrPayload()
                val json = QrPairingCodec.encodePayload(payload)
                val matrix = QrPairingCodec.generateQrMatrix(json, 180)
                localQrJsonFlow.value = json
                localQrMatrixFlow.value = matrix
            }
        }
    }

    fun testWorkerHealth(workerUrl: String) {
        viewModelScope.launch {
            busyFlow.value = true
            syncEngine.testConnection(workerUrl)
                .onSuccess { health ->
                    healthFlow.value = health
                    settingsRepository.updateSettings(cloudflareWorkerUrl = workerUrl)
                    statusMessageFlow.value = "Conexão validada: serviço=${health.service}, D1 ok=${health.ok}."
                    refreshLocalQr()
                }
                .onFailure { err ->
                    statusMessageFlow.value = "Falha no healthcheck: ${err.message}"
                }
            busyFlow.value = false
        }
    }

    fun bootstrapOwner(workerUrl: String, adminToken: String, vaultId: String) {
        viewModelScope.launch {
            busyFlow.value = true
            syncEngine.bootstrapAsOwner(workerUrl, adminToken, vaultId.ifBlank { null })
                .onSuccess { createdVaultId ->
                    statusMessageFlow.value = "Cofre '${createdVaultId.take(12)}…' inicializado como OWNER (época 1)."
                    refreshLocalQr()
                }
                .onFailure { statusMessageFlow.value = "Falha no bootstrap: ${it.message}" }
            busyFlow.value = false
        }
    }

    fun prepareMemberQrPairing(rawQrPayload: String) {
        val parsed = QrPairingCodec.decodePayload(rawQrPayload)
        parsed.onSuccess { peer ->
            val sas = syncEngine.computeSasForPeer(peer)
            sasChallengeFlow.value = PendingSasChallenge(peerPayload = peer, expectedSas = sas)
        }.onFailure {
            statusMessageFlow.value = "QR Code inválido: ${it.message}"
        }
    }

    fun confirmMemberPairingWithSas(enteredSas: String) {
        val challenge = sasChallengeFlow.value ?: return
        viewModelScope.launch {
            busyFlow.value = true
            syncEngine.pairMemberWithSas(challenge.peerPayload, enteredSas)
                .onSuccess { paired ->
                    sasChallengeFlow.value = null
                    statusMessageFlow.value = "Dispositivo '${paired.deviceName}' pareado (envelope X25519 enviado)."
                }
                .onFailure { statusMessageFlow.value = "Erro no pareamento: ${it.message}" }
            busyFlow.value = false
        }
    }

    fun acceptPendingKeys(workerUrl: String, vaultId: String) {
        viewModelScope.launch {
            busyFlow.value = true
            syncEngine.acceptPendingKeyEnvelopes(workerUrl, vaultId)
                .onSuccess { ep ->
                    statusMessageFlow.value = "Chaves E2EE confirmadas até a época $ep."
                    refreshLocalQr()
                }
                .onFailure { statusMessageFlow.value = "Falha ao receber envelope: ${it.message}" }
            busyFlow.value = false
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            busyFlow.value = true
            syncEngine.syncNow()
                .onSuccess { summary ->
                    statusMessageFlow.value = summary.message
                    syncEngine.refreshRemoteDevices()
                }
                .onFailure { statusMessageFlow.value = "Erro na sincronização: ${it.message}" }
            busyFlow.value = false
        }
    }

    fun revokeDevice(targetDeviceId: String) {
        viewModelScope.launch {
            busyFlow.value = true
            syncEngine.revokeDeviceAndRotateEpoch(targetDeviceId)
                .onSuccess { newEpoch ->
                    statusMessageFlow.value = "Dispositivo revogado atomicamente; nova época do cofre = $newEpoch."
                }
                .onFailure { statusMessageFlow.value = "Falha ao revogar dispositivo: ${it.message}" }
            busyFlow.value = false
        }
    }

    fun resolveConflictKeepLocal(globalId: String) {
        viewModelScope.launch {
            memoryRepository.resolveConflictKeepLocal(globalId)
            statusMessageFlow.value = "Conflito resolvido mantendo versão local (agendado novo push)."
        }
    }

    fun resolveConflictAcceptRemote(globalId: String) {
        viewModelScope.launch {
            memoryRepository.resolveConflictAcceptRemote(globalId)
            statusMessageFlow.value = "Conflito resolvido adotando versão remota."
        }
    }

    fun toggleCloudSync(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateSettings(cloudSyncEnabled = enabled)
        }
    }

    fun dismissSasChallenge() {
        sasChallengeFlow.value = null
    }

    fun dismissStatus() {
        statusMessageFlow.value = null
    }

    private data class SyncSources(
        val settings: com.example.data.local.entity.AppSettingsEntity,
        val devices: List<PairedDeviceEntity>,
        val events: List<SyncEventEntity>,
        val conflicts: List<MemoryConflictEntity>,
    )
}
