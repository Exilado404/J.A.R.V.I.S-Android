package com.example.files

import android.content.Context
import android.net.Uri
import android.util.Xml
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ExtractedDocumentContent(
    val text: String,
    val formatLabel: String,
    val truncated: Boolean = false,
)

data class ExtractedDocumentChunk(
    val citationLabel: String,
    val text: String,
)

data class StructuredDocumentExtraction(
    val formatLabel: String,
    val chunks: List<ExtractedDocumentChunk>,
    val fullText: String,
    val contentSha256: String,
    val sizeBytes: Long,
    val ocrApplied: Boolean,
    val truncated: Boolean = false,
)

/**
 * Extrator local de documentos e imagens com leitura em arquivo temporário/streaming (sem OOM em 6 GB RAM)
 * e citações estruturadas por página, parágrafo/seção, planilha/célula, slide ou OCR.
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
    ): Result<ExtractedDocumentContent> =
        extractStructuredFromUri(uri, fileName, mimeType, maxChars).map { structured ->
            ExtractedDocumentContent(
                text = structured.fullText,
                formatLabel = structured.formatLabel,
                truncated = structured.truncated,
            )
        }

    suspend fun extractFromStream(
        inputStream: InputStream,
        fileName: String,
        mimeType: String? = null,
        maxChars: Int = 24_000,
    ): Result<ExtractedDocumentContent> =
        extractStructuredFromStream(inputStream, fileName, mimeType, maxChars).map { structured ->
            ExtractedDocumentContent(
                text = structured.fullText,
                formatLabel = structured.formatLabel,
                truncated = structured.truncated,
            )
        }

    suspend fun extractStructuredFromUri(
        uri: Uri,
        fileName: String,
        mimeType: String? = null,
        maxChars: Int = 120_000,
    ): Result<StructuredDocumentExtraction> = withContext(Dispatchers.IO) {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()

        if (isImage(ext, mime)) {
            return@withContext extractOcrFromImageUri(uri, maxChars)
        }

        val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return@withContext Result.failure(IllegalStateException("Não foi possível abrir o arquivo '$fileName'."))

        input.use { stream ->
            extractStructuredFromStream(stream, fileName, mimeType, maxChars)
        }
    }

    suspend fun extractStructuredFromStream(
        inputStream: InputStream,
        fileName: String,
        mimeType: String? = null,
        maxChars: Int = 120_000,
    ): Result<StructuredDocumentExtraction> = withContext(Dispatchers.IO) {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
        val tempFile = File.createTempFile("jarvis_doc_", ".tmp", context.cacheDir)

        try {
            val (sizeBytes, sha256) = streamToTempFileBounded(inputStream, tempFile, MAX_STREAM_BYTES)
            val result = when {
                ext == "pdf" || mime == "application/pdf" ->
                    extractPdfChunks(tempFile) to "PDF (PDFBox)"
                ext == "doc" || mime == "application/msword" ->
                    extractLegacyDocChunks(tempFile) to "Word .doc (POI)"
                ext == "xls" || mime == "application/vnd.ms-excel" ->
                    extractLegacyXlsChunks(tempFile) to "Excel .xls (POI)"
                ext == "ppt" || mime == "application/vnd.ms-powerpoint" ->
                    extractLegacyPptChunks(tempFile) to "PowerPoint .ppt (POI)"
                ext == "docx" || mime.contains("wordprocessingml") ->
                    extractDocxChunks(tempFile) to "Word .docx (OOXML)"
                ext == "xlsx" || mime.contains("spreadsheetml") ->
                    extractXlsxChunks(tempFile) to "Excel .xlsx (OOXML)"
                ext == "pptx" || mime.contains("presentationml") ->
                    extractPptxChunks(tempFile) to "PowerPoint .pptx (OOXML)"
                else ->
                    extractPlainTextChunks(tempFile, maxChars * 2) to "Texto UTF-8"
            }

            val (chunks, formatLabel) = result
            val assembled = buildFullTextFromChunks(chunks)
            val truncated = assembled.length > maxChars
            val finalText = if (truncated) assembled.take(maxChars) else assembled

            Result.success(
                StructuredDocumentExtraction(
                    formatLabel = formatLabel,
                    chunks = chunks,
                    fullText = finalText,
                    contentSha256 = sha256,
                    sizeBytes = sizeBytes,
                    ocrApplied = false,
                    truncated = truncated,
                ),
            )
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempFile.delete()
        }
    }

    private fun extractPdfChunks(file: File): List<ExtractedDocumentChunk> {
        ensurePdfBoxReady()
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val totalPages = doc.numberOfPages.coerceAtLeast(0)
            if (totalPages == 0) return emptyList()
            val stripper = PDFTextStripper().apply {
                sortByPosition = true
            }
            val chunks = mutableListOf<ExtractedDocumentChunk>()
            for (page in 1..totalPages) {
                stripper.startPage = page
                stripper.endPage = page
                val pageText = stripper.getText(doc).trim()
                if (pageText.isNotEmpty()) {
                    splitLongText(pageText, "Página $page", chunks)
                }
            }
            return chunks
        }
    }

    private fun extractLegacyDocChunks(file: File): List<ExtractedDocumentChunk> {
        FileInputStream(file).use { fis ->
            WordExtractor(fis).use { extractor ->
                return chunkParagraphs(extractor.text.trim(), "Seção")
            }
        }
    }

    private fun extractLegacyXlsChunks(file: File): List<ExtractedDocumentChunk> {
        FileInputStream(file).use { fis ->
            HSSFWorkbook(fis).use { wb ->
                ExcelExtractor(wb).use { extractor ->
                    extractor.setFormulasNotResults(false)
                    extractor.setIncludeSheetNames(true)
                    return chunkParagraphs(extractor.text.trim(), "Planilha XLS")
                }
            }
        }
    }

    private fun extractLegacyPptChunks(file: File): List<ExtractedDocumentChunk> {
        FileInputStream(file).use { fis ->
            PowerPointExtractor(fis).use { extractor ->
                return chunkParagraphs(extractor.getText(true, true).trim(), "Slide PPT")
            }
        }
    }

    private fun extractDocxChunks(file: File): List<ExtractedDocumentChunk> {
        val docXml = readZipEntry(file, "word/document.xml") ?: return emptyList()
        val text = extractXmlTextRuns(docXml, paragraphTag = "p", textTag = "t")
        return chunkParagraphs(text, "Seção")
    }

    private fun extractPptxChunks(file: File): List<ExtractedDocumentChunk> {
        val slides = readZipEntriesMatching(file) { name ->
            name.startsWith("ppt/slides/slide") && name.endsWith(".xml")
        }
        if (slides.isEmpty()) return emptyList()
        val chunks = mutableListOf<ExtractedDocumentChunk>()
        slides.entries
            .sortedBy { extractTrailingNumber(it.key) }
            .forEach { (name, xml) ->
                val idx = extractTrailingNumber(name)
                val body = extractXmlTextRuns(xml, paragraphTag = "p", textTag = "t")
                if (body.isNotBlank()) {
                    splitLongText(body, "Slide $idx", chunks)
                }
            }
        return chunks
    }

    private fun extractXlsxChunks(file: File): List<ExtractedDocumentChunk> {
        val entries = readZipEntriesMatching(file) { name ->
            name == "xl/sharedStrings.xml" || (name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))
        }
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::parseXlsxSharedStrings).orEmpty()
        val sheets = entries.filterKeys { it.startsWith("xl/worksheets/sheet") }
            .entries
            .sortedBy { extractTrailingNumber(it.key) }
        val chunks = mutableListOf<ExtractedDocumentChunk>()
        sheets.forEach { (name, xml) ->
            val sheetIdx = extractTrailingNumber(name)
            val sheetRows = parseXlsxSheetRows(xml, sharedStrings)
            if (sheetRows.isEmpty()) return@forEach
            sheetRows.chunked(25).forEach { group ->
                val firstRef = group.first().firstCellRef
                val lastRef = group.last().lastCellRef
                val label = if (firstRef.isNotBlank() && lastRef.isNotBlank()) {
                    "Planilha $sheetIdx ($firstRef–$lastRef)"
                } else {
                    "Planilha $sheetIdx"
                }
                val content = group.joinToString("\n") { it.lineText }
                chunks.add(ExtractedDocumentChunk(citationLabel = label, text = content))
            }
        }
        return chunks
    }

    private fun extractPlainTextChunks(file: File, maxBytes: Int): List<ExtractedDocumentChunk> {
        val text = FileInputStream(file).use { stream ->
            readUtf8Bounded(stream, maxBytes)
        }.trim()
        if (text.isEmpty()) return emptyList()
        return chunkParagraphs(text, "Seção")
    }

    private suspend fun extractOcrFromImageUri(
        uri: Uri,
        maxChars: Int,
    ): Result<StructuredDocumentExtraction> = runCatching {
        val sha = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(16 * 1024)
                var size = 0L
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        md.update(buf, 0, n)
                        size += n
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) } to size
            }
        }.getOrNull() ?: ("" to 0L)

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
            val finalText = if (truncated) raw.take(maxChars) else raw
            val chunks = if (finalText.isBlank()) {
                emptyList()
            } else {
                chunkParagraphs(finalText, "OCR Bloco")
            }
            StructuredDocumentExtraction(
                formatLabel = "OCR Imagem (ML Kit)",
                chunks = chunks,
                fullText = finalText,
                contentSha256 = sha.first,
                sizeBytes = sha.second,
                ocrApplied = true,
                truncated = truncated,
            )
        } finally {
            runCatching { recognizer.close() }
        }
    }

    private fun buildFullTextFromChunks(chunks: List<ExtractedDocumentChunk>): String {
        if (chunks.isEmpty()) return ""
        if (chunks.size == 1 && !chunks.first().citationLabel.startsWith("Slide") && !chunks.first().citationLabel.startsWith("Planilha")) {
            return chunks.first().text
        }
        return chunks.joinToString("\n\n") { chunk ->
            val header = chunk.citationLabel
            if (header.startsWith("Slide ") || header.startsWith("Planilha ")) {
                "--- $header ---\n${chunk.text}"
            } else {
                chunk.text
            }
        }.trim()
    }

    private fun chunkParagraphs(text: String, prefix: String, targetChunkChars: Int = 900): List<ExtractedDocumentChunk> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= targetChunkChars) {
            return listOf(ExtractedDocumentChunk("$prefix 1", clean))
        }
        val chunks = mutableListOf<ExtractedDocumentChunk>()
        val current = StringBuilder()
        var index = 1
        for (line in clean.lines()) {
            if (current.isNotEmpty() && current.length + line.length + 1 > targetChunkChars) {
                chunks.add(ExtractedDocumentChunk("$prefix $index", current.toString().trim()))
                current.clear()
                index += 1
            }
            if (line.length > targetChunkChars) {
                if (current.isNotEmpty()) {
                    chunks.add(ExtractedDocumentChunk("$prefix $index", current.toString().trim()))
                    current.clear()
                    index += 1
                }
                splitLongText(line, "$prefix $index", chunks, targetChunkChars)
                index += 1
            } else {
                if (current.isNotEmpty()) current.append('\n')
                current.append(line)
            }
        }
        if (current.isNotBlank()) {
            chunks.add(ExtractedDocumentChunk("$prefix $index", current.toString().trim()))
        }
        return chunks
    }

    private fun splitLongText(
        text: String,
        citationLabel: String,
        out: MutableList<ExtractedDocumentChunk>,
        maxChunkChars: Int = 1000,
    ) {
        val trimmed = text.trim()
        if (trimmed.length <= maxChunkChars) {
            out.add(ExtractedDocumentChunk(citationLabel, trimmed))
            return
        }
        var offset = 0
        var part = 1
        while (offset < trimmed.length) {
            val end = minOf(trimmed.length, offset + maxChunkChars)
            val slice = trimmed.substring(offset, end).trim()
            if (slice.isNotEmpty()) {
                val label = if (offset == 0 && end == trimmed.length) citationLabel else "$citationLabel (parte $part)"
                out.add(ExtractedDocumentChunk(label, slice))
                part += 1
            }
            offset = end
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

    private data class XlsxRowLine(
        val firstCellRef: String,
        val lastCellRef: String,
        val lineText: String,
    )

    private fun parseXlsxSheetRows(xmlBytes: ByteArray, sharedStrings: List<String>): List<XlsxRowLine> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(ByteArrayInputStream(xmlBytes), Charsets.UTF_8.name())
        val lines = mutableListOf<XlsxRowLine>()
        var rowCells = mutableListOf<String>()
        var firstRef = ""
        var lastRef = ""
        var currentRef = ""
        var cellType = ""
        var cellValue = StringBuilder()
        var inValue = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        rowCells = mutableListOf()
                        firstRef = ""
                        lastRef = ""
                    }
                    "c" -> {
                        cellType = parser.getAttributeValue(null, "t").orEmpty()
                        currentRef = parser.getAttributeValue(null, "r").orEmpty()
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
                        if (resolved.isNotEmpty()) {
                            rowCells.add(resolved)
                            if (firstRef.isEmpty() && currentRef.isNotEmpty()) firstRef = currentRef
                            if (currentRef.isNotEmpty()) lastRef = currentRef
                        }
                    }
                    "row" -> {
                        if (rowCells.isNotEmpty()) {
                            lines.add(XlsxRowLine(firstRef, lastRef, rowCells.joinToString(" | ")))
                        }
                    }
                }
            }
            event = parser.next()
        }
        return lines
    }

    private fun readZipEntry(file: File, entryName: String): ByteArray? =
        readZipEntriesMatching(file) { it == entryName }[entryName]

    private fun readZipEntriesMatching(
        file: File,
        predicate: (String) -> Boolean,
    ): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.isDirectory && predicate(entry.name)) {
                    zip.getInputStream(entry).use { entryStream ->
                        result[entry.name] = readAllBounded(entryStream, MAX_ZIP_ENTRY_BYTES)
                    }
                }
            }
        }
        return result
    }

    private fun streamToTempFileBounded(
        inputStream: InputStream,
        tempFile: File,
        maxBytes: Long,
    ): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var total = 0L
        FileOutputStream(tempFile).use { out ->
            while (total < maxBytes) {
                val toRead = minOf(buf.size.toLong(), maxBytes - total).toInt()
                val n = inputStream.read(buf, 0, toRead)
                if (n < 0) break
                if (n > 0) {
                    out.write(buf, 0, n)
                    digest.update(buf, 0, n)
                    total += n
                }
            }
            out.flush()
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        return total to sha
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
        private const val MAX_STREAM_BYTES = 48L * 1024L * 1024L // 48 MB temp file cap
        private const val MAX_ZIP_ENTRY_BYTES = 8 * 1024 * 1024 // 8 MB per XML entry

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
