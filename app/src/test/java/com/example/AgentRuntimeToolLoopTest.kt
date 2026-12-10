package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.AgentProcessingState
import com.example.agent.AgentRuntime
import com.example.agent.AuditLogger
import com.example.agent.ConversationManager
import com.example.agent.DiagnosticManager
import com.example.agent.MemoryManager
import com.example.agent.PermissionManager
import com.example.agent.SubmitResult
import com.example.agent.TaskManager
import com.example.data.local.JarvisDatabase
import com.example.data.local.entity.TaskStatus
import com.example.data.repository.ConversationRepository
import com.example.data.repository.DiagnosticRepository
import com.example.data.repository.MemoryRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TaskRepository
import com.example.files.SafFileManager
import com.example.inference.EngineAvailability
import com.example.inference.EngineDiagnostics
import com.example.inference.EngineState
import com.example.inference.GenerationParameters
import com.example.inference.InferenceBackendType
import com.example.inference.InferenceChunk
import com.example.inference.InferenceEngine
import com.example.inference.ModelConfig
import com.example.inference.PromptMessage
import com.example.search.InternetSearchManager
import com.example.sync.LocalOnlyMemorySyncPort
import com.example.tools.ToolFactory
import com.example.tools.ToolRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentRuntimeToolLoopTest {

    private lateinit var context: Context
    private lateinit var db: JarvisDatabase
    private lateinit var containerRuntime: AgentRuntime
    private lateinit var convManager: ConversationManager
    private lateinit var taskManager: TaskManager
    private lateinit var memoryManager: MemoryManager
    private lateinit var permissionManager: PermissionManager
    private lateinit var fakeEngine: ScriptedToolEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val convRepo = ConversationRepository(db.conversationDao(), db.messageDao())
        val taskRepo = TaskRepository(db.taskDao())
        val memRepo = MemoryRepository(db.memoryDao(), db.memoryHistoryDao(), db.memoryConflictDao())
        val settingsRepo = SettingsRepository(db.appSettingsDao())
        val diagRepo = DiagnosticRepository(db.diagnosticLogDao())
        val auditLogger = AuditLogger(context, db.operationLogDao())
        val safMgr = SafFileManager(context, db.safGrantDao(), auditLogger)

        convManager = ConversationManager(convRepo)
        taskManager = TaskManager(taskRepo)
        memoryManager = MemoryManager(memRepo)
        permissionManager = PermissionManager(db.pendingApprovalDao()) { 0 }
        fakeEngine = ScriptedToolEngine()
        val toolRegistry = ToolRegistry(
            tools = ToolFactory(safMgr, InternetSearchManager(settingsRepo), memoryManager, taskManager).buildAllTools(),
            permissionManager = permissionManager,
            auditLogger = auditLogger,
            settingsRepository = settingsRepo,
        )
        val diagManager = DiagnosticManager(
            context, convRepo, taskRepo, memRepo, settingsRepo, diagRepo, fakeEngine, LocalOnlyMemorySyncPort { 0 }, auditLogger = auditLogger,
        )
        containerRuntime = AgentRuntime(
            conversationManager = convManager,
            settingsRepository = settingsRepo,
            inferenceEngine = fakeEngine,
            diagnosticManager = diagManager,
            memoryManager = memoryManager,
            taskManager = taskManager,
            toolRegistry = toolRegistry,
            permissionManager = permissionManager,
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `agent executes multi turn tool call creates memory isolates external data and completes verified task`() = runBlocking {
        fakeEngine.scriptedResponses.addAll(
            listOf(
                "<tool_call>{\"tool\":\"memory_create\",\"arguments\":{\"category\":\"PROJECTS\",\"title\":\"Projeto Jarvis\",\"content\":\"Build 2026\",\"scope\":\"LOCAL_ONLY\",\"tags\":\"android\"}}</tool_call>",
                "Memória criada e verificada com sucesso.",
            ),
        )
        val conv = convManager.createConversation("Teste Loop")
        val result = containerRuntime.submitUserMessage(conv.id, "Salve o projeto Jarvis na memória.")
        assertEquals(SubmitResult.ACCEPTED_COMPLETED, result)

        val mems = memoryManager.observeMemories("Jarvis").first()
        assertEquals(1, mems.size)

        val tasks = taskManager.observeTasks().first()
        assertEquals(1, tasks.size)
        assertEquals(TaskStatus.COMPLETED, tasks.first().task.status)

        // Confirma que a observação retornada ao LLM envolveu os dados em <external_data>
        val secondPromptUser = fakeEngine.capturedPrompts[1].last().content
        assertTrue(secondPromptUser.contains("<external_data"))
    }

    @Test
    fun `level 2 or 3 tool pauses execution until user approves or denies pending request`() = runBlocking {
        val memId = memoryManager.createMemory(
            com.example.data.local.entity.MemoryCategory.KNOWLEDGE,
            "Nota original",
            "Conteudo antigo",
            com.example.data.local.entity.MemoryScope.LOCAL_ONLY,
            "tag",
        )
        fakeEngine.scriptedResponses.add(
            "<tool_call>{\"tool\":\"memory_update\",\"arguments\":{\"id\":$memId,\"title\":\"Nota atualizada\",\"content\":\"Conteudo aprovado\"}}</tool_call>",
        )
        val conv = convManager.createConversation("Teste Aprovação")
        val result = containerRuntime.submitUserMessage(conv.id, "Atualize a nota original.")
        assertEquals(SubmitResult.WAITING_APPROVAL, result)

        val state = containerRuntime.processingState.value
        assertTrue(state is AgentProcessingState.WaitingApproval)
        val approvalId = (state as AgentProcessingState.WaitingApproval).approvalId

        val execRes = containerRuntime.resolvePendingApproval(approvalId, approved = true)
        assertNotNull(execRes)
        assertTrue(execRes!!.success)
        assertTrue(execRes.verified)

        val updated = memoryManager.getById(memId)!!
        assertEquals("Conteudo aprovado", updated.content)
        val tasks = taskManager.observeTasks().first()
        assertEquals(TaskStatus.COMPLETED, tasks.first().task.status)
    }

    private class ScriptedToolEngine : InferenceEngine {
        override val backendType = InferenceBackendType.LLAMA_CPP_NATIVE
        private val _state = MutableStateFlow(EngineState.READY)
        override val state: StateFlow<EngineState> = _state.asStateFlow()
        override val diagnostics: StateFlow<EngineDiagnostics> = MutableStateFlow(
            EngineDiagnostics("scripted", "Scripted", InferenceBackendType.LLAMA_CPP_NATIVE, EngineState.READY, true, "/models/test.gguf", true, null, "OK"),
        ).asStateFlow()

        val scriptedResponses = ArrayDeque<String>()
        val capturedPrompts = mutableListOf<List<PromptMessage>>()

        override suspend fun checkAvailability() = EngineAvailability(true, "Pronto")
        override suspend fun load(model: ModelConfig) = Result.success(Unit)
        override fun generate(messages: List<PromptMessage>, parameters: GenerationParameters): Flow<InferenceChunk> = flow {
            capturedPrompts.add(messages)
            val text = if (scriptedResponses.isEmpty()) "Concluído." else scriptedResponses.removeFirst()
            emit(InferenceChunk.Token(text))
            emit(InferenceChunk.Completed("stop"))
        }
        override suspend fun cancelGeneration() = Unit
        override suspend fun unload() = Result.success(Unit)
        override fun getDiagnostics() = diagnostics.value
    }
}
