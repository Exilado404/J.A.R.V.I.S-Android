package com.example

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.AuditLogger
import com.example.audio.WhisperVoiceManager
import com.example.data.local.JarvisDatabase
import com.example.data.local.entity.SafGrantEntity
import com.example.files.RichDocumentExtractor
import com.example.files.SafDocumentItem
import com.example.files.SafFileManager
import com.example.files.SafGateway
import com.example.models.OnnxModelManager
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MultimodalExtractorsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `rich document extractor parses synthetic pdf xls docx xlsx pptx and utf8 cleanly`() = runBlocking {
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context)
        val extractor = RichDocumentExtractor(context)

        // 1. PDF sintético via PDFBox
        val pdfBytes = ByteArrayOutputStream().use { baos ->
            PDDocument().use { doc ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("Relatorio JARVIS PDFBox")
                    cs.endText()
                }
                doc.save(baos)
            }
            baos.toByteArray()
        }
        val pdfOut = extractor.extractFromStream(ByteArrayInputStream(pdfBytes), "relatorio.pdf").getOrThrow()
        assertTrue(pdfOut.formatLabel.contains("PDFBox"))
        assertTrue(pdfOut.text.contains("Relatorio JARVIS PDFBox"))

        // 2. Planilha .xls via Apache POI (HSSF)
        val xlsBytes = ByteArrayOutputStream().use { baos ->
            HSSFWorkbook().use { wb ->
                val sheet = wb.createSheet("Hardware")
                val row = sheet.createRow(0)
                row.createCell(0).setCellValue("Modelo")
                row.createCell(1).setCellValue("Infinix HOT 50")
                wb.write(baos)
            }
            baos.toByteArray()
        }
        val xlsOut = extractor.extractFromStream(ByteArrayInputStream(xlsBytes), "hardware.xls").getOrThrow()
        assertTrue(xlsOut.formatLabel.contains("POI"))
        assertTrue(xlsOut.text.contains("Infinix HOT 50"))

        // 3. Documento .docx OOXML
        val docxBytes = buildZipBytes(
            "word/document.xml" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>Contrato offline Jarvis</w:t></w:r></w:p>
                  </w:body>
                </w:document>
            """.trimIndent(),
        )
        val docxOut = extractor.extractFromStream(ByteArrayInputStream(docxBytes), "contrato.docx").getOrThrow()
        assertTrue(docxOut.text.contains("Contrato offline Jarvis"))

        // 4. Planilha .xlsx OOXML
        val xlsxBytes = buildZipBytes(
            "xl/sharedStrings.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>RAM_GB</t></si>
                  <si><t>Qwen3.5</t></si>
                </sst>
            """.trimIndent(),
            "xl/worksheets/sheet1.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="s"><v>0</v></c>
                      <c r="B1" t="s"><v>1</v></c>
                      <c r="C1"><v>6</v></c>
                    </row>
                  </sheetData>
                </worksheet>
            """.trimIndent(),
        )
        val xlsxOut = extractor.extractFromStream(ByteArrayInputStream(xlsxBytes), "metricas.xlsx").getOrThrow()
        assertTrue(xlsxOut.text.contains("RAM_GB | Qwen3.5 | 6"))

        // 5. Apresentação .pptx OOXML
        val pptxBytes = buildZipBytes(
            "ppt/slides/slide1.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>Arquitetura Local Offline</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld>
                </p:sld>
            """.trimIndent(),
        )
        val pptxOut = extractor.extractFromStream(ByteArrayInputStream(pptxBytes), "apresentacao.pptx").getOrThrow()
        assertTrue(pptxOut.text.contains("Slide 1"))
        assertTrue(pptxOut.text.contains("Arquitetura Local Offline"))

        // 6. Texto simples UTF-8
        val txtOut = extractor.extractFromStream(ByteArrayInputStream("Olá J.A.R.V.I.S.".toByteArray()), "nota.txt").getOrThrow()
        assertEquals("Olá J.A.R.V.I.S.", txtOut.text)
    }

    @Test
    fun `saf file manager extracts docx content seamlessly during readFileText`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, JarvisDatabase::class.java).allowMainThreadQueries().build()
        try {
            val docxBytes = buildZipBytes(
                "word/document.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body><w:p><w:r><w:t>Texto lido via SAF</w:t></w:r></w:p></w:body>
                    </w:document>
                """.trimIndent(),
            )
            val gateway = object : SafGateway {
                override fun listChildren(treeUri: Uri, folderUri: Uri?) = emptyList<SafDocumentItem>()
                override fun findDocument(treeUri: Uri, targetUri: Uri) =
                    SafDocumentItem(targetUri.toString(), "doc_1", "ata.docx", false, docxBytes.size.toLong(), null, 1L)
                override fun openInputStream(uri: Uri): InputStream = ByteArrayInputStream(docxBytes)
                override fun openOutputStream(uri: Uri, mode: String): OutputStream? = null
                override fun createDirectory(treeUri: Uri, parentUri: Uri?, displayName: String): SafDocumentItem? = null
                override fun createFile(treeUri: Uri, parentUri: Uri?, mimeType: String, displayName: String): SafDocumentItem? = null
                override fun renameDocument(treeUri: Uri, targetUri: Uri, newName: String): SafDocumentItem? = null
                override fun deleteDocument(targetUri: Uri): Boolean = false
            }
            val safMgr = SafFileManager(context, db.safGrantDao(), AuditLogger(context, db.operationLogDao()), gateway)
            db.safGrantDao().upsert(SafGrantEntity("content://tree/docs", "Docs", true, true, 1L))

            val read = safMgr.readFileText("content://tree/docs", "content://tree/docs/ata.docx").getOrThrow()
            assertTrue(read.contains("Texto lido via SAF"))
        } finally {
            db.close()
        }
    }

    @Test
    fun `whisper voice manager writes valid wav header and rejects recording without permission or model`() {
        val header = WhisperVoiceManager.buildWavHeader(
            pcmDataBytes = 32_000L,
            sampleRate = 16_000,
            channels = 1,
            bitsPerSample = 16,
        )
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(header, 8, 4, Charsets.US_ASCII))
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(32_036, buf.getInt(4))
        assertEquals(16_000, buf.getInt(24))
        assertEquals(32_000, buf.getInt(40))

        val voiceMgr = WhisperVoiceManager(context)
        val res = voiceMgr.startRecording()
        assertTrue(res.isFailure)
        assertFalse(voiceMgr.state.value.isRecording)

        val onnxMgr = OnnxModelManager(context)
        assertTrue(onnxMgr.status.value.models.isEmpty())
    }

    private fun buildZipBytes(vararg entries: Pair<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, xml) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(xml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
