package com.example

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.local.JarvisDatabase
import com.example.data.local.JarvisMigrations
import com.example.data.local.entity.ApprovalStatus
import com.example.data.local.entity.DocumentChunkEntity
import com.example.data.local.entity.DocumentSourceEntity
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.ModelImportState
import com.example.data.local.entity.LocalModelEntity
import com.example.data.local.entity.MemoryHistoryEntity
import com.example.data.local.entity.OperationLogEntity
import com.example.data.local.entity.PendingApprovalEntity
import com.example.data.local.entity.SafGrantEntity
import com.example.data.local.entity.SearchProviderType
import com.example.data.local.entity.SyncState
import com.example.data.local.entity.SyncTombstoneEntity
import com.example.data.local.entity.TaskStatus
import com.example.data.repository.MemoryRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JarvisMigrationTest {

    private val testDbName = "jarvis_migration_test.db"

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        JarvisDatabase::class.java,
    )

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(testDbName)
    }

    @Test
    fun `migrate 1 to 2 to 3 preserves all user records converts memory scopes and creates v3 tables`() = runBlocking {
        // 1. Cria banco na versão 1 usando o esquema exportado 1.json e insere dados representativos reais
        helper.createDatabase(testDbName, 1).apply {
            execSQL(
                """
                INSERT INTO conversations (id, title, createdAt, updatedAt, isArchived)
                VALUES ('conv-1', 'Conversa anterior', 1000, 2000, 0)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO messages (id, conversationId, role, content, status, errorCode, createdAt)
                VALUES ('msg-1', 'conv-1', 'USER', 'Mensagem antiga preservada', 'SENT', NULL, 1500)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO tasks (id, title, objective, status, notes, createdAt, updatedAt)
                VALUES ('task-1', 'Tarefa v1', 'Preservar após update', 'WAITING', 'Nota v1', 1000, 2000)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO task_steps (id, taskId, stepOrder, description, status, resultSummary, updatedAt)
                VALUES ('step-1', 'task-1', 1, 'Etapa preservada', 'COMPLETED', 'OK', 1500)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO app_settings (id, preferredModelPath, contextLength, temperature, maxOutputTokens, threadsCount, enableThinkingMode, themePreference, cloudSyncEnabled, updatedAt)
                VALUES (1, '/sdcard/Models/qwen3.5-4b.gguf', 4096, 0.6, 1024, 4, 1, 'DARK', 0, 2000)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO diagnostic_logs (id, level, component, errorCode, message, createdAt)
                VALUES (1, 'INFO', 'Boot', NULL, 'Log v1 preservado', 1200)
                """.trimIndent(),
            )

            // Cenários obrigatórios de migração de memória:
            execSQL(
                """
                INSERT INTO memory_entries (id, globalId, category, title, content, scope, source, importance, tags, version, syncState, createdAt, updatedAt)
                VALUES (1, 'g-1', 'PROJECTS', 'Shared legado 1', 'Conteudo 1', 'SHARED_PENDING', 'manual', 4, 'sync', 1, 'PENDING_SYNC', 100, 100)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO memory_entries (id, globalId, category, title, content, scope, source, importance, tags, version, syncState, createdAt, updatedAt)
                VALUES (2, 'g-2', 'KNOWLEDGE', 'Shared legado 2', 'Conteudo 2', 'SHARED_PENDING', 'manual', 3, 'sync', 1, 'SYNC_DISABLED', 100, 101)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO memory_entries (id, globalId, category, title, content, scope, source, importance, tags, version, syncState, createdAt, updatedAt)
                VALUES (3, 'g-3', 'PREFERENCES', 'Local antigo', 'Conteudo 3', 'LOCAL_ONLY', 'manual', 5, 'local', 1, 'SYNC_DISABLED', 100, 102)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO memory_entries (id, globalId, category, title, content, scope, source, importance, tags, version, syncState, createdAt, updatedAt)
                VALUES (4, 'g-4', 'DECISIONS', 'Privado', 'Segredo', 'PRIVATE', 'manual', 5, 'privado', 1, 'PENDING_SYNC', 100, 103)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO memory_entries (id, globalId, category, title, content, scope, source, importance, tags, version, syncState, createdAt, updatedAt)
                VALUES (5, 'g-5', 'SUMMARIES', 'Shared sem estado', 'Conteudo 5', 'SHARED', 'manual', 3, 'shared', 1, 'LOCAL_ONLY', 100, 104)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO memory_entries (id, globalId, category, title, content, scope, source, importance, tags, version, syncState, createdAt, updatedAt)
                VALUES (6, 'g-6', 'KNOWLEDGE', 'Shared synced', 'Conteudo 6', 'SHARED', 'manual', 3, 'shared', 2, 'SYNCED', 100, 105)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO memory_entries (id, globalId, category, title, content, scope, source, importance, tags, version, syncState, createdAt, updatedAt)
                VALUES (7, 'g-7', 'KNOWLEDGE', 'Desconhecido', 'Conteudo 7', 'LEGACY_UNKNOWN', 'manual', 2, 'unknown', 1, 'UNKNOWN_SYNC', 100, 106)
                """.trimIndent(),
            )
            close()
        }

        // 2. Executa e valida esquema 1 -> 2 -> 3 -> 4 contra 2.json, 3.json e 4.json
        helper.runMigrationsAndValidate(
            testDbName,
            2,
            true,
            JarvisMigrations.MIGRATION_1_2,
        ).close()
        helper.runMigrationsAndValidate(
            testDbName,
            3,
            true,
            JarvisMigrations.MIGRATION_2_3,
        ).close()
        helper.runMigrationsAndValidate(
            testDbName,
            4,
            true,
            JarvisMigrations.MIGRATION_3_4,
        ).close()

        // 3. Reabre com Room real na versão 3 e verifica dados preservados e novas tabelas
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbV3 = Room.databaseBuilder(context, JarvisDatabase::class.java, testDbName)
            .addMigrations(*JarvisMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val convs = dbV3.conversationDao().observeActiveConversations().first()
            assertEquals(1, convs.size)
            assertEquals("Conversa anterior", convs.first().title)

            val msgs = dbV3.messageDao().getMessagesOnce("conv-1")
            assertEquals(1, msgs.size)
            assertEquals("Mensagem antiga preservada", msgs.first().content)

            val tasks = dbV3.taskDao().observeTasksWithSteps().first()
            assertEquals(1, tasks.size)
            assertEquals(TaskStatus.WAITING, tasks.first().task.status)
            assertEquals(1, tasks.first().steps.size)

            val settings = dbV3.appSettingsDao().getSettingsOnce()!!
            assertEquals("/sdcard/Models/qwen3.5-4b.gguf", settings.preferredModelPath)
            assertTrue(settings.enableThinkingMode)
            assertEquals(SearchProviderType.DUCKDUCKGO, settings.searchProvider)
            assertEquals(6, settings.maxToolIterations)
            assertEquals(20_000L, settings.toolTimeoutMs)
            assertTrue(settings.allowInternetSearch)

            val logs = dbV3.diagnosticLogDao().observeRecent(10).first()
            assertEquals(1, logs.size)

            val memRepo = MemoryRepository(
                memoryDao = dbV3.memoryDao(),
                memoryHistoryDao = dbV3.memoryHistoryDao(),
                memoryConflictDao = dbV3.memoryConflictDao(),
            )
            val allMemories = memRepo.observeAll().first().associateBy { it.id }
            assertEquals(7, allMemories.size)

            assertEquals(MemoryScope.SHARED, allMemories[1L]!!.scope)
            assertEquals(SyncState.PENDING_SYNC, allMemories[1L]!!.syncState)
            assertEquals(MemoryScope.SHARED, allMemories[2L]!!.scope)
            assertEquals(SyncState.PENDING_SYNC, allMemories[2L]!!.syncState)
            assertEquals(MemoryScope.LOCAL_ONLY, allMemories[3L]!!.scope)
            assertEquals(SyncState.LOCAL_ONLY, allMemories[3L]!!.syncState)
            assertEquals(MemoryScope.PRIVATE, allMemories[4L]!!.scope)
            assertEquals(SyncState.LOCAL_ONLY, allMemories[4L]!!.syncState)
            assertEquals(MemoryScope.SHARED, allMemories[5L]!!.scope)
            assertEquals(SyncState.PENDING_SYNC, allMemories[5L]!!.syncState)
            assertEquals(MemoryScope.SHARED, allMemories[6L]!!.scope)
            assertEquals(SyncState.SYNCED, allMemories[6L]!!.syncState)
            assertEquals(MemoryScope.LOCAL_ONLY, allMemories[7L]!!.scope)
            assertEquals(SyncState.LOCAL_ONLY, allMemories[7L]!!.syncState)

            assertEquals(3, memRepo.countPendingShared())

            val contextEligible = memRepo.observeContextEligible().first()
            assertFalse(contextEligible.any { it.id == 4L })
            assertEquals(6, contextEligible.size)

            val ftsResults = memRepo.search("Shared").first()
            assertEquals(4, ftsResults.size)

            // Exercita DAOs v3 no banco migrado
            dbV3.localModelDao().upsert(
                LocalModelEntity(
                    id = "m1",
                    displayName = "Qwen3.5-4B",
                    sourceFileName = "qwen3.5-4b-q4_k_m.gguf",
                    managedFilePath = "/data/user/0/app/files/models/qwen.gguf",
                    sizeBytes = 1024L,
                    sha256 = "abc",
                    architecture = "qwen3",
                    quantizationLabel = "Q4_K_M",
                    ggufFileType = 15,
                    ggufVersion = 3,
                    tensorCount = 100,
                    kvCount = 20,
                    contextLengthHint = 32768,
                    hasChatTemplate = true,
                    supportsThinkingHint = true,
                    isStructurallyValid = true,
                    isRuntimeCompatible = true,
                    compatibilityNote = "OK",
                    importState = ModelImportState.READY,
                    isActiveDefault = true,
                    createdAt = 10L,
                    updatedAt = 10L,
                ),
            )
            assertEquals("m1", dbV3.localModelDao().getActiveDefault()?.id)

            dbV3.safGrantDao().upsert(
                SafGrantEntity(
                    uri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FJARVIS",
                    displayName = "JARVIS",
                    canRead = true,
                    canWrite = true,
                    grantedAt = 10L,
                ),
            )
            assertEquals(1, dbV3.safGrantDao().countAll())

            dbV3.operationLogDao().insert(
                OperationLogEntity(
                    operationId = "op-1",
                    toolName = "file_list",
                    riskLevel = "LEVEL_1",
                    decision = "ALLOW",
                    targetSummary = "JARVIS",
                    outcome = "OK",
                    verified = true,
                    durationMs = 12L,
                    detailsJson = "{}",
                    createdAt = 10L,
                ),
            )
            assertEquals(1, dbV3.operationLogDao().getRecentOnce(10).size)

            dbV3.pendingApprovalDao().upsert(
                PendingApprovalEntity(
                    id = "apr-1",
                    taskId = null,
                    conversationId = "conv-1",
                    toolName = "file_delete",
                    riskLevel = "LEVEL_3",
                    argumentsJson = "{}",
                    summaryPtBr = "Excluir nota.txt",
                    status = ApprovalStatus.PENDING,
                    createdAt = 10L,
                    resolvedAt = null,
                ),
            )
            assertEquals(1, dbV3.pendingApprovalDao().observePending().first().size)

            dbV3.memoryHistoryDao().insert(
                MemoryHistoryEntity(
                    memoryId = 1L,
                    globalId = "g-1",
                    version = 1,
                    title = "Shared legado 1",
                    content = "Conteudo 1",
                    scope = MemoryScope.SHARED,
                    changeReason = "snapshot",
                    createdAt = 10L,
                ),
            )
            assertEquals(1, dbV3.memoryHistoryDao().getHistoryForMemoryOnce(1L).size)
        } finally {
            dbV3.close()
        }
    }

    @Test
    fun `migrate 2 to 3 preserves existing v2 records and defaults new settings`() = runBlocking {
        helper.createDatabase(testDbName, 2).apply {
            execSQL(
                """
                INSERT INTO conversations (id, title, createdAt, updatedAt, isArchived)
                VALUES ('conv-v2', 'Conversa v2', 3000, 4000, 0)
                """.trimIndent(),
            )
            execSQL(
                """
                INSERT INTO app_settings (id, preferredModelPath, contextLength, temperature, maxOutputTokens, threadsCount, enableThinkingMode, themePreference, cloudSyncEnabled, updatedAt)
                VALUES (1, '/data/models/qwen.gguf', 2048, 0.5, 512, 4, 0, 'SYSTEM', 1, 4000)
                """.trimIndent(),
            )
            close()
        }

        helper.runMigrationsAndValidate(
            testDbName,
            3,
            true,
            JarvisMigrations.MIGRATION_2_3,
        ).close()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbV3 = Room.databaseBuilder(context, JarvisDatabase::class.java, testDbName)
            .addMigrations(*JarvisMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val convs = dbV3.conversationDao().observeActiveConversations().first()
            assertEquals(1, convs.size)
            assertEquals("Conversa v2", convs.first().title)

            val settings = dbV3.appSettingsDao().getSettingsOnce()!!
            assertEquals("/data/models/qwen.gguf", settings.preferredModelPath)
            assertEquals(2048, settings.contextLength)
            assertTrue(settings.cloudSyncEnabled)
            assertEquals("", settings.cloudflareWorkerUrl)
            assertEquals(6, settings.maxToolIterations)
        } finally {
            dbV3.close()
        }
    }

    @Test
    fun `migrate 3 to 4 preserves pending approvals creates tombstones and enables document fts4 search`() = runBlocking {
        helper.createDatabase(testDbName, 3).apply {
            execSQL(
                """
                INSERT INTO pending_approvals (id, taskId, conversationId, toolName, riskLevel, argumentsJson, summaryPtBr, status, createdAt, resolvedAt)
                VALUES ('apr-v3', NULL, 'conv-v3', 'rename_file', 'LEVEL_2_MODIFY', '{"newName":"ok.txt"}', 'Renomear', 'PENDING', 1000, NULL)
                """.trimIndent(),
            )
            close()
        }

        helper.runMigrationsAndValidate(
            testDbName,
            4,
            true,
            JarvisMigrations.MIGRATION_3_4,
        ).close()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbV4 = Room.databaseBuilder(context, JarvisDatabase::class.java, testDbName)
            .addMigrations(*JarvisMigrations.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

        try {
            val preservedApproval = dbV4.pendingApprovalDao().getById("apr-v3")!!
            assertEquals("", preservedApproval.argsHash)
            assertEquals(0L, preservedApproval.expiresAt)

            dbV4.syncTombstoneDao().upsert(
                SyncTombstoneEntity("g-del-1", memoryVersion = 3, deletedAt = 5000L, syncState = SyncState.PENDING_SYNC),
            )
            assertEquals(1, dbV4.syncTombstoneDao().getPendingOnce().size)

            dbV4.documentIndexDao().replaceDocumentIndex(
                source = DocumentSourceEntity(
                    documentUri = "content://tree/docs/contrato.pdf",
                    treeUri = "content://tree/docs",
                    displayName = "contrato.pdf",
                    formatLabel = "PDF (PDFBox)",
                    sizeBytes = 2048L,
                    contentSha256 = "deadbeef",
                    totalChunks = 1,
                    ocrApplied = false,
                    indexedAt = 5000L,
                    updatedAt = 5000L,
                ),
                chunks = listOf(
                    DocumentChunkEntity(
                        documentUri = "content://tree/docs/contrato.pdf",
                        documentName = "contrato.pdf",
                        chunkIndex = 1,
                        citationLabel = "Página 1",
                        content = "Cláusula de confidencialidade offline no Infinix HOT 50.",
                        createdAt = 5000L,
                    ),
                ),
            )
            val hits = dbV4.documentIndexDao().searchChunksFts("confidencialidade*", 10)
            assertEquals(1, hits.size)
            assertEquals("Página 1", hits.first().citationLabel)
        } finally {
            dbV4.close()
        }
    }
}
