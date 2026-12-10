package com.example.files

import android.content.Context
import android.net.Uri
import android.util.Xml
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.apache.poi.hslf.extractor.PowerPointExtractor
import org.apache.poi.hssf.extractor.ExcelExtractor
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.hwpf.extractor.WordExtractor
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ExtractedDocumentContent(
    val text: String,
    val formatLabel: String,
    val truncated: Boolean = false,
)

/**
 * Extrator local de documentos e imagens (PDFBox, Apache POI para .doc/.xls/.ppt,
 * parser XML/ZIP para .docx/.xlsx/.pptx, ML Kit OCR para imagens e texto UTF-8).
 */
class RichDocumentExtractor(private val context: Context) {

    @Volatile
    private var pdfBoxInitialized = false

    private fun ensurePdfBoxReady() {
        if (!pdfBoxInitialized) {
            runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
            pdfBoxInitialized = true
        }
    }

    suspend fun extractFromUri(
        uri: Uri,
        fileName: String,
        mimeType: String? = null,
        maxChars: Int = 24_000,
    ): Result<ExtractedDocumentContent> = withContext(Dispatchers.IO) {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()

        if (isImage(ext, mime)) {
            return@withContext extractOcrFromImageUri(uri, maxChars)
        }

        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException("Não foi possível abrir o arquivo '$fileName'."))

