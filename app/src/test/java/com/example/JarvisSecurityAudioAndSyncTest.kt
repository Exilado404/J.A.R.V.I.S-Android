package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.AgentProcessingState
import com.example.agent.AgentRuntime
import com.example.agent.ApprovalClaimOutcome
import com.example.agent.AuditLogger
import com.example.agent.ConversationManager
import com.example.agent.DiagnosticManager
import com.example.agent.MemoryManager
import com.example.agent.PermissionManager
import com.example.agent.PermissionRiskLevel
import com.example.agent.SubmitResult
import com.example.agent.TaskManager
import com.example.audio.PiperTtsManager
import com.example.audio.WhisperVoiceManager
import com.example.crypto.JarvisCrypto
import com.example.crypto.JarvisSecretStore
import com.example.crypto.MasterKeyCipher
import com.example.crypto.PairingQrPayload
import com.example.crypto.QrPairingCodec
import com.example.crypto.SecretStorageException
import com.example.crypto.SecretStorageHealth
import com.example.data.local.JarvisDatabase
import com.example.data.local.entity.ApprovalStatus
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.SafGrantEntity
import com.example.data.local.entity.SyncOutboxStatus
import com.example.data.local.entity.SyncState
import com.example.data.repository.ConversationRepository
import com.example.data.repository.DiagnosticRepository
import com.example.data.repository.MemoryRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TaskRepository
import com.example.files.DocumentIndexRepository
import com.example.files.SafDocumentItem
import com.example.files.SafFileManager
import com.example.files.SafGateway
import com.example.inference.EngineAvailability
import com.example.inference.EngineDiagnostics
import com.example.inference.EngineResourceCoordinator
import com.example.inference.EngineState
import com.example.inference.GenerationParameters
import com.example.inference.HardwareTelemetryCollector
import com.example.inference.InferenceBackendType
import com.example.inference.InferenceChunk
import com.example.inference.InferenceEngine
import com.example.inference.ModelConfig
import com.example.inference.PromptMessage
import com.example.search.InternetSearchManager
import com.example.search.SsrfBlockedException
import com.example.sync.CloudflareSyncClient
import com.example.sync.LocalOnlyMemorySyncPort
import com.example.sync.SyncEngine
import com.example.tools.ToolFactory
import com.example.tools.ToolRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JarvisSecurityAudioAndSyncTest {

    private lateinit var context: Context
    private lateinit var db: JarvisDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("jarvis_e2ee_keystore_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "audit").deleteRecursively()
        File(context.filesDir, "piper").deleteRecursively()
    }

    @Test
    fun `secret store fails closed on keystore unavailability and rejects silent identity replacement`() {
        val failingStore = JarvisSecretStore(context) {
            throw IllegalStateException("Keystore hardware indisponível")
        }
        val ex = assertThrows(SecretStorageException::class.java) {
            failingStore.getOrCreateLocalIdentity("Test")
        }
        assertEquals(SecretStorageHealth.KEYSTORE_UNAVAILABLE, ex.health)

        val aesCipher = testAesGcmCipher()
        val workingStore = JarvisSecretStore(context) { aesCipher }
        val id1 = workingStore.getOrCreateLocalIdentity("Infinix")
        val id2 = workingStore.getOrCreateLocalIdentity("Infinix")
        assertEquals(id1.deviceId, id2.deviceId)
        assertArrayEquals(id1.ed25519PublicKey32, id2.ed25519PublicKey32)

        // Simula troca/corrupção da chave mestra -> NÃO deve gerar nova identidade silenciosamente
        val wrongCipher = testAesGcmCipher()
        val corruptedStore = JarvisSecretStore(context) { wrongCipher }
        val corruptEx = assertThrows(SecretStorageException::class.java) {
            corruptedStore.getOrCreateLocalIdentity("Infinix")
        }
        assertEquals(SecretStorageHealth.IDENTITY_CORRUPTED_OR_KEY_INVALIDATED, corruptEx.health)
    }

    @Test
    fun `audit logger redacts sensitive keys and inline bearer or secret values`() = runBlocking {
        val logger = AuditLogger(context, db.operationLogDao())
        logger.recordOperation(
            toolName = "e2ee_sync_now",
            riskLevel = "LEVEL_1",
            decision = "ALLOWED",
            targetSummary = "Authorization: Bearer supersecrettoken12345",
            outcome = "token=my_secret_value_abc",
            verified = true,
            durationMs = 15L,
            details = mapOf(
                "adminToken" to "raw-secret-123",
                "ciphertext" to "encrypted-blob",
                "nested" to mapOf("privateKey" to "hexpriv"),
                "safeField" to "vault-ok",
            ),
        )
        val logged = logger.getRecentOperationsOnce(5).first()
        assertFalse(logged.targetSummary.contains("supersecrettoken12345"))
        assertFalse(logged.outcome.contains("my_secret_value_abc"))
        assertFalse(logged.detailsJson.contains("raw-secret-123"))
        assertFalse(logged.detailsJson.contains("hexpriv"))
        assertTrue(logged.detailsJson.contains("[REDIGIDO]"))
        assertTrue(logged.detailsJson.contains("vault-ok"))
    }

    @Test
    fun `permission manager enforces atomic single-use claim argsHash integrity and ttl expiration`() = runBlocking {
        val pm = PermissionManager(db.pendingApprovalDao()) { 1 }
        val req = pm.enqueueApproval(
            taskId = null,
            conversationId = "c1",
            toolName = "delete_file",
            riskLevel = PermissionRiskLevel.LEVEL_3_DESTRUCTIVE_OR_EXEC,
            argumentsJson = """{"b":2,"a":"ok"}""",
            summaryPtBr = "Excluir arquivo",
            ttlMs = 60_000L,
        )
        assertTrue(req.argsHash.isNotBlank())

        // Primeiro claim deve vencer; segundo claim concorrente falha
        val firstClaim = pm.claimApprovalForExecution(req.id)
        assertTrue(firstClaim is ApprovalClaimOutcome.Claimed)
        val secondClaim = pm.claimApprovalForExecution(req.id)
        assertTrue(secondClaim is ApprovalClaimOutcome.Rejected)

        // Adulteração de argumentos após enqueue deve falhar na verificação argsHash
        val req2 = pm.enqueueApproval(
            taskId = null,
            conversationId = "c1",
            toolName = "rename_file",
            riskLevel = PermissionRiskLevel.LEVEL_2_MODIFY,
            argumentsJson = """{"newName":"seguro.txt"}""",
            summaryPtBr = "Renomear",
            ttlMs = 60_000L,
        )
        db.pendingApprovalDao().upsert(req2.copy(argumentsJson = """{"newName":"malicioso.txt"}"""))
        val tamperedClaim = pm.claimApprovalForExecution(req2.id)
        assertTrue(tamperedClaim is ApprovalClaimOutcome.Rejected)
        assertEquals(ApprovalStatus.DENIED, db.pendingApprovalDao().getById(req2.id)?.status)

        // Solicitação expirada por TTL é marcada como EXPIRED e rejeitada
        val req3 = pm.enqueueApproval(
            taskId = null,
            conversationId = "c1",
            toolName = "delete_file",
            riskLevel = PermissionRiskLevel.LEVEL_3_DESTRUCTIVE_OR_EXEC,
            argumentsJson = """{"a":1}""",
            summaryPtBr = "Expirada",
            ttlMs = 1_000L,
        )
        db.pendingApprovalDao().upsert(req3.copy(expiresAt = System.currentTimeMillis() - 500L))
        val expiredClaim = pm.claimApprovalForExecution(req3.id)
        assertTrue(expiredClaim is ApprovalClaimOutcome.Rejected)
        assertEquals(ApprovalStatus.EXPIRED, db.pendingApprovalDao().getById(req3.id)?.status)
    }

    @Test
    fun `agent runtime retries malformed tool_call once and cancels waiting task when approval denied`() = runBlocking {
        val convRepo = ConversationRepository(db.conversationDao(), db.messageDao())
        val taskRepo = TaskRepository(db.taskDao())
        val memRepo = MemoryRepository(db.memoryDao(), db.memoryHistoryDao(), db.memoryConflictDao(), db.syncTombstoneDao(), db)
        val settingsRepo = SettingsRepository(db.appSettingsDao())
        val diagRepo = DiagnosticRepository(db.diagnosticLogDao())
        val auditLogger = AuditLogger(context, db.operationLogDao())
        val safMgr = SafFileManager(context, db.safGrantDao(), auditLogger)
        val convMgr = ConversationManager(convRepo)
        val taskMgr = TaskManager(taskRepo)
        val memMgr = MemoryManager(memRepo)
        val pm = PermissionManager(db.pendingApprovalDao()) { 0 }
        val engine = ScriptedAgentEngine()
        val registry = ToolRegistry(
            tools = ToolFactory(safMgr, InternetSearchManager(settingsRepo), memMgr, taskMgr).buildAllTools(),
            permissionManager = pm,
            auditLogger = auditLogger,
            settingsRepository = settingsRepo,
        )
        val diagMgr = DiagnosticManager(
            context, convRepo, taskRepo, memRepo, settingsRepo, diagRepo, engine, LocalOnlyMemorySyncPort { 0 }, auditLogger = auditLogger,
        )
        val runtime = AgentRuntime(convMgr, settingsRepo, engine, diagMgr, memMgr, taskMgr, registry, pm)

        // 1) Resposta inicial com <tool_call> inválido -> runtime reenvia feedback -> segunda resposta válida
        engine.responses.addAll(
            listOf(
                "<tool_call>{json invalido</tool_call>",
                "Recuperado após correção de formato.",
            ),
        )
        val conv = convMgr.createConversation("Teste Retry")
        val retryRes = runtime.submitUserMessage(conv.id, "Teste de formato")
        assertEquals(SubmitResult.ACCEPTED_COMPLETED, retryRes)
        assertEquals(2, engine.promptsSeen.size)
        assertTrue(engine.promptsSeen[1].last().content.contains("tool_parser"))

        // 2) Negar aprovação pendente deve encerrar execução pendente limpamente
        val memId = memMgr.createMemory(MemoryCategory.KNOWLEDGE, "Titulo", "Conteudo", MemoryScope.LOCAL_ONLY, "t")
        engine.responses.add(
            "<tool_call>{\"tool\":\"memory_update\",\"arguments\":{\"id\":$memId,\"title\":\"Novo\",\"content\":\"Alterado\"}}</tool_call>",
        )
        val waitRes = runtime.submitUserMessage(conv.id, "Altere a memória")
        assertEquals(SubmitResult.WAITING_APPROVAL, waitRes)
        val approvalId = (runtime.processingState.value as AgentProcessingState.WaitingApproval).approvalId
        val deniedOut = runtime.resolvePendingApproval(approvalId, approved = false)
        assertNotNull(deniedOut)
        assertFalse(deniedOut!!.success)
        assertEquals("Conteudo", memMgr.getById(memId)?.content)
    }

    @Test
    fun `internet search manager blocks private ipv4 ipv6 loopback and ssrf redirects`() = runBlocking {
        val settingsRepo = SettingsRepository(db.appSettingsDao())
        settingsRepo.updateSettings(allowInternetSearch = true)

        val fakeDns: (String) -> List<InetAddress> = { host ->
            when (host) {
                "metadata.localtest" -> listOf(InetAddress.getByAddress(host, byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())))
                "ipv6local.test" -> listOf(InetAddress.getByName("fc00::1"))
                "v4mapped.test" -> listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                else -> listOf(InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
            }
        }
        val redirectClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", "http://127.0.0.1/admin")
                .body("".toResponseBody(null))
                .build()
        }.build()

        val searchMgr = InternetSearchManager(settingsRepo, client = redirectClient, dnsResolver = fakeDns)

        assertThrows(SsrfBlockedException::class.java) {
            searchMgr.validatePublicHttpUrlAndResolve("http://127.0.0.1/secret".toHttpUrl())
        }
        assertThrows(SsrfBlockedException::class.java) {
            searchMgr.validatePublicHttpUrlAndResolve("http://10.0.0.5/internal".toHttpUrl())
        }
        assertThrows(SsrfBlockedException::class.java) {
            searchMgr.validatePublicHttpUrlAndResolve("https://metadata.localtest/latest".toHttpUrl())
        }
        assertThrows(SsrfBlockedException::class.java) {
            searchMgr.validatePublicHttpUrlAndResolve("https://ipv6local.test/".toHttpUrl())
        }
        assertTrue(InternetSearchManager.isPublicRoamableAddress(InetAddress.getByAddress("pub", byteArrayOf(8, 8, 8, 8))))
        assertFalse(InternetSearchManager.isPublicRoamableAddress(InetAddress.getByName("fe80::1")))

        // Redirect para 127.0.0.1 deve ser bloqueado pelo anti-SSRF
        val redirResult = searchMgr.openUrl("https://example.org/start")
        assertFalse(redirResult.success)
        assertTrue(redirResult.errorMessage.orEmpty().contains("bloqueado", ignoreCase = true))
    }

    @Test
    fun `piper tts parses voice config maps ptbr ipa phonemes and fails explicitly when voice is missing`() = runBlocking {
        val piper = PiperTtsManager(context)
        // Sem voz instalada: deve falhar explicitamente sem emitir áudio falso
        val noVoice = piper.speak("Olá J.A.R.V.I.S.")
        assertTrue(noVoice.isFailure)
        assertTrue(noVoice.exceptionOrNull()?.message.orEmpty().contains("Nenhuma voz Piper"))

        val sampleConfig = """
            {
              "audio": { "sample_rate": 22050 },
              "inference": { "noise_scale": 0.667, "length_scale": 1.0, "noise_w": 0.8 },
              "language": { "code": "pt_BR" },
              "phoneme_id_map": {
                "_": [0], "^": [1], "${'$'}": [2], " ": [3],
                "o": [4], "l": [5], "a": [6], "ʃ": [7], "ɐ": [8], "w": [9], "k": [10]
              }
            }
        """.trimIndent()
        val parsed = PiperTtsManager.parseVoiceConfig(sampleConfig)
        assertEquals(22050, parsed.sampleRate)
        assertEquals("pt_BR", parsed.languageCode)

        val ids = PiperTtsManager.textToPhonemeIds("Olá chão", parsed.phonemeIdMap)
        assertTrue(ids.isNotEmpty())
        assertEquals(1L, ids.first()) // BOS '^'
        assertEquals(2L, ids.last())  // EOS '$'

        val pcm = PiperTtsManager.floatsToPcm16Bytes(floatArrayOf(0f, 1.0f, -1.0f))
        assertEquals(6, pcm.size)
    }

    @Test
    fun `engine resource coordinator tracks low memory snapshot and prepares before primary llm load`() {
        val coordinator = EngineResourceCoordinator(
            telemetryCollector = HardwareTelemetryCollector(context),
            inferenceEngine = ScriptedAgentEngine(EngineState.NOT_LOADED),
            whisperVoiceManager = WhisperVoiceManager(context),
            piperTtsManager = PiperTtsManager(context),
        )
        val snap = coordinator.prepareForPrimaryLlmLoad(minRecommendedRamMb = Long.MAX_VALUE)
        assertFalse(snap.whisperLoaded)
        assertFalse(snap.piperLoaded)
    }

    @Test
    fun `qr pairing codec signs verifies and rejects expired or tampered payloads`() {
        val ed = JarvisCrypto.generateEd25519KeyPair()
        val x = JarvisCrypto.generateX25519KeyPair()
        val now = 1_765_400_000_000L
        val payload = PairingQrPayload(
            deviceId = "dev-1",
            deviceName = "Infinix HOT 50",
            ed25519PubB64 = ed.publicKeyB64,
            x25519PubB64 = x.publicKeyB64,
            workerUrl = "https://jarvis.workers.dev",
            vaultId = "vault-1",
        )
        val signedJson = QrPairingCodec.encodeSignedPayload(payload, ed.privateKeyBytes, nowMs = now, ttlMs = 60_000L)
        val decoded = QrPairingCodec.decodePayload(signedJson, nowMs = now + 10_000L, requireSignature = true).getOrThrow()
        assertEquals("dev-1", decoded.deviceId)
        assertTrue(decoded.challengeId.isNotBlank())

        // Expirado deve falhar
        val expired = QrPairingCodec.decodePayload(signedJson, nowMs = now + 120_000L, requireSignature = true)
        assertTrue(expired.isFailure)

        // Adulterado deve falhar assinatura Ed25519
        val tampered = signedJson.replace("Infinix HOT 50", "Device Adulterado")
        val badSig = QrPairingCodec.decodePayload(tampered, nowMs = now + 10_000L, requireSignature = true)
        assertTrue(badSig.isFailure)
    }

    @Test
    fun `sync engine records delete tombstones and only marks accepted events as synced`() = runBlocking {
        val cipher = testAesGcmCipher()
        val secretStore = JarvisSecretStore(context) { cipher }
        val id = secretStore.getOrCreateLocalIdentity("Infinix")
        val vaultKey = JarvisCrypto.randomBytes(32)
        secretStore.saveVaultKey(1, vaultKey)

        val settingsRepo = SettingsRepository(db.appSettingsDao())
        settingsRepo.updateSettings(
            cloudflareWorkerUrl = "https://jarvis-sync.example.workers.dev",
            vaultId = "vault-test",
            localDeviceId = id.deviceId,
            cloudSyncEnabled = true,
        )
        val memRepo = MemoryRepository(db.memoryDao(), db.memoryHistoryDao(), db.memoryConflictDao(), db.syncTombstoneDao(), db)
        val m1 = memRepo.createMemory(MemoryCategory.PROJECTS, "Mem 1", "Conteudo 1", MemoryScope.SHARED, "t1")
        val m2 = memRepo.createMemory(MemoryCategory.PROJECTS, "Mem 2", "Conteudo 2", MemoryScope.SHARED, "t2")
        val m3 = memRepo.createMemory(MemoryCategory.PROJECTS, "Mem 3", "Para deletar", MemoryScope.SHARED, "t3")
        memRepo.deleteMemory(m3)
        assertEquals(1, memRepo.getPendingTombstonesOnce().size)

        // Interceptor simula servidor que aceita apenas o primeiro evento UPSERT e omite os demais, e retorna pull vazio
        val mockHttp = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            val bodyStr = if (url.endsWith("/v1/sync/push")) {
                val buf = okio.Buffer()
                chain.request().body!!.writeTo(buf)
                val reqJson = org.json.JSONObject(buf.readUtf8())
                val firstEv = reqJson.getJSONArray("events").getJSONObject(0).getString("eventId")
                """{"ok":true,"accepted":[{"eventId":"$firstEv","serverSeq":1,"duplicate":false}]}"""
            } else {
                """{"ok":true,"events":[]}"""
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(bodyStr.toResponseBody(null))
                .build()
        }.build()

        val syncEngine = SyncEngine(
            secretStore = secretStore,
            settingsRepository = settingsRepo,
            memoryRepository = memRepo,
            pairedDeviceDao = db.pairedDeviceDao(),
            syncEventDao = db.syncEventDao(),
            client = CloudflareSyncClient(mockHttp, allowDebugLocalhost = true),
            auditLogger = AuditLogger(context, db.operationLogDao()),
        )

        val summary = syncEngine.syncNow().getOrThrow()
        assertEquals(1, summary.pushedCount)
        assertEquals(SyncState.SYNCED, memRepo.getById(m1)?.syncState)
        assertEquals(SyncState.PENDING_SYNC, memRepo.getById(m2)?.syncState)
        val outboxStatuses = db.syncEventDao().observeRecent(10).first().associate { it.entityId to it.status }
        assertEquals(SyncOutboxStatus.PUSHED, outboxStatuses[memRepo.getById(m1)!!.globalId])
        assertEquals(SyncOutboxStatus.FAILED, outboxStatuses[memRepo.getById(m2)!!.globalId])

        // Remoção remota via tombstone apaga memória local e grava tombstone SYNCED
        memRepo.applyRemoteDelete(memRepo.getById(m2)!!.globalId, remoteVersion = 5, originDeviceId = "peer-2")
        assertEquals(null, memRepo.getById(m2))
    }

    private fun testAesGcmCipher(): MasterKeyCipher {
        val gen = KeyGenerator.getInstance("AES").apply { init(256) }
        val key = gen.generateKey()
        return object : MasterKeyCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.ENCRYPT_MODE, key)
                val iv = c.iv
                val ct = c.doFinal(plaintext)
                return byteArrayOf(iv.size.toByte()) + iv + ct
            }

            override fun decrypt(blob: ByteArray): ByteArray {
                val ivLen = blob[0].toInt() and 0xFF
                val iv = blob.copyOfRange(1, 1 + ivLen)
                val ct = blob.copyOfRange(1 + ivLen, blob.size)
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                return c.doFinal(ct)
            }
        }
    }

    private class ScriptedAgentEngine(
        initialState: EngineState = EngineState.READY,
    ) : InferenceEngine {
        override val backendType = InferenceBackendType.LLAMA_CPP_NATIVE
        private val _state = MutableStateFlow(initialState)
        override val state: StateFlow<EngineState> = _state.asStateFlow()
        override val diagnostics: StateFlow<EngineDiagnostics> = MutableStateFlow(
            EngineDiagnostics("scripted", "Scripted", InferenceBackendType.LLAMA_CPP_NATIVE, initialState, initialState == EngineState.READY, "/m.gguf", true, null, "OK"),
        ).asStateFlow()
        val responses = ArrayDeque<String>()
        val promptsSeen = mutableListOf<List<PromptMessage>>()

        override suspend fun checkAvailability() = EngineAvailability(true, "OK")
        override suspend fun load(model: ModelConfig) = Result.success(Unit)
        override fun generate(messages: List<PromptMessage>, parameters: GenerationParameters): Flow<InferenceChunk> = flow {
            promptsSeen.add(messages)
            val txt = if (responses.isEmpty()) "OK" else responses.removeFirst()
            emit(InferenceChunk.Token(txt))
            emit(InferenceChunk.Completed("stop"))
        }
        override suspend fun cancelGeneration() = Unit
        override suspend fun unload() = Result.success(Unit)
        override fun getDiagnostics() = diagnostics.value
    }
}
