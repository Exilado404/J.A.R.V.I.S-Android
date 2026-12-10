package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.AgentProcessingState
import com.example.agent.AgentRuntime
import com.example.agent.ConversationManager
import com.example.agent.DiagnosticManager
import com.example.agent.MemoryManager
import com.example.agent.SubmitResult
import com.example.data.local.JarvisDatabase
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.MessageStatus
import com.example.data.local.entity.SyncState
import com.example.data.repository.ConversationRepository
import com.example.data.repository.DiagnosticRepository
import com.example.data.repository.MemoryRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TaskRepository
import com.example.inference.DefaultInferenceEngineFactory
import com.example.inference.EngineAvailability
import com.example.inference.EngineDiagnostics
import com.example.inference.EngineState
import com.example.inference.GenerationParameters
import com.example.inference.InferenceBackendType
import com.example.inference.InferenceChunk
import com.example.inference.InferenceEngine
import com.example.inference.InferenceError
import com.example.inference.InferenceErrorCode
import com.example.inference.ModelConfig
import com.example.inference.NativeRuntimeProbe
import com.example.inference.PromptMessage
import com.example.sync.LocalOnlyMemorySyncPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentRuntimeConcurrencyTest {

    private lateinit var context: Context
    private lateinit var db: JarvisDatabase
    private lateinit var conversationManager: ConversationManager
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var memoryManager: MemoryManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val convRepo = ConversationRepository(db.conversationDao(), db.messageDao())
        conversationManager = ConversationManager(convRepo)
        settingsRepository = SettingsRepository(db.appSettingsDao())
        memoryManager = MemoryManager(MemoryRepository(db.memoryDao()))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `factory returns unavailable engine with NATIVE_RUNTIME_NOT_AVAILABLE when native lib missing`() = runBlocking {
        val factory = DefaultInferenceEngineFactory(
            nativeRuntimeProbe = object : NativeRuntimeProbe {
                override fun isNativeRuntimeAvailable(): Boolean = false
                override fun unavailabilityReason(): String = "libjarvis_llama.so ausente no teste"
            },
            nativeEngineProvider = { FakeControllableEngine() },
        )

        val engine = factory.create(InferenceBackendType.AUTO)
        assertEquals(EngineState.UNAVAILABLE, engine.state.value)
        val availability = engine.checkAvailability()
        assertFalse(availability.isAvailable)
        assertEquals(InferenceErrorCode.NATIVE_RUNTIME_NOT_AVAILABLE, availability.error?.code)
        assertEquals("libjarvis_llama.so ausente no teste", availability.reason)
    }

    @Test
    fun `factory selects native engine when runtime probe and provider are available`() = runBlocking {
        val fakeEngine = FakeControllableEngine()
        val factory = DefaultInferenceEngineFactory(
            nativeRuntimeProbe = object : NativeRuntimeProbe {
                override fun isNativeRuntimeAvailable(): Boolean = true
                override fun unavailabilityReason(): String = ""
            },
            nativeEngineProvider = { fakeEngine },
        )

        val selected = factory.create(InferenceBackendType.AUTO)
        assertTrue(selected === fakeEngine)
        assertEquals(EngineState.NOT_LOADED, selected.state.value)

        selected.load(ModelConfig("/sdcard/Models/qwen3.5.gguf"))
        assertEquals(EngineState.READY, selected.state.value)

        selected.unload()
        assertEquals(EngineState.NOT_LOADED, selected.state.value)
    }

    @Test
    fun `concurrent submitUserMessage receives BUSY while generation is active and recovers after completion`() = runBlocking {
        val engine = FakeControllableEngine().apply {
            load(ModelConfig("/sdcard/Models/qwen3.5.gguf"))
        }
        val runtime = createRuntime(engine)
        val conv = conversationManager.createConversation("Teste Concorrência")

        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        engine.onGenerateStarted = firstStarted
        engine.holdBeforeComplete = releaseFirst

        val firstDeferred = async {
            runtime.submitUserMessage(conv.id, "Primeira pergunta")
        }

        // Garante que a primeira geração realmente entrou em andamento e travou o Mutex
        firstStarted.await()
        assertTrue(runtime.isBusy())

        // Segunda chamada concorrente deve retornar BUSY sem iniciar segunda inferência
        val secondResult = runtime.submitUserMessage(conv.id, "Segunda pergunta concorrente")
        assertEquals(SubmitResult.BUSY, secondResult)
        assertEquals(1, engine.generateCallCount.get())

        // Libera a primeira geração
        releaseFirst.complete(Unit)
        assertEquals(SubmitResult.ACCEPTED_COMPLETED, firstDeferred.await())
        assertFalse(runtime.isBusy())

        // Terceira chamada após conclusão deve funcionar normalmente
        engine.onGenerateStarted = null
        engine.holdBeforeComplete = null
        val thirdResult = runtime.submitUserMessage(conv.id, "Terceira pergunta")
        assertEquals(SubmitResult.ACCEPTED_COMPLETED, thirdResult)
        assertEquals(2, engine.generateCallCount.get())
    }

    @Test
    fun `cancelling active generation rethrows CancellationException cleans locks and allows subsequent runs`() = runBlocking {
        val engine = FakeControllableEngine().apply {
            load(ModelConfig("/sdcard/Models/qwen3.5.gguf"))
        }
        val runtime = createRuntime(engine)
        val conv = conversationManager.createConversation("Teste Cancelamento")

        val started = CompletableDeferred<Unit>()
        val neverComplete = CompletableDeferred<Unit>()
        engine.onGenerateStarted = started
        engine.holdBeforeComplete = neverComplete

        var caughtCancellation = false
        val job = launch {
            try {
                runtime.submitUserMessage(conv.id, "Pergunta cancelada")
            } catch (ce: CancellationException) {
                caughtCancellation = true
                throw ce
            }
        }

        started.await()
        assertTrue(runtime.isBusy())

        job.cancel()
        job.join()

        assertTrue("CancellationException deve ser relançada e não engolida", caughtCancellation)
        assertTrue(engine.cancelCalled)
        assertFalse("Mutex deve ser liberado no finally após cancelamento", runtime.isBusy())
        assertEquals(AgentProcessingState.Idle, runtime.processingState.value)

        val messages = conversationManager.getMessagesOnce(conv.id)
        val assistantMsg = messages.first { it.role == MessageRole.ASSISTANT }
        assertEquals(MessageStatus.CANCELLED, assistantMsg.status)
        assertEquals(InferenceErrorCode.GENERATION_CANCELLED.name, assistantMsg.errorCode)

        // Verifica que o agente não ficou travado e aceita nova solicitação
        engine.onGenerateStarted = null
        engine.holdBeforeComplete = null
        val nextResult = runtime.submitUserMessage(conv.id, "Nova pergunta após cancelamento")
        assertEquals(SubmitResult.ACCEPTED_COMPLETED, nextResult)
    }

    @Test
    fun `memory sync state transitions respect scope policies`() = runBlocking {
        val sharedId = memoryManager.createMemory(
            category = MemoryCategory.KNOWLEDGE,
            title = "Memória compartilhável",
            content = "Dado para sincronização futura",
            scope = MemoryScope.SHARED,
            tags = "sync",
        )
        val privateId = memoryManager.createMemory(
            category = MemoryCategory.DECISIONS,
            title = "Memória privada",
            content = "Nunca sincronizar",
            scope = MemoryScope.PRIVATE,
            tags = "privado",
        )

        val allTransitions = listOf(
            SyncState.PENDING_SYNC,
            SyncState.SYNCING,
            SyncState.SYNCED,
            SyncState.SYNC_ERROR,
            SyncState.CONFLICT,
        )
        for (state in allTransitions) {
            memoryManager.updateSyncState(sharedId, state)
            val current = memoryManager.observeMemories("").first().first { it.id == sharedId }
            assertEquals(state, current.syncState)
        }

        // Tentar marcar memória PRIVATE como SYNCED deve manter LOCAL_ONLY
        memoryManager.updateSyncState(privateId, SyncState.SYNCED)
        val privateMem = memoryManager.observeMemories("").first().first { it.id == privateId }
        assertEquals(SyncState.LOCAL_ONLY, privateMem.syncState)
    }

    private fun createRuntime(engine: InferenceEngine): AgentRuntime {
        val convRepo = ConversationRepository(db.conversationDao(), db.messageDao())
        val taskRepo = TaskRepository(db.taskDao())
        val memRepo = MemoryRepository(db.memoryDao())
        val diagRepo = DiagnosticRepository(db.diagnosticLogDao())
        val diagManager = DiagnosticManager(
            context = context,
            conversationRepository = convRepo,
            taskRepository = taskRepo,
            memoryRepository = memRepo,
            settingsRepository = settingsRepository,
            diagnosticRepository = diagRepo,
            inferenceEngine = engine,
            memorySyncPort = LocalOnlyMemorySyncPort { memRepo.countPendingShared() },
        )
        return AgentRuntime(
            conversationManager = ConversationManager(convRepo),
            settingsRepository = settingsRepository,
            inferenceEngine = engine,
            diagnosticManager = diagManager,
        )
    }

    private class FakeControllableEngine : InferenceEngine {
        override val backendType: InferenceBackendType = InferenceBackendType.LLAMA_CPP_NATIVE

        private val _state = MutableStateFlow(EngineState.NOT_LOADED)
        override val state: StateFlow<EngineState> = _state.asStateFlow()

        private val _diagnostics = MutableStateFlow(
            EngineDiagnostics(
                engineId = "fake_test_native",
                engineName = "Teste Nativo Controlável",
                backendType = InferenceBackendType.LLAMA_CPP_NATIVE,
                state = EngineState.NOT_LOADED,
                isNativeLibraryLoaded = true,
                activeModelPath = null,
                isModelLoaded = false,
                lastError = null,
                hardwareTelemetryNote = "Não medido",
            ),
        )
        override val diagnostics: StateFlow<EngineDiagnostics> = _diagnostics.asStateFlow()

        val generateCallCount = AtomicInteger(0)
        @Volatile var cancelCalled = false
        var onGenerateStarted: CompletableDeferred<Unit>? = null
        var holdBeforeComplete: CompletableDeferred<Unit>? = null

        override suspend fun checkAvailability(): EngineAvailability {
            return if (_state.value == EngineState.READY || _state.value == EngineState.GENERATING) {
                EngineAvailability(isAvailable = true, reason = "Pronto")
            } else {
                EngineAvailability(
                    isAvailable = false,
                    reason = "Modelo não carregado",
                    error = InferenceError(InferenceErrorCode.MODEL_NOT_LOADED, "Modelo não carregado"),
                )
            }
        }

        override suspend fun load(model: ModelConfig): Result<Unit> {
            _state.value = EngineState.LOADING
            _state.value = EngineState.READY
            _diagnostics.value = _diagnostics.value.copy(
                state = EngineState.READY,
                activeModelPath = model.modelPath,
                isModelLoaded = true,
            )
            return Result.success(Unit)
        }

        override fun generate(
            messages: List<PromptMessage>,
            parameters: GenerationParameters,
        ): Flow<InferenceChunk> = flow {
            generateCallCount.incrementAndGet()
            _state.value = EngineState.GENERATING
            emit(InferenceChunk.Token("Resposta parcial "))
            onGenerateStarted?.complete(Unit)
            val gate = holdBeforeComplete
            if (gate != null) {
                if (gate === NEVER_COMPLETE_SENTINEL) {
                    awaitCancellation()
                } else {
                    gate.await()
                }
            }
            emit(InferenceChunk.Token("concluída."))
            emit(InferenceChunk.Completed("stop"))
            _state.value = EngineState.READY
        }

        override suspend fun cancelGeneration() {
            cancelCalled = true
            _state.value = EngineState.READY
        }

        override suspend fun unload(): Result<Unit> {
            _state.value = EngineState.NOT_LOADED
            _diagnostics.value = _diagnostics.value.copy(
                state = EngineState.NOT_LOADED,
                activeModelPath = null,
                isModelLoaded = false,
            )
            return Result.success(Unit)
        }

        override fun getDiagnostics(): EngineDiagnostics = _diagnostics.value

        companion object {
            val NEVER_COMPLETE_SENTINEL = CompletableDeferred<Unit>()
        }
    }
}