        input.use { stream ->
            extractFromStream(stream, fileName, mimeType, maxChars)
        }
    }

    suspend fun extractFromStream(
        inputStream: InputStream,
        fileName: String,
        mimeType: String? = null,
        maxChars: Int = 24_000,
    ): Result<ExtractedDocumentContent> = withContext(Dispatchers.IO) {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()

        runCatching {
            val (rawText, label) = when {
                ext == "pdf" || mime == "application/pdf" -> extractPdf(inputStream) to "PDF (PDFBox)"
                ext == "doc" || mime == "application/msword" -> extractLegacyDoc(inputStream) to "Word .doc (POI)"
                ext == "xls" || mime == "application/vnd.ms-excel" -> extractLegacyXls(inputStream) to "Excel .xls (POI)"
                ext == "ppt" || mime == "application/vnd.ms-powerpoint" -> extractLegacyPpt(inputStream) to "PowerPoint .ppt (POI)"
                ext == "docx" || mime.contains("wordprocessingml") -> extractDocx(inputStream) to "Word .docx (OOXML)"
                ext == "xlsx" || mime.contains("spreadsheetml") -> extractXlsx(inputStream) to "Excel .xlsx (OOXML)"
                ext == "pptx" || mime.contains("presentationml") -> extractPptx(inputStream) to "PowerPoint .pptx (OOXML)"
                else -> readUtf8Bounded(inputStream, maxChars * 4) to "Texto UTF-8"
            }

            val cleaned = rawText.trim()
            val truncated = cleaned.length > maxChars
            ExtractedDocumentContent(
                text = if (truncated) cleaned.take(maxChars) else cleaned,
                formatLabel = label,
                truncated = truncated,
            )
        }
    }

    private fun extractPdf(inputStream: InputStream): String {
        ensurePdfBoxReady()
        val bytes = readAllBounded(inputStream, MAX_BINARY_BYTES)
        PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
            val stripper = PDFTextStripper().apply {
                sortByPosition = true
            }
            return stripper.getText(doc)
        }
    }

    private fun extractLegacyDoc(inputStream: InputStream): String {
        val bytes = readAllBounded(inputStream, MAX_BINARY_BYTES)
        WordExtractor(ByteArrayInputStream(bytes)).use { extractor ->
            return extractor.text
        }
    }

    private fun extractLegacyXls(inputStream: InputStream): String {
        val bytes = readAllBounded(inputStream, MAX_BINARY_BYTES)
        HSSFWorkbook(ByteArrayInputStream(bytes)).use { wb ->
            ExcelExtractor(wb).use { extractor ->
                extractor.setFormulasNotResults(false)
                extractor.setIncludeSheetNames(true)
                return extractor.text
            }
        }
    }

    private fun extractLegacyPpt(inputStream: InputStream): String {
        val bytes = readAllBounded(inputStream, MAX_BINARY_BYTES)
        PowerPointExtractor(ByteArrayInputStream(bytes)).use { extractor ->
            return extractor.getText(true, true)
        }
    }

    private fun extractDocx(inputStream: InputStream): String {
        val entries = readZipEntries(inputStream, setOf("word/document.xml"))
        val docXml = entries["word/document.xml"] ?: return ""
        return extractXmlTextRuns(docXml, paragraphTag = "p", textTag = "t")
    }

    private fun extractPptx(inputStream: InputStream): String {
        val slides = readZipEntriesMatching(inputStream) { name ->
            name.startsWith("ppt/slides/slide") && name.endsWith(".xml")
        }
        if (slides.isEmpty()) return ""
        return slides.entries
            .sortedBy { extractTrailingNumber(it.key) }
            .joinToString("\n\n") { (name, xml) ->
                val idx = extractTrailingNumber(name)
                val body = extractXmlTextRuns(xml, paragraphTag = "p", textTag = "t")
                if (body.isBlank()) "" else "--- Slide $idx ---\n$body"
            }
            .trim()
    }

    private fun extractXlsx(inputStream: InputStream): String {
        val entries = readZipEntriesMatching(inputStream) { name ->
            name == "xl/sharedStrings.xml" || (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
        }
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::parseXlsxSharedStrings).orEmpty()
        val sheets = entries.filterKeys { it.startsWith("xl/worksheets/sheet") }
            .entries
            .sortedBy { extractTrailingNumber(it.key) }
        return sheets.joinToString("\n\n") { (name, xml) ->
            val idx = extractTrailingNumber(name)
            val rowsText = parseXlsxSheet(xml, sharedStrings)
            if (rowsText.isBlank()) "" else "--- Planilha $idx ---\n$rowsText"
        }.trim()
    }

    private suspend fun extractOcrFromImageUri(
        uri: Uri,
        maxChars: Int,
    ): Result<ExtractedDocumentContent> = runCatching {
        val image = InputImage.fromFilePath(context, uri)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val result = suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { text ->
                        if (cont.isActive) cont.resume(text)
                    }
                    .addOnFailureListener { err ->
                        if (cont.isActive) cont.resumeWithException(err)
                    }
                    .addOnCanceledListener {
                        if (cont.isActive) cont.cancel()
                    }
            }
            val raw = result.text.trim()
            val truncated = raw.length > maxChars
            ExtractedDocumentContent(
                text = if (truncated) raw.take(maxChars) else raw,
                formatLabel = "OCR Imagem (ML Kit)",
                truncated = truncated,
            )
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private fun extractXmlTextRuns(xmlBytes: ByteArray, paragraphTag: String, textTag: String): String {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(ByteArrayInputStream(xmlBytes), Charsets.UTF_8.name())
        val sb = StringBuilder()
        var inText = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val local = parser.name
                    if (local == textTag) inText = true
                }
                XmlPullParser.TEXT -> {
                    if (inText) sb.append(parser.text)
                }
                XmlPullParser.END_TAG -> {
                    val local = parser.name
                    if (local == textTag) {
                        inText = false
                    } else if (local == paragraphTag) {
                        sb.append('\n')
                    }
                }
            }
            event = parser.next()
        }
        return sb.toString().lines().map { it.trimEnd() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun parseXlsxSharedStrings(xmlBytes: ByteArray): List<String> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(ByteArrayInputStream(xmlBytes), Charsets.UTF_8.name())
        val list = mutableListOf<String>()
        var current = StringBuilder()
        var inSi = false
        var inT = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> {
                        inSi = true
                        current = StringBuilder()
                    }
                    "t" -> if (inSi) inT = true
                }
                XmlPullParser.TEXT -> if (inT) current.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inT = false
                    "si" -> {
                        inSi = false
                        list.add(current.toString())
                    }
                }
            }
            event = parser.next()
        }
        return list
    }

    private fun parseXlsxSheet(xmlBytes: ByteArray, sharedStrings: List<String>): String {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(ByteArrayInputStream(xmlBytes), Charsets.UTF_8.name())
        val lines = mutableListOf<String>()
        var rowCells = mutableListOf<String>()
        var cellType = ""
        var cellValue = StringBuilder()
        var inValue = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> rowCells = mutableListOf()
                    "c" -> {
                        cellType = parser.getAttributeValue(null, "t").orEmpty()
                        cellValue = StringBuilder()
                    }
                    "v", "t" -> inValue = true
                }
                XmlPullParser.TEXT -> if (inValue) cellValue.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "v", "t" -> inValue = false
                    "c" -> {
                        val raw = cellValue.toString().trim()
                        val resolved = if (cellType == "s") {
                            raw.toIntOrNull()?.let { idx -> sharedStrings.getOrNull(idx) } ?: raw
                        } else {
                            raw
                        }
                        if (resolved.isNotEmpty()) rowCells.add(resolved)
                    }
                    "row" -> {
                        if (rowCells.isNotEmpty()) lines.add(rowCells.joinToString(" | "))
                    }
                }
            }
            event = parser.next()
        }
        return lines.joinToString("\n")
    }

    private fun readZipEntries(inputStream: InputStream, wanted: Set<String>): Map<String, ByteArray> =
        readZipEntriesMatching(inputStream) { it in wanted }

    private fun readZipEntriesMatching(
        inputStream: InputStream,
        predicate: (String) -> Boolean,
    ): Map<String, ByteArray> {
        val bytes = readAllBounded(inputStream, MAX_BINARY_BYTES)
        val result = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && predicate(entry.name)) {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (total < MAX_ZIP_ENTRY_BYTES) {
                        val n = zis.read(buf, 0, minOf(buf.size, MAX_ZIP_ENTRY_BYTES - total))
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    result[entry.name] = out.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun readUtf8Bounded(inputStream: InputStream, maxBytes: Int): String {
        val buf = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (total < maxBytes) {
            val n = inputStream.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun readAllBounded(inputStream: InputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0
        while (total < maxBytes) {
            val n = inputStream.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun extractTrailingNumber(name: String): Int =
        Regex("(\\d+)\\.xml$").find(name)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

    companion object {
        private const val MAX_BINARY_BYTES = 24 * 1024 * 1024 // 24 MB
        private const val MAX_ZIP_ENTRY_BYTES = 8 * 1024 * 1024 // 8 MB

        fun isRichOrImageDocument(fileName: String, mimeType: String?): Boolean {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
            return ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx") ||
                isImage(ext, mime) ||
                mime == "application/pdf" ||
                mime.contains("msword") ||
                mime.contains("ms-excel") ||
                mime.contains("ms-powerpoint") ||
                mime.contains("officedocument")
        }

        fun isImage(ext: String, mime: String): Boolean =
            ext in setOf("png", "jpg", "jpeg", "webp", "bmp") || mime.startsWith("image/")
    }
}
