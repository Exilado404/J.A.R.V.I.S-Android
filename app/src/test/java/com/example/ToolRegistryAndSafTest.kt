package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.AuditLogger
import com.example.agent.MemoryManager
import com.example.agent.PermissionDecision
import com.example.agent.PermissionManager
import com.example.agent.PermissionRiskLevel
import com.example.agent.TaskManager
import com.example.data.local.JarvisDatabase
import com.example.data.local.entity.SafGrantEntity
import com.example.data.repository.MemoryRepository
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TaskRepository
import com.example.files.SafDocumentItem
import com.example.files.SafFileManager
import com.example.files.SafGateway
import com.example.search.InternetSearchManager
import com.example.tools.ToolFactory
import com.example.tools.ToolRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ToolRegistryAndSafTest {

    private lateinit var context: Context
    private lateinit var db: JarvisDatabase
    private lateinit var fakeGateway: InMemorySafGateway
    private lateinit var safFileManager: SafFileManager
    private lateinit var auditLogger: AuditLogger
    private lateinit var permissionManager: PermissionManager
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var toolRegistry: ToolRegistry

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        auditLogger = AuditLogger(context, db.operationLogDao())
        settingsRepository = SettingsRepository(db.appSettingsDao())
        fakeGateway = InMemorySafGateway()
        safFileManager = SafFileManager(context, db.safGrantDao(), auditLogger, fakeGateway)
        db.safGrantDao().upsert(
            SafGrantEntity("content://tree/jarvis", "JARVIS", true, true, System.currentTimeMillis()),
        )
        permissionManager = PermissionManager(db.pendingApprovalDao()) { safFileManager.countAuthorizedTrees() }
        val memManager = MemoryManager(MemoryRepository(db.memoryDao(), db.memoryHistoryDao(), db.memoryConflictDao()))
        val taskManager = TaskManager(TaskRepository(db.taskDao()))
        val searchManager = InternetSearchManager(settingsRepository)
        toolRegistry = ToolRegistry(
            tools = ToolFactory(safFileManager, searchManager, memManager, taskManager).buildAllTools(),
            permissionManager = permissionManager,
            auditLogger = auditLogger,
            settingsRepository = settingsRepository,
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `tool registry registers all 17 tools validates json schema and enforces immutable permission policies`() = runBlocking {
        assertEquals(17, toolRegistry.listTools().size)
        assertEquals(PermissionDecision.DENIED_BY_POLICY, permissionManager.evaluateAction(PermissionRiskLevel.LEVEL_4_ADMIN, true))

        // Falha de schema (falta treeUri em create_file)
        val schemaErr = toolRegistry.invokeTool("create_file", JSONObject("""{"name":"a.txt"}"""))
        assertFalse(schemaErr.success)
        assertEquals("SCHEMA_VALIDATION_ERROR", schemaErr.errorCode)

        // Criação controlada via ferramenta + verificação real + auditoria
        val createRes = toolRegistry.invokeTool(
            "create_file",
            JSONObject("""{"treeUri":"content://tree/jarvis","name":"plano.txt","content":"etapa 1"}"""),
        )
        assertTrue(createRes.success)
        assertTrue(createRes.verified)

        // delete_file exige aprovação humana (LEVEL_3), mesmo se explícito no argumento JSON do LLM
        val listOut = safFileManager.listFiles("content://tree/jarvis").getOrThrow()
        val createdUri = listOut.first { it.name == "plano.txt" }.uri
        val deleteAttempt = toolRegistry.invokeTool(
            "delete_file",
            JSONObject("""{"treeUri":"content://tree/jarvis","documentUri":"$createdUri"}"""),
            explicitUserApproval = false,
        )
        assertFalse(deleteAttempt.success)
        assertNotNull(deleteAttempt.requiresApprovalId)
        assertNotNull(fakeGateway.findDocument(Uri.parse("content://tree/jarvis"), Uri.parse(createdUri)))
    }

    @Test
    fun `saf file manager enforces boundary prevents silent overwrite and preserves origin on copy verification failure`() = runBlocking {
        // Pasta não autorizada deve falhar
        val unauthorized = safFileManager.listFiles("content://tree/unauthorized")
        assertTrue(unauthorized.isFailure)

        // Duplicata sem disambiguation sinaliza conflito; com disambiguation cria "(1)"
        val first = safFileManager.createFile("content://tree/jarvis", null, "relatorio.txt", "v1")
        assertTrue(first.success)
        val dupFail = safFileManager.createFile("content://tree/jarvis", null, "relatorio.txt", "v2", disambiguateOnDuplicate = false)
        assertFalse(dupFail.success)
        assertTrue(dupFail.duplicateConflict)

        val dupSafe = safFileManager.createFile("content://tree/jarvis", null, "relatorio.txt", "v2", disambiguateOnDuplicate = true)
        assertTrue(dupSafe.success)
        assertEquals("relatorio (1).txt", dupSafe.item?.name)

        // Se verificação SHA-256 na leitura do destino falhar durante moveFile, origem NUNCA é removida
        fakeGateway.corruptReadOnUriContaining = "copied"
        val moveFail = safFileManager.moveFile(
            treeUriString = "content://tree/jarvis",
            sourceDocUriString = first.item!!.uri,
            destParentUriString = null,
            newName = "copied.txt",
        )
        assertFalse(moveFail.success)
        assertNotNull(fakeGateway.findDocument(Uri.parse("content://tree/jarvis"), Uri.parse(first.item.uri)))
        assertNull(fakeGateway.files.values.firstOrNull { it.name == "copied.txt" })

        val ops = auditLogger.getRecentOperationsOnce(20)
        assertTrue(ops.isNotEmpty())
    }

    @Test
    fun `internet search parser extracts duckduckgo html snippets cleanly and fails when disabled`() = runBlocking {
        val searchMgr = InternetSearchManager(settingsRepository)
        val sampleHtml = """
            <html><body>
            <a class="result__a" href="https://example.com/qwen">Qwen3.5 GGUF Docs</a>
            <a class="result__snippet">Quantização Q4_K_M recomendada para 6 GB RAM.</a>
            </body></html>
        """.trimIndent()
        val parsed = searchMgr.parseDuckDuckGoHtml(sampleHtml, 5)
        assertEquals(1, parsed.size)
        assertEquals("Qwen3.5 GGUF Docs", parsed.first().title)
        assertTrue(parsed.first().snippet.contains("Q4_K_M"))

        settingsRepository.updateSettings(allowInternetSearch = false)
        val blocked = searchMgr.search("android llama cpp")
        assertFalse(blocked.success)
    }

    private class InMemorySafGateway : SafGateway {
        data class Node(
            val uri: String,
            val parentUri: String?,
            var name: String,
            val isDirectory: Boolean,
            var bytes: ByteArray = ByteArray(0),
        )
        val files = linkedMapOf<String, Node>()
        var corruptReadOnUriContaining: String? = null
        private var counter = 0

        override fun listChildren(treeUri: Uri, folderUri: Uri?): List<SafDocumentItem> {
            val parent = folderUri?.toString()
            return files.values.filter { it.parentUri == parent }.map { it.toItem() }
        }

        override fun findDocument(treeUri: Uri, targetUri: Uri): SafDocumentItem? =
            files[targetUri.toString()]?.toItem()

        override fun openInputStream(uri: Uri): InputStream? {
            val node = files[uri.toString()] ?: return null
            val bytes = if (corruptReadOnUriContaining != null && node.name.contains(corruptReadOnUriContaining!!)) {
                "corrupted-after-write".toByteArray()
            } else {
                node.bytes
            }
            return ByteArrayInputStream(bytes)
        }

        override fun openOutputStream(uri: Uri, mode: String): OutputStream? {
            val node = files[uri.toString()] ?: return null
            return object : ByteArrayOutputStream() {
                override fun close() {
                    node.bytes = toByteArray()
                    super.close()
                }
            }
        }

        override fun createDirectory(treeUri: Uri, parentUri: Uri?, displayName: String): SafDocumentItem {
            counter += 1
            val uri = "content://tree/jarvis/doc/dir_$counter"
            val node = Node(uri, parentUri?.toString(), displayName, true)
            files[uri] = node
            return node.toItem()
        }

        override fun createFile(treeUri: Uri, parentUri: Uri?, mimeType: String, displayName: String): SafDocumentItem {
            counter += 1
            val uri = "content://tree/jarvis/doc/file_$counter"
            val node = Node(uri, parentUri?.toString(), displayName, false)
            files[uri] = node
            return node.toItem()
        }

        override fun renameDocument(treeUri: Uri, targetUri: Uri, newName: String): SafDocumentItem? {
            val node = files[targetUri.toString()] ?: return null
            node.name = newName
            return node.toItem()
        }

        override fun deleteDocument(targetUri: Uri): Boolean = files.remove(targetUri.toString()) != null

        private fun Node.toItem() = SafDocumentItem(uri, uri, name, isDirectory, bytes.size.toLong(), "text/plain", 1L)
    }
}
