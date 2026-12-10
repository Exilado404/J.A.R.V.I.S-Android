package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.AuditLogger
import com.example.data.local.JarvisDatabase
import com.example.data.repository.SettingsRepository
import com.example.inference.EngineAvailability
import com.example.inference.EngineDiagnostics
import com.example.inference.EngineState
import com.example.inference.GenerationParameters
import com.example.inference.InferenceBackendType
import com.example.inference.InferenceChunk
import com.example.inference.InferenceEngine
import com.example.inference.ModelConfig
import com.example.inference.PromptMessage
import com.example.models.GgufParser
import com.example.models.ModelManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GgufParserAndModelManagerTest {

    private lateinit var context: Context
    private lateinit var db: JarvisDatabase
    private lateinit var modelManager: ModelManager
    private lateinit var sourceTempFiles: MutableList<File>

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val modelsDir = File(context.filesDir, "models").apply {
            deleteRecursively()
            mkdirs()
        }
        org.robolectric.shadows.ShadowStatFs.registerStats(modelsDir, 1_500_000, 1_000_000, 1_000_000)
        sourceTempFiles = mutableListOf()
        modelManager = ModelManager(
            context = context,
            localModelDao = db.localModelDao(),
            settingsRepository = SettingsRepository(db.appSettingsDao()),
            inferenceEngine = NoOpTestEngine(),
            auditLogger = AuditLogger(context, db.operationLogDao()),
        )
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "models").deleteRecursively()
        sourceTempFiles.forEach { it.delete() }
    }

    @Test
    fun `gguf parser extracts qwen35 metadata and rejects bad magic version and overflow`() {
        val validBytes = buildSyntheticGgufBytes(
            architecture = "qwen35",
            name = "Qwen3.5-4B-Q4_K_M",
            fileType = 15,
            contextLength = 32768,
            chatTemplate = "<|im_start|>{{content}}<think>",
        )
        val parsed = GgufParser.parse(ByteArrayInputStream(validBytes))
        assertTrue(parsed.isStructurallyValid)
        assertTrue(parsed.isRuntimeCompatible)
        assertEquals("qwen35", parsed.architecture)
        assertEquals("Qwen3.5-4B-Q4_K_M", parsed.modelName)
        assertEquals("Q4_K_M", parsed.quantizationLabel)
        assertEquals(32768, parsed.contextLengthHint)
        assertTrue(parsed.hasChatTemplate)
        assertTrue(parsed.supportsThinkingHint)

        // Magic inválido
        val badMagic = GgufParser.parse(ByteArrayInputStream("NOTG1234".toByteArray()))
        assertFalse(badMagic.isStructurallyValid)
        assertFalse(badMagic.magicValid)

        // Versão não suportada (v99)
        val badVersion = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46554747)
            putInt(99)
            putLong(0)
            putLong(0)
        }.array()
        val parsedBadVer = GgufParser.parse(ByteArrayInputStream(badVersion))
        assertFalse(parsedBadVer.isStructurallyValid)

        // Malicious overflow em tensor_count
        val maliciousOverflow = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46554747)
            putInt(3)
            putLong(Long.MAX_VALUE)
            putLong(0)
        }.array()
        val parsedOverflow = GgufParser.parse(ByteArrayInputStream(maliciousOverflow))
        assertFalse(parsedOverflow.isStructurallyValid)
    }

    @Test
    fun `model manager imports via uri verifies sha256 switches active default and deletes only managed copy`() = runBlocking {
        val extFile = File.createTempFile("qwen_src_", ".gguf", context.cacheDir).apply {
            writeBytes(buildSyntheticGgufBytes("qwen35", "Qwen3.5-Test", 15, 4096, "<|im_start|>"))
            sourceTempFiles.add(this)
        }
        val imported = modelManager.importFromUri(Uri.fromFile(extFile)).getOrThrow()
        assertTrue(imported.isActiveDefault)
        assertTrue(File(imported.managedFilePath).exists())
        assertEquals(64, imported.sha256.length)

        // Segundo modelo importado não sobrescreve padrão até troca explícita
        val extFile2 = File.createTempFile("llama_src_", ".gguf", context.cacheDir).apply {
            writeBytes(buildSyntheticGgufBytes("llama", "Llama-Test", 15, 2048, "chat"))
            sourceTempFiles.add(this)
        }
        val second = modelManager.importFromUri(Uri.fromFile(extFile2)).getOrThrow()
        assertFalse(second.isActiveDefault)

        modelManager.setActiveDefaultModel(second.id).getOrThrow()
        assertEquals(second.id, modelManager.getActiveModel()?.id)

        // Deletar cópia gerenciada remove somente filesDir/models e mantém arquivo fonte intacto
        modelManager.deleteManagedModel(second.id).getOrThrow()
        assertFalse(File(second.managedFilePath).exists())
        assertTrue(extFile2.exists())

        // Arquivo inválido limpa cópia .part/.gguf e falha
        val invalidFile = File.createTempFile("corrupt_", ".gguf", context.cacheDir).apply {
            writeBytes("not-a-gguf-payload".toByteArray())
            sourceTempFiles.add(this)
        }
        val invalidImport = modelManager.importFromUri(Uri.fromFile(invalidFile))
        assertTrue(invalidImport.isFailure)
        val leftoverParts = File(context.filesDir, "models").listFiles()?.filter { it.name.endsWith(".part") }.orEmpty()
        assertTrue(leftoverParts.isEmpty())
    }

    private fun buildSyntheticGgufBytes(
        architecture: String,
        name: String,
        fileType: Int,
        contextLength: Int,
        chatTemplate: String,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeIntLE(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeLongLE(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun writeGgufStr(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            writeLongLE(b.size.toLong())
            out.write(b)
        }

        writeIntLE(0x46554747) // "GGUF"
        writeIntLE(3)          // v3
        writeLongLE(10L)       // tensorCount
        writeLongLE(5L)        // kvCount

        // 1: general.architecture (type 8 = STRING)
        writeGgufStr("general.architecture")
        writeIntLE(8)
        writeGgufStr(architecture)

        // 2: general.name
        writeGgufStr("general.name")
        writeIntLE(8)
        writeGgufStr(name)

        // 3: general.file_type (type 4 = UINT32)
        writeGgufStr("general.file_type")
        writeIntLE(4)
        writeIntLE(fileType)

        // 4: <arch>.context_length
        writeGgufStr("$architecture.context_length")
        writeIntLE(4)
        writeIntLE(contextLength)

        // 5: tokenizer.chat_template
        writeGgufStr("tokenizer.chat_template")
        writeIntLE(8)
        writeGgufStr(chatTemplate)

        return out.toByteArray()
    }

    private class NoOpTestEngine : InferenceEngine {
        override val backendType = InferenceBackendType.UNAVAILABLE
        private val _state = MutableStateFlow(EngineState.UNAVAILABLE)
        override val state: StateFlow<EngineState> = _state.asStateFlow()
        override val diagnostics: StateFlow<EngineDiagnostics> = MutableStateFlow(
            EngineDiagnostics("noop", "NoOp", InferenceBackendType.UNAVAILABLE, EngineState.UNAVAILABLE, false, null, false, null, "Não medido"),
        ).asStateFlow()
        override suspend fun checkAvailability() = EngineAvailability(false, "NoOp")
        override suspend fun load(model: ModelConfig) = Result.failure<Unit>(IllegalStateException("NoOp"))
        override fun generate(messages: List<PromptMessage>, parameters: GenerationParameters): Flow<InferenceChunk> = emptyFlow()
        override suspend fun cancelGeneration() = Unit
        override suspend fun unload() = Result.success(Unit)
        override fun getDiagnostics() = diagnostics.value
    }
}
