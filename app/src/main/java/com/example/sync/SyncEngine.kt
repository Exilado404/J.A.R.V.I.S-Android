package com.example.sync

import android.os.Build
import com.example.agent.AuditLogger
import com.example.crypto.JarvisCrypto
import com.example.crypto.JarvisSecretStore
import com.example.crypto.LocalDeviceIdentity
import com.example.crypto.PairingQrPayload
import com.example.crypto.QrPairingCodec
import com.example.crypto.Rfc8785CanonicalJson
import com.example.data.local.dao.PairedDeviceDao
import com.example.data.local.dao.SyncEventDao
import com.example.data.local.entity.DevicePairingStatus
import com.example.data.local.entity.DeviceRole
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryConflictEntity
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.PairedDeviceEntity
import com.example.data.local.entity.SyncEventEntity
import com.example.data.local.entity.SyncOutboxStatus
import com.example.data.local.entity.SyncState
import com.example.data.repository.MemoryRepository
import com.example.data.repository.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

data class SyncRunSummary(
    val pushedCount: Int,
    val pulledCount: Int,
    val conflictCount: Int,
    val message: String,
)

class SyncEngine(
    private val secretStore: JarvisSecretStore,
    private val settingsRepository: SettingsRepository,
    private val memoryRepository: MemoryRepository,
    private val pairedDeviceDao: PairedDeviceDao,
    private val syncEventDao: SyncEventDao,
    private val client: CloudflareSyncClient,
    private val auditLogger: AuditLogger,
) : MemorySyncPort {

    @Volatile
    private var lastSyncTimestamp: Long? = null

    fun observeDevices(): Flow<List<PairedDeviceEntity>> = pairedDeviceDao.observeAll()

    fun observeSyncEvents(limit: Int = 50): Flow<List<SyncEventEntity>> = syncEventDao.observeRecent(limit)

    fun observeConflicts(): Flow<List<MemoryConflictEntity>> = memoryRepository.observeConflicts()

    fun getOrCreateLocalIdentity(): LocalDeviceIdentity {
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android J.A.R.V.I.S." }
        return secretStore.getOrCreateLocalIdentity(deviceName)
    }

    suspend fun buildLocalPairingQrPayload(): PairingQrPayload {
        val id = getOrCreateLocalIdentity()
        val settings = settingsRepository.getSettings()
        return PairingQrPayload(
            deviceId = id.deviceId,
            deviceName = id.deviceName,
            ed25519PubB64 = JarvisCrypto.encodeBase64(id.ed25519PublicKey32),
            x25519PubB64 = JarvisCrypto.encodeBase64(id.x25519PublicKey32),
            workerUrl = settings.cloudflareWorkerUrl,
            vaultId = settings.vaultId,
        )
    }

    suspend fun buildSignedPairingQrJson(): String {
        val id = getOrCreateLocalIdentity()
        val payload = buildLocalPairingQrPayload()
        return QrPairingCodec.encodeSignedPayload(payload, id.ed25519PrivateKey32)
    }

    fun computeSasForPeer(peer: PairingQrPayload): String {
        val local = getOrCreateLocalIdentity()
        return JarvisCrypto.computeSasCode(
            ed25519PubAB64 = JarvisCrypto.encodeBase64(local.ed25519PublicKey32),
            x25519PubAB64 = JarvisCrypto.encodeBase64(local.x25519PublicKey32),
            ed25519PubBB64 = peer.ed25519PubB64,
            x25519PubBB64 = peer.x25519PubB64,
        )
    }

    suspend fun testConnection(workerUrl: String): Result<WorkerHealthStatus> = withContext(Dispatchers.IO) {
        client.checkHealth(workerUrl)
    }

    suspend fun bootstrapAsOwner(
        workerUrl: String,
        adminToken: String,
        existingVaultId: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val identity = getOrCreateLocalIdentity()
        val vaultId = existingVaultId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val vaultKey = secretStore.getVaultKey(1) ?: JarvisCrypto.randomBytes(32)

        val remote = client.bootstrapVault(workerUrl, adminToken, vaultId, identity)
        remote.onFailure {
            return@withContext Result.failure(it)
        }

        secretStore.saveVaultKey(1, vaultKey)
        val now = System.currentTimeMillis()
        pairedDeviceDao.upsert(
            PairedDeviceEntity(
                deviceId = identity.deviceId,
                deviceName = identity.deviceName,
                role = DeviceRole.OWNER,
                status = DevicePairingStatus.ACTIVE,
                ed25519PubB64 = JarvisCrypto.encodeBase64(identity.ed25519PublicKey32),
                x25519PubB64 = JarvisCrypto.encodeBase64(identity.x25519PublicKey32),
                keyVersion = 1,
                confirmedEpoch = 1,
                sasCode = "OWNER",
                isLocalDevice = true,
                pairedAt = now,
                revokedAt = null,
                updatedAt = now,
            ),
        )
        settingsRepository.updateSettings(
            cloudflareWorkerUrl = workerUrl,
            vaultId = vaultId,
            localDeviceId = identity.deviceId,
            cloudSyncEnabled = true,
        )
        auditLogger.recordOperation(
            toolName = "e2ee_bootstrap_owner",
            riskLevel = "LEVEL_1_CONTROLLED_CREATE",
            decision = "ALLOWED",
            targetSummary = vaultId,
            outcome = "VAULT_BOOTSTRAPPED_EPOCH_1",
            verified = true,
            durationMs = System.currentTimeMillis() - startMs,
        )
        Result.success(vaultId)
    }

    suspend fun pairMemberWithSas(
        peerPayload: PairingQrPayload,
        confirmedSasCode: String,
    ): Result<PairedDeviceEntity> = withContext(Dispatchers.IO) {
        val settings = settingsRepository.getSettings()
        val workerUrl = settings.cloudflareWorkerUrl
        val vaultId = settings.vaultId
        val epoch = secretStore.getCurrentEpoch().coerceAtLeast(1)
        val vaultKey = secretStore.getVaultKey(epoch)
            ?: return@withContext Result.failure(IllegalStateException("VaultKey local ausente para época $epoch."))
        val expectedSas = computeSasForPeer(peerPayload)
        if (confirmedSasCode.trim() != expectedSas) {
            return@withContext Result.failure(IllegalArgumentException("Código SAS incorreto."))
        }
        val local = getOrCreateLocalIdentity()

        client.confirmPairMember(
            rawUrl = workerUrl,
            identity = local,
            vaultId = vaultId,
            memberDeviceId = peerPayload.deviceId,
            memberName = peerPayload.deviceName,
            memberEdPubB64 = peerPayload.ed25519PubB64,
            memberXPubB64 = peerPayload.x25519PubB64,
        ).getOrElse { return@withContext Result.failure(it) }

        val (ephPubB64, cipher) = JarvisCrypto.wrapVaultKeyForRecipient(
            vaultKey32 = vaultKey,
            vaultId = vaultId,
            keyEpoch = epoch,
            senderDeviceId = local.deviceId,
            recipientDeviceId = peerPayload.deviceId,
            recipientX25519Pub32 = JarvisCrypto.decodeBase64(peerPayload.x25519PubB64),
        )
        val envelope = RemoteKeyEnvelopeDto(
            envelopeId = UUID.randomUUID().toString(),
            vaultId = vaultId,
            keyEpoch = epoch,
            senderDeviceId = local.deviceId,
            recipientDeviceId = peerPayload.deviceId,
            ephemeralX25519PubB64 = ephPubB64,
            nonceB64 = JarvisCrypto.encodeBase64(cipher.nonce24),
            ciphertextB64 = JarvisCrypto.encodeBase64(cipher.ciphertextAndTag),
        )
        client.postVaultEnvelopes(workerUrl, local, listOf(envelope))
            .getOrElse { return@withContext Result.failure(it) }

        val now = System.currentTimeMillis()
        val entity = PairedDeviceEntity(
            deviceId = peerPayload.deviceId,
            deviceName = peerPayload.deviceName,
            role = DeviceRole.MEMBER,
            status = DevicePairingStatus.PENDING_KEY,
            ed25519PubB64 = peerPayload.ed25519PubB64,
            x25519PubB64 = peerPayload.x25519PubB64,
            keyVersion = 1,
            confirmedEpoch = 0,
            sasCode = expectedSas,
            isLocalDevice = false,
            pairedAt = now,
            revokedAt = null,
            updatedAt = now,
        )
        pairedDeviceDao.upsert(entity)
        Result.success(entity)
    }

    suspend fun acceptPendingKeyEnvelopes(workerUrl: String, vaultId: String): Result<Int> = withContext(Dispatchers.IO) {
        val local = getOrCreateLocalIdentity()
        val envelopes = client.fetchPendingEnvelopes(workerUrl, local, vaultId)
            .getOrElse { return@withContext Result.failure(it) }
        var maxEpoch = secretStore.getCurrentEpoch()
        var accepted = 0
        for (env in envelopes) {
            val unwrapped = JarvisCrypto.unwrapVaultKeyFromSender(
                recipientX25519Priv32 = local.x25519PrivateKey32,
                recipientX25519Pub32 = local.x25519PublicKey32,
                ephemeralSenderPub32 = JarvisCrypto.decodeBase64(env.ephemeralX25519PubB64),
                vaultId = env.vaultId,
                keyEpoch = env.keyEpoch,
                senderDeviceId = env.senderDeviceId,
                recipientDeviceId = local.deviceId,
                nonce24 = JarvisCrypto.decodeBase64(env.nonceB64),
                ciphertextAndTag = JarvisCrypto.decodeBase64(env.ciphertextB64),
            )
            secretStore.saveVaultKey(env.keyEpoch, unwrapped)
            client.ackEpochKey(workerUrl, local, vaultId, env.keyEpoch)
                .getOrElse { return@withContext Result.failure(it) }
            maxEpoch = maxOf(maxEpoch, env.keyEpoch)
            accepted += 1
        }
        if (accepted > 0) {
            settingsRepository.updateSettings(
                cloudflareWorkerUrl = workerUrl,
                vaultId = vaultId,
                localDeviceId = local.deviceId,
                cloudSyncEnabled = true,
            )
        }
        Result.success(maxEpoch)
    }

    suspend fun refreshRemoteDevices(): Result<List<PairedDeviceEntity>> = withContext(Dispatchers.IO) {
        val settings = settingsRepository.getSettings()
        if (settings.cloudflareWorkerUrl.isBlank() || settings.vaultId.isBlank()) {
            return@withContext Result.success(pairedDeviceDao.getAllOnce())
        }
        val local = getOrCreateLocalIdentity()
        val remoteDevices = client.listDevices(settings.cloudflareWorkerUrl, local, settings.vaultId)
            .getOrElse { return@withContext Result.failure(it) }
        val now = System.currentTimeMillis()
        val entities = remoteDevices.map { r ->
            val existing = pairedDeviceDao.getById(r.deviceId)
            PairedDeviceEntity(
                deviceId = r.deviceId,
                deviceName = r.deviceName,
                role = DeviceRole.entries.firstOrNull { it.name == r.role } ?: DeviceRole.MEMBER,
                status = DevicePairingStatus.entries.firstOrNull { it.name == r.status } ?: DevicePairingStatus.PENDING_KEY,
                ed25519PubB64 = r.ed25519PubB64,
                x25519PubB64 = r.x25519PubB64,
                keyVersion = r.keyVersion,
                confirmedEpoch = r.confirmedEpoch,
                sasCode = existing?.sasCode ?: "—",
                isLocalDevice = r.deviceId == local.deviceId,
                pairedAt = existing?.pairedAt ?: now,
                revokedAt = if (r.status == "REVOKED") (existing?.revokedAt ?: now) else null,
                updatedAt = now,
            )
        }
        entities.forEach { pairedDeviceDao.upsert(it) }
        Result.success(entities)
    }

    suspend fun revokeDeviceAndRotateEpoch(targetDeviceId: String): Result<Int> = withContext(Dispatchers.IO) {
        val settings = settingsRepository.getSettings()
        val workerUrl = settings.cloudflareWorkerUrl
        val vaultId = settings.vaultId
        val local = getOrCreateLocalIdentity()

        val newEpoch = client.revokeDevice(workerUrl, local, vaultId, targetDeviceId)
            .getOrElse { return@withContext Result.failure(it) }

        val newVaultKey = JarvisCrypto.randomBytes(32)
        secretStore.saveVaultKey(newEpoch, newVaultKey)
        client.ackEpochKey(workerUrl, local, vaultId, newEpoch)
            .getOrElse { return@withContext Result.failure(it) }

        val refreshedDevices = refreshRemoteDevices()
            .getOrElse { err ->
                return@withContext Result.failure(
                    IllegalStateException(
                        "Dispositivo '$targetDeviceId' revogado (nova época=$newEpoch), mas falhou ao obter pares ativos para distribuição de envelopes: ${err.message}",
                    ),
                )
            }
        val activePeers = refreshedDevices
            .filter { it.status == DevicePairingStatus.ACTIVE && it.deviceId != local.deviceId && it.deviceId != targetDeviceId }

        if (activePeers.isNotEmpty()) {
            val envelopes = activePeers.map { peer ->
                val (ephPubB64, cipher) = JarvisCrypto.wrapVaultKeyForRecipient(
                    vaultKey32 = newVaultKey,
                    vaultId = vaultId,
                    keyEpoch = newEpoch,
                    senderDeviceId = local.deviceId,
                    recipientDeviceId = peer.deviceId,
                    recipientX25519Pub32 = JarvisCrypto.decodeBase64(peer.x25519PubB64),
                )
                RemoteKeyEnvelopeDto(
                    envelopeId = UUID.randomUUID().toString(),
                    vaultId = vaultId,
                    keyEpoch = newEpoch,
                    senderDeviceId = local.deviceId,
                    recipientDeviceId = peer.deviceId,
                    ephemeralX25519PubB64 = ephPubB64,
                    nonceB64 = JarvisCrypto.encodeBase64(cipher.nonce24),
                    ciphertextB64 = JarvisCrypto.encodeBase64(cipher.ciphertextAndTag),
                )
            }
            client.postVaultEnvelopes(workerUrl, local, envelopes)
                .getOrElse { return@withContext Result.failure(it) }
        }

        auditLogger.recordOperation(
            toolName = "e2ee_revoke_and_rotate",
            riskLevel = "LEVEL_3_DESTRUCTIVE_OR_EXEC",
            decision = "ALLOWED_CONFIRMED",
            targetSummary = targetDeviceId,
            outcome = "REVOKED_ROTATED_TO_EPOCH_$newEpoch",
            verified = true,
            durationMs = 0L,
        )
        Result.success(newEpoch)
    }

    suspend fun syncNow(): Result<SyncRunSummary> = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val settings = settingsRepository.getSettings()
        if (!settings.cloudSyncEnabled || settings.cloudflareWorkerUrl.isBlank() || settings.vaultId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Sincronização em nuvem não configurada ou desativada."))
        }
        val local = getOrCreateLocalIdentity()
        val epoch = secretStore.getCurrentEpoch().coerceAtLeast(1)
        val vaultKey = secretStore.getVaultKey(epoch)
            ?: return@withContext Result.failure(IllegalStateException("Chave do cofre (época $epoch) indisponível localmente."))

        // 1. Prepara eventos UPSERT (apenas scope == SHARED) e DELETE (tombstones pendentes)
        val pendingMemories = memoryRepository.getPendingSharedOnce()
            .filter { it.scope == MemoryScope.SHARED }
        val pendingTombstones = memoryRepository.getPendingTombstonesOnce()

        val memoryByEventId = mutableMapOf<String, Long>()
        val tombstoneByEventId = mutableMapOf<String, String>()

        var nextSeq = syncEventDao.getMaxClientSeq()
        val now = System.currentTimeMillis()
        for (mem in pendingMemories) {
            nextSeq += 1
            val eventId = UUID.randomUUID().toString()
            val payloadObj = JSONObject().apply {
                put("schema", 1)
                put("globalId", mem.globalId)
                put("category", mem.category.name)
                put("title", mem.title)
                put("content", mem.content)
                put("scope", mem.scope.name)
                put("tags", mem.tags)
                put("importance", mem.importance)
                put("version", mem.version)
                put("deleted", false)
                put("updatedAt", mem.updatedAt)
                put("originDeviceId", local.deviceId)
            }
            val canonicalUtf8 = Rfc8785CanonicalJson.canonicalize(payloadObj).toByteArray(Charsets.UTF_8)
            val subkey = JarvisCrypto.deriveEventSubkey(vaultKey, settings.vaultId, epoch, eventId)
            val aad = JarvisCrypto.eventAad(settings.vaultId, epoch, eventId, mem.globalId, nextSeq, "UPSERT")
            val encrypted = JarvisCrypto.encryptXChaCha20Poly1305(subkey, canonicalUtf8, aad)
            val ctB64 = JarvisCrypto.encodeBase64(encrypted.ciphertextAndTag)
            val nonceB64 = JarvisCrypto.encodeBase64(encrypted.nonce24)
            val ctSha = JarvisCrypto.sha256Hex(encrypted.ciphertextAndTag)

            syncEventDao.upsert(
                SyncEventEntity(
                    eventId = eventId,
                    entityId = mem.globalId,
                    op = "UPSERT",
                    keyEpoch = epoch,
                    clientSeq = nextSeq,
                    serverSeq = null,
                    ciphertextB64 = ctB64,
                    nonceB64 = nonceB64,
                    ciphertextSha256 = ctSha,
                    status = SyncOutboxStatus.PENDING,
                    errorMessage = null,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            memoryByEventId[eventId] = mem.id
        }

        for (tomb in pendingTombstones) {
            nextSeq += 1
            val eventId = UUID.randomUUID().toString()
            val payloadObj = JSONObject().apply {
                put("schema", 1)
                put("globalId", tomb.globalId)
                put("version", tomb.memoryVersion)
                put("deleted", true)
                put("deletedAt", tomb.deletedAt)
                put("originDeviceId", local.deviceId)
            }
            val canonicalUtf8 = Rfc8785CanonicalJson.canonicalize(payloadObj).toByteArray(Charsets.UTF_8)
            val subkey = JarvisCrypto.deriveEventSubkey(vaultKey, settings.vaultId, epoch, eventId)
            val aad = JarvisCrypto.eventAad(settings.vaultId, epoch, eventId, tomb.globalId, nextSeq, "DELETE")
            val encrypted = JarvisCrypto.encryptXChaCha20Poly1305(subkey, canonicalUtf8, aad)
            val ctB64 = JarvisCrypto.encodeBase64(encrypted.ciphertextAndTag)
            val nonceB64 = JarvisCrypto.encodeBase64(encrypted.nonce24)
            val ctSha = JarvisCrypto.sha256Hex(encrypted.ciphertextAndTag)

            syncEventDao.upsert(
                SyncEventEntity(
                    eventId = eventId,
                    entityId = tomb.globalId,
                    op = "DELETE",
                    keyEpoch = epoch,
                    clientSeq = nextSeq,
                    serverSeq = null,
                    ciphertextB64 = ctB64,
                    nonceB64 = nonceB64,
                    ciphertextSha256 = ctSha,
                    status = SyncOutboxStatus.PENDING,
                    errorMessage = null,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            tombstoneByEventId[eventId] = tomb.globalId
        }

        val outbox = syncEventDao.getPendingOrFailed()
        var pushedCount = 0
        if (outbox.isNotEmpty()) {
            val dtoList = outbox.map { ev ->
                JSONObject().apply {
                    put("eventId", ev.eventId)
                    put("entityId", ev.entityId)
                    put("op", ev.op)
                    put("keyEpoch", ev.keyEpoch)
                    put("clientSeq", ev.clientSeq)
                    put("ciphertextB64", ev.ciphertextB64)
                    put("nonceB64", ev.nonceB64)
                    put("ciphertextSha256", ev.ciphertextSha256)
                }
            }
            val pushResp = client.pushEvents(settings.cloudflareWorkerUrl, local, settings.vaultId, dtoList)
            if (pushResp.isFailure) {
                val msg = pushResp.exceptionOrNull()?.message ?: "Falha no push."
                outbox.forEach {
                    syncEventDao.updateStatus(it.eventId, SyncOutboxStatus.FAILED, null, msg, System.currentTimeMillis())
                }
                return@withContext Result.failure(IllegalStateException(msg))
            }
            val acked = pushResp.getOrThrow().optJSONArray("accepted")
            val acceptedIds = mutableSetOf<String>()
            for (i in 0 until (acked?.length() ?: 0)) {
                val obj = acked?.optJSONObject(i) ?: continue
                val evId = obj.getString("eventId")
                val sSeq = obj.getLong("serverSeq")
                syncEventDao.updateStatus(evId, SyncOutboxStatus.PUSHED, sSeq, null, System.currentTimeMillis())
                acceptedIds.add(evId)
                pushedCount += 1
            }
            // Somente eventos confirmados como aceitos avançam para SYNCED; pendentes/rejeitados permanecem FAILED
            outbox.filter { it.eventId !in acceptedIds }.forEach { unaccepted ->
                syncEventDao.updateStatus(
                    unaccepted.eventId,
                    SyncOutboxStatus.FAILED,
                    null,
                    "Evento não confirmado na resposta do servidor.",
                    System.currentTimeMillis(),
                )
            }
            acceptedIds.forEach { evId ->
                memoryByEventId[evId]?.let { memId ->
                    memoryRepository.updateSyncState(memId, SyncState.SYNCED)
                }
                tombstoneByEventId[evId]?.let { tombGlobalId ->
                    memoryRepository.markTombstoneSynced(tombGlobalId)
                }
            }
        }

        // 2. Pull dos eventos remotos cifrados
        val afterSeq = syncEventDao.getMaxServerSeq()
        val pulled = client.pullEvents(settings.cloudflareWorkerUrl, local, settings.vaultId, afterSeq)
            .getOrElse { return@withContext Result.failure(it) }

        var appliedCount = 0
        for (remote in pulled) {
            val epochKey = secretStore.getVaultKey(remote.keyEpoch) ?: continue
            if (remote.originDeviceId == local.deviceId) {
                syncEventDao.upsert(
                    SyncEventEntity(
                        eventId = remote.eventId,
                        entityId = remote.entityId,
                        op = remote.op,
                        keyEpoch = remote.keyEpoch,
                        clientSeq = remote.clientSeq,
                        serverSeq = remote.serverSeq,
                        ciphertextB64 = remote.ciphertextB64,
                        nonceB64 = remote.nonceB64,
                        ciphertextSha256 = remote.ciphertextSha256,
                        status = SyncOutboxStatus.PUSHED,
                        errorMessage = null,
                        createdAt = remote.createdAt,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                continue
            }

            val subkey = JarvisCrypto.deriveEventSubkey(epochKey, settings.vaultId, remote.keyEpoch, remote.eventId)
            val aad = JarvisCrypto.eventAad(
                settings.vaultId,
                remote.keyEpoch,
                remote.eventId,
                remote.entityId,
                remote.clientSeq,
                remote.op,
            )
            val decryptedBytes = JarvisCrypto.decryptXChaCha20Poly1305(
                key32 = subkey,
                nonce24 = JarvisCrypto.decodeBase64(remote.nonceB64),
                ciphertextAndTag = JarvisCrypto.decodeBase64(remote.ciphertextB64),
                aad = aad,
            )
            val payload = JSONObject(String(decryptedBytes, Charsets.UTF_8))

            if (remote.op == "DELETE" || payload.optBoolean("deleted", false)) {
                memoryRepository.applyRemoteDelete(
                    globalId = payload.optString("globalId").ifBlank { remote.entityId },
                    remoteVersion = payload.optInt("version", 1),
                    originDeviceId = remote.originDeviceId,
                )
            } else {
                val cat = MemoryCategory.entries.firstOrNull { it.name == payload.optString("category") }
                    ?: MemoryCategory.KNOWLEDGE
                val scope = MemoryScope.entries.firstOrNull { it.name == payload.optString("scope") }
                    ?: MemoryScope.SHARED

                memoryRepository.upsertFromRemoteSync(
                    globalId = payload.getString("globalId"),
                    category = cat,
                    title = payload.getString("title"),
                    content = payload.getString("content"),
                    scope = scope,
                    tags = payload.optString("tags", ""),
                    importance = payload.optInt("importance", 3),
                    remoteVersion = payload.optInt("version", 1),
                    remoteUpdatedAt = payload.optLong("updatedAt", System.currentTimeMillis()),
                    originDeviceId = remote.originDeviceId,
                )
            }
            syncEventDao.upsert(
                SyncEventEntity(
                    eventId = remote.eventId,
                    entityId = remote.entityId,
                    op = remote.op,
                    keyEpoch = remote.keyEpoch,
                    clientSeq = remote.clientSeq,
                    serverSeq = remote.serverSeq,
                    ciphertextB64 = remote.ciphertextB64,
                    nonceB64 = remote.nonceB64,
                    ciphertextSha256 = remote.ciphertextSha256,
                    status = SyncOutboxStatus.PUSHED,
                    errorMessage = null,
                    createdAt = remote.createdAt,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            appliedCount += 1
        }

        lastSyncTimestamp = System.currentTimeMillis()
        val conflicts = memoryRepository.countConflicts()
        auditLogger.recordOperation(
            toolName = "e2ee_sync_now",
            riskLevel = "LEVEL_1_CONTROLLED_CREATE",
            decision = "ALLOWED",
            targetSummary = settings.vaultId,
            outcome = "PUSHED=$pushedCount PULLED=$appliedCount CONFLICTS=$conflicts",
            verified = true,
            durationMs = System.currentTimeMillis() - startMs,
        )
        Result.success(
            SyncRunSummary(
                pushedCount = pushedCount,
                pulledCount = appliedCount,
                conflictCount = conflicts,
                message = "Sincronização E2EE concluída: $pushedCount enviados, $appliedCount recebidos, $conflicts conflitos.",
            ),
        )
    }

    override suspend fun getSnapshot(): SyncSnapshot {
        val settings = settingsRepository.getSettings()
        val pending = memoryRepository.countPendingShared()
        val status = when {
            settings.cloudflareWorkerUrl.isBlank() || settings.vaultId.isBlank() ->
                CloudSyncStatus.LOCAL_ONLY_NOT_CONFIGURED
            !settings.cloudSyncEnabled ->
                CloudSyncStatus.DISABLED_BY_USER
            else ->
                CloudSyncStatus.READY_E2EE
        }
        val note = when (status) {
            CloudSyncStatus.LOCAL_ONLY_NOT_CONFIGURED ->
                "Configure a URL do Cloudflare Worker e pareie o cofre na tela Sincronização."
            CloudSyncStatus.DISABLED_BY_USER ->
                "Sincronização desativada nas configurações."
            CloudSyncStatus.READY_E2EE ->
                "Cofre ${settings.vaultId.take(8)}… pronto (época ${secretStore.getCurrentEpoch()})."
            CloudSyncStatus.OFFLINE -> "Sem conexão com o Worker."
        }
        return SyncSnapshot(
            status = status,
            pendingSharedCount = pending,
            lastSyncTimestamp = lastSyncTimestamp,
            note = note,
        )
    }
}
