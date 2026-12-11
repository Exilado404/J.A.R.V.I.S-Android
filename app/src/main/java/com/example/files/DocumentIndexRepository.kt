package com.example.files

import android.content.Context
import android.net.Uri
import com.example.data.local.dao.DocumentIndexDao
import com.example.data.local.entity.DocumentChunkEntity
import com.example.data.local.entity.DocumentSourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.Locale

data class DocumentSearchHit(
    val documentUri: String,
    val documentName: String,
    val citationLabel: String,
    val chunkIndex: Int,
    val snippet: String,
)

data class DocumentComparisonReport(
    val documentAName: String,
    val documentBName: String,
    val totalChunksA: Int,
    val totalChunksB: Int,
    val topic: String?,
    val summaryText: String,
)

class DocumentIndexRepository(
    private val context: Context,
    private val documentIndexDao: DocumentIndexDao,
    private val safFileManager: SafFileManager,
    private val extractor: RichDocumentExtractor = RichDocumentExtractor(context),
) {
    fun observeIndexedSources(): Flow<List<DocumentSourceEntity>> = documentIndexDao.observeSources()

    suspend fun getIndexedSourcesOnce(): List<DocumentSourceEntity> = documentIndexDao.getSourcesOnce()

    suspend fun countSources(): Int = documentIndexDao.countSources()

    suspend fun countChunks(): Int = documentIndexDao.countChunks()

    suspend fun indexSafDocument(
        treeUriString: String,
        documentUriString: String,
        forceReindex: Boolean = false,
    ): Result<DocumentSourceEntity> = withContext(Dispatchers.IO) {
        safFileManager.ensureAuthorizedTree(treeUriString, requireWrite = false)?.let {
            return@withContext Result.failure(it)
        }
        val treeUri = Uri.parse(treeUriString)
        val docUri = Uri.parse(documentUriString)
        val docItem = safFileManager.findAuthorizedDocument(treeUri, docUri)
            ?: return@withContext Result.failure(IllegalArgumentException("Documento não encontrado na pasta SAF autorizada."))
        if (docItem.isDirectory) {
            return@withContext Result.failure(IllegalArgumentException("Selecione um arquivo, não uma pasta."))
        }

        val extractionRes = extractThroughSafGateway(docUri, docItem)
        val extraction = extractionRes.getOrElse { return@withContext Result.failure(it) }

        val existing = documentIndexDao.getSource(documentUriString)
        if (!forceReindex &&
            existing != null &&
            existing.contentSha256.isNotBlank() &&
            existing.contentSha256 == extraction.contentSha256 &&
            existing.totalChunks == extraction.chunks.size
        ) {
            return@withContext Result.success(existing)
        }

        val now = System.currentTimeMillis()
        val sourceEntity = DocumentSourceEntity(
            documentUri = documentUriString,
            treeUri = treeUriString,
            displayName = docItem.name,
            formatLabel = extraction.formatLabel,
            sizeBytes = maxOf(docItem.sizeBytes, extraction.sizeBytes),
            contentSha256 = extraction.contentSha256,
            totalChunks = extraction.chunks.size,
            ocrApplied = extraction.ocrApplied,
            indexedAt = existing?.indexedAt ?: now,
            updatedAt = now,
        )
        val chunkEntities = extraction.chunks.mapIndexed { idx, chunk ->
            DocumentChunkEntity(
                documentUri = documentUriString,
                documentName = docItem.name,
                chunkIndex = idx + 1,
                citationLabel = chunk.citationLabel,
                content = chunk.text,
                createdAt = now,
            )
        }
        documentIndexDao.replaceDocumentIndex(sourceEntity, chunkEntities)
        Result.success(sourceEntity)
    }

    suspend fun searchDocuments(
        query: String,
        documentUri: String? = null,
        limit: Int = 15,
    ): List<DocumentSearchHit> = withContext(Dispatchers.IO) {
        val ftsQuery = buildSafeFtsQuery(query)
        if (ftsQuery.isEmpty()) return@withContext emptyList()
        val hits = if (documentUri.isNullOrBlank()) {
            documentIndexDao.searchChunksFts(ftsQuery, limit.coerceIn(1, 50))
        } else {
            documentIndexDao.searchChunksFtsInDocument(documentUri, ftsQuery, limit.coerceIn(1, 50))
        }
        hits.map { chunk ->
            DocumentSearchHit(
                documentUri = chunk.documentUri,
                documentName = chunk.documentName,
                citationLabel = chunk.citationLabel,
                chunkIndex = chunk.chunkIndex,
                snippet = chunk.content.take(500),
            )
        }
    }

    suspend fun summarizeDocumentStructure(
        documentUri: String,
        maxChunks: Int = 12,
    ): Result<Pair<DocumentSourceEntity, List<DocumentChunkEntity>>> = withContext(Dispatchers.IO) {
        val source = documentIndexDao.getSource(documentUri)
            ?: return@withContext Result.failure(IllegalArgumentException("Documento ainda não indexado: $documentUri"))
        val chunks = documentIndexDao.getChunksForDocument(documentUri).take(maxChunks.coerceIn(1, 40))
        Result.success(source to chunks)
    }

    suspend fun compareDocuments(
        documentUriA: String,
        documentUriB: String,
        topic: String? = null,
    ): Result<DocumentComparisonReport> = withContext(Dispatchers.IO) {
        val srcA = documentIndexDao.getSource(documentUriA)
            ?: return@withContext Result.failure(IllegalArgumentException("Documento A não indexado."))
        val srcB = documentIndexDao.getSource(documentUriB)
            ?: return@withContext Result.failure(IllegalArgumentException("Documento B não indexado."))

        val cleanTopic = topic?.trim().orEmpty()
        val chunksA = if (cleanTopic.isNotEmpty()) {
            val hits = searchDocuments(cleanTopic, documentUriA, 8)
            if (hits.isNotEmpty()) hits.map { "[${it.citationLabel}] ${it.snippet}" }
            else documentIndexDao.getChunksForDocument(documentUriA).take(5).map { "[${it.citationLabel}] ${it.content.take(400)}" }
        } else {
            documentIndexDao.getChunksForDocument(documentUriA).take(6).map { "[${it.citationLabel}] ${it.content.take(400)}" }
        }

        val chunksB = if (cleanTopic.isNotEmpty()) {
            val hits = searchDocuments(cleanTopic, documentUriB, 8)
            if (hits.isNotEmpty()) hits.map { "[${it.citationLabel}] ${it.snippet}" }
            else documentIndexDao.getChunksForDocument(documentUriB).take(5).map { "[${it.citationLabel}] ${it.content.take(400)}" }
        } else {
            documentIndexDao.getChunksForDocument(documentUriB).take(6).map { "[${it.citationLabel}] ${it.content.take(400)}" }
        }

        val tokensA = chunksA.joinToString(" ").lowercase(Locale.ROOT).split(Regex("\\W+")).filter { it.length >= 4 }.toSet()
        val tokensB = chunksB.joinToString(" ").lowercase(Locale.ROOT).split(Regex("\\W+")).filter { it.length >= 4 }.toSet()
        val commonTerms = tokensA.intersect(tokensB).take(12).sorted()

        val reportText = buildString {
            appendLine("Comparação entre '${srcA.displayName}' (${srcA.formatLabel}, ${srcA.totalChunks} trechos) e '${srcB.displayName}' (${srcB.formatLabel}, ${srcB.totalChunks} trechos):")
            if (cleanTopic.isNotEmpty()) appendLine("Tópico focal: $cleanTopic")
            if (commonTerms.isNotEmpty()) appendLine("Termos em comum: ${commonTerms.joinToString(", ")}")
            appendLine("\nTrechos de '${srcA.displayName}':")
            chunksA.forEach { appendLine("- $it") }
            appendLine("\nTrechos de '${srcB.displayName}':")
            chunksB.forEach { appendLine("- $it") }
        }
        Result.success(
            DocumentComparisonReport(
                documentAName = srcA.displayName,
                documentBName = srcB.displayName,
                totalChunksA = srcA.totalChunks,
                totalChunksB = srcB.totalChunks,
                topic = cleanTopic.ifBlank { null },
                summaryText = reportText.trim(),
            ),
        )
    }

    suspend fun removeDocumentIndex(documentUri: String) {
        documentIndexDao.deleteSource(documentUri)
    }

    private suspend fun extractThroughSafGateway(
        docUri: Uri,
        item: SafDocumentItem,
    ): Result<StructuredDocumentExtraction> {
        val ext = item.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = item.mimeType?.lowercase(Locale.ROOT).orEmpty()
        if (RichDocumentExtractor.isImage(ext, mime)) {
            return extractor.extractStructuredFromUri(docUri, item.name, item.mimeType)
        }
        val stream = safFileManager.openAuthorizedInputStream(docUri)
            ?: return Result.failure(IllegalStateException("Não foi possível abrir fluxo de leitura para '${item.name}'."))
        return stream.use { s ->
            extractor.extractStructuredFromStream(s, item.name, item.mimeType)
        }
    }

    private fun buildSafeFtsQuery(raw: String): String {
        val tokens = raw.trim()
            .split(Regex("\\s+"))
            .map { token -> token.filter { it.isLetterOrDigit() || it == '_' } }
            .filter { it.isNotEmpty() }
        return tokens.joinToString(" ") { "$it*" }
    }
}
