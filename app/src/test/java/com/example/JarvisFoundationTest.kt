package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.AgentProcessingState
import com.example.data.local.JarvisDatabase
import com.example.data.local.JarvisMigrations
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.SyncState
import com.example.data.local.entity.TaskStatus
import com.example.data.local.entity.TaskStepStatus
import com.example.data.local.entity.ThemePreference
import com.example.inference.EngineState
import com.example.inference.InferenceErrorCode
import com.example.presentation.JarvisApp
import com.example.ui.theme.JarvisTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JarvisFoundationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var inMemoryDb: JarvisDatabase
    private lateinit var container: JarvisContainer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        inMemoryDb = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        container = JarvisContainer(context = context, database = inMemoryDb)
    }

    @After
    fun tearDown() {
        inMemoryDb.close()
        context.deleteDatabase("jarvis_restart_verify.db")
    }

    private fun navigateTo(navTag: String) {
        if (composeTestRule.onAllNodesWithTag("open_nav_drawer").fetchSemanticsNodes().isNotEmpty()) {
            composeTestRule.onNodeWithTag("open_nav_drawer").performClick()
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNodeWithTag(navTag).performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `navigation across all eight areas works cleanly`() {
        composeTestRule.setContent {
            JarvisTheme {
                JarvisApp(container = container)
            }
        }
        composeTestRule.waitForIdle()

        // 1. Conversa
        composeTestRule.onNodeWithTag("chat_message_input").assertIsDisplayed()

        // 2. Arquivos
        navigateTo("nav_files")
        composeTestRule.onNodeWithText("Arquivos (SAF)").assertIsDisplayed()

        // 3. Tarefas
        navigateTo("nav_tasks")
        composeTestRule.onNodeWithText("Tarefas Locais").assertIsDisplayed()

        // 4. Memória
        navigateTo("nav_memory")
        composeTestRule.onNodeWithText("Memória Persistente").assertIsDisplayed()

        // 5. Modelos
        navigateTo("nav_models")
        composeTestRule.onNodeWithText("Modelos Locais (GGUF)").assertIsDisplayed()

        // 6. Sincronização E2EE
        navigateTo("nav_sync")
        composeTestRule.onNodeWithText("Sincronização E2EE").assertIsDisplayed()

        // 7. Diagnóstico
        navigateTo("nav_diagnostics")
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Aplicação e Persistência Local")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Aplicação e Persistência Local").assertIsDisplayed()

        // 8. Configurações
        navigateTo("nav_settings")
        composeTestRule.onNodeWithText("Modelo Local (GGUF)").assertIsDisplayed()

        // Retorno à Conversa
        navigateTo("nav_chat")
        composeTestRule.onNodeWithTag("chat_message_input").assertIsDisplayed()
    }

    @Test
    fun `sending chat message saves user message without simulating assistant reply`() = runBlocking {
        composeTestRule.setContent {
            JarvisTheme {
                JarvisApp(container = container)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("chat_message_input").performTextInput("Qual o estado do sistema?")
        composeTestRule.onNodeWithTag("send_message_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Motor local indisponível")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("engine_unavailable_banner").assertIsDisplayed()
        assertEquals(
            2,
            composeTestRule.onAllNodesWithText("Qual o estado do sistema?").fetchSemanticsNodes().size,
        )

        val conversations = container.conversationRepository.observeConversations().first()
        assertEquals(1, conversations.size)

        val messages = container.conversationRepository.observeMessages(conversations.first().id).first()
        assertEquals(1, messages.size)
        assertEquals(MessageRole.USER, messages.first().role)
        assertFalse(messages.any { it.role == MessageRole.ASSISTANT })

        val state = container.agentRuntime.processingState.value
        assertTrue(state is AgentProcessingState.EngineUnavailable)
        assertEquals(
            InferenceErrorCode.NATIVE_RUNTIME_NOT_AVAILABLE,
            (state as AgentProcessingState.EngineUnavailable).error?.code,
        )
    }

    @Test
    fun `tasks support all eight states steps creation and persistence`() = runBlocking {
        val created = container.taskManager.createTask(
            title = "Validar arquitetura offline",
            objective = "Garantir persistência de etapas e transições de estado",
            initialSteps = listOf("Criar tabelas Room", "Validar FTS4"),
        )
        assertEquals(TaskStatus.PENDING, created.status)

        for (status in TaskStatus.entries) {
            container.taskManager.updateTaskStatus(created.id, status, "Estado atualizado para ${status.name}")
            val loaded = container.taskRepository.observeTask(created.id).first()!!
            assertEquals(status, loaded.task.status)
        }

        val addedStep = container.taskRepository.addStep(created.id, 3, "Verificar reinicialização")
        container.taskManager.updateStepStatus(addedStep.id, TaskStepStatus.COMPLETED, "OK")

        val finalTask = container.taskRepository.observeTask(created.id).first()!!
        assertEquals(3, finalTask.steps.size)
        assertEquals(TaskStepStatus.COMPLETED, finalTask.steps.last().status)
    }

    @Test
    fun `memory supports creation editing FTS4 search scope privacy and deletion`() = runBlocking {
        val localId = container.memoryManager.createMemory(
            category = MemoryCategory.PREFERENCES,
            title = "Idioma do J.A.R.V.I.S.",
            content = "Responder sempre em português brasileiro técnico.",
            scope = MemoryScope.LOCAL_ONLY,
            tags = "idioma,ptbr",
            importance = 5,
        )
        val sharedId = container.memoryManager.createMemory(
            category = MemoryCategory.PROJECTS,
            title = "Motor Qwen3.5 JNI",
            content = "Integrar llama.cpp no Android Studio para Infinix HOT 50.",
            scope = MemoryScope.SHARED,
            tags = "qwen,llama",
            importance = 4,
        )
        val privateId = container.memoryManager.createMemory(
            category = MemoryCategory.DECISIONS,
            title = "Segredo privado",
            content = "Informação restrita que não deve ir para o contexto automático.",
            scope = MemoryScope.PRIVATE,
            tags = "privado",
            importance = 5,
        )

        val searchResults = container.memoryManager.observeMemories("Qwen").first()
        assertEquals(1, searchResults.size)
        assertEquals(sharedId, searchResults.first().id)
        assertEquals(SyncState.PENDING_SYNC, searchResults.first().syncState)
        assertEquals(1, container.memoryRepository.countPendingShared())

        // Política: PRIVATE não entra no contexto automático do modelo
        val contextEligible = container.memoryManager.observeContextEligibleMemories().first()
        assertTrue(contextEligible.any { it.id == localId })
        assertTrue(contextEligible.any { it.id == sharedId })
        assertFalse(contextEligible.any { it.id == privateId })

        container.memoryManager.updateMemory(
            id = localId,
            category = MemoryCategory.PERSISTENT_INSTRUCTIONS,
            title = "Idioma oficial J.A.R.V.I.S.",
            content = "Português brasileiro direto e honesto.",
            scope = MemoryScope.LOCAL_ONLY,
            tags = "idioma,regra",
            importance = 5,
        )
        val updated = container.memoryManager.observeMemories("").first().first { it.id == localId }
        assertEquals(2, updated.version)
        assertEquals(SyncState.LOCAL_ONLY, updated.syncState)

        container.memoryManager.deleteMemory(sharedId)
        val remaining = container.memoryManager.observeMemories("").first()
        assertEquals(2, remaining.size)
        assertEquals(0, container.memoryRepository.countPendingShared())
    }

    @Test
    fun `diagnostics reports only verifiable values without fabricated hardware metrics`() = runBlocking {
        val report = container.diagnosticManager.collectReport()
        assertTrue(report.appInitialized)
        assertTrue(report.databaseOperational)
        assertEquals(EngineState.UNAVAILABLE, report.engineState)
        assertFalse(report.isModelLoaded)
        assertEquals("Não medido", report.engineRamUsage)
        assertEquals("Não medido", report.thermalStatus)
        assertEquals("Indisponível", report.inferenceThroughput)
    }

    @Test
    fun `database persists conversations tasks memories and settings across simulated restart`() = runBlocking {
        val dbName = "jarvis_restart_verify.db"
        context.deleteDatabase(dbName)

        // Sessão 1: grava dados reais no arquivo SQLite e fecha o banco
        val dbSession1 = Room.databaseBuilder(context, JarvisDatabase::class.java, dbName)
            .addMigrations(*JarvisMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val container1 = JarvisContainer(context = context, database = dbSession1)

        val conv = container1.conversationManager.createConversation("Sessão Persistente")
        container1.agentRuntime.submitUserMessage(conv.id, "Persistir após reiniciar")
        val task = container1.taskManager.createTask(
            title = "Tarefa sobrevivente",
            objective = "Testar reabertura do Room",
            initialSteps = listOf("Passo 1"),
        )
        container1.taskManager.updateTaskStatus(task.id, TaskStatus.WAITING, "Aguardando reinício")
        container1.memoryManager.createMemory(
            category = MemoryCategory.DECISIONS,
            title = "Decisão local",
            content = "Usar Room 2.7.0 com FTS4 nesta fase.",
            scope = MemoryScope.LOCAL_ONLY,
            tags = "room,fts4",
            importance = 4,
        )
        container1.settingsRepository.updateSettings(
            preferredModelPath = "/sdcard/Models/qwen3.5.gguf",
            contextLength = 8192,
            enableThinkingMode = true,
            themePreference = ThemePreference.LIGHT,
        )
        dbSession1.close()

        // Sessão 2: reabre o mesmo arquivo SQLite simulando reinício do aplicativo
        val dbSession2 = Room.databaseBuilder(context, JarvisDatabase::class.java, dbName)
            .addMigrations(*JarvisMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        val container2 = JarvisContainer(context = context, database = dbSession2)

        val restoredConvs = container2.conversationRepository.observeConversations().first()
        assertEquals(1, restoredConvs.size)
        assertEquals("Sessão Persistente", restoredConvs.first().title)

        val restoredMsgs = container2.conversationRepository.observeMessages(conv.id).first()
        assertEquals(1, restoredMsgs.size)
        assertEquals("Persistir após reiniciar", restoredMsgs.first().content)

        val restoredTasks = container2.taskRepository.observeTasksWithSteps().first()
        assertEquals(1, restoredTasks.size)
        assertEquals(TaskStatus.WAITING, restoredTasks.first().task.status)
        assertEquals(1, restoredTasks.first().steps.size)

        val restoredMemories = container2.memoryManager.observeMemories("FTS4").first()
        assertEquals(1, restoredMemories.size)
        assertEquals("Decisão local", restoredMemories.first().title)

        val restoredSettings = container2.settingsRepository.getSettings()
        assertEquals("/sdcard/Models/qwen3.5.gguf", restoredSettings.preferredModelPath)
        assertEquals(8192, restoredSettings.contextLength)
        assertTrue(restoredSettings.enableThinkingMode)
        assertEquals(ThemePreference.LIGHT, restoredSettings.themePreference)

        dbSession2.close()
    }
}
