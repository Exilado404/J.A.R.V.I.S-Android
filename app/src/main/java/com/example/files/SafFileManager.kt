package com.example.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.agent.AuditLogger
import com.example.data.local.dao.SafGrantDao
import com.example.data.local.entity.SafGrantEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

data class SafDocumentItem(
    val uri: String,
    val documentId: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String?,
    val lastModified: Long,
)

data class SafOperationOutcome(
    val success: Boolean,
    val message: String,
    val item: SafDocumentItem? = null,
    val sha256: String? = null,
    val duplicateConflict: Boolean = false,
)

interface SafGateway {
    fun hasPersistedPermission(treeUri: Uri, requireWrite: Boolean): Boolean = true
    fun listChildren(treeUri: Uri, folderUri: Uri?): List<SafDocumentItem>
    fun findDocument(treeUri: Uri, targetUri: Uri): SafDocumentItem?
    fun openInputStream(uri: Uri): InputStream?
    fun openOutputStream(uri: Uri, mode: String): OutputStream?
    fun createDirectory(treeUri: Uri, parentUri: Uri?, displayName: String): SafDocumentItem?
    fun createFile(treeUri: Uri, parentUri: Uri?, mimeType: String, displayName: String): SafDocumentItem?
    fun renameDocument(treeUri: Uri, targetUri: Uri, newName: String): SafDocumentItem?
    fun deleteDocument(targetUri: Uri): Boolean
}

class AndroidSafGateway(
    private val context: Context,
) : SafGateway {
    override fun hasPersistedPermission(treeUri: Uri, requireWrite: Boolean): Boolean {
        val permissions = runCatching { context.contentResolver.persistedUriPermissions }
            .getOrNull() ?: return false
        val targetTreeStr = treeUri.toString()
        val match = permissions.firstOrNull { perm ->
            perm.uri == treeUri || perm.uri.toString() == targetTreeStr
        } ?: return false
        return match.isReadPermission && (!requireWrite || match.isWritePermission)
    }

    override fun listChildren(treeUri: Uri, folderUri: Uri?): List<SafDocumentItem> {
        val doc = resolveDocumentFile(treeUri, folderUri) ?: return emptyList()
        return doc.listFiles().map { child -> child.toSafItem() }
            .sortedWith(compareByDescending<SafDocumentItem> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    override fun findDocument(treeUri: Uri, targetUri: Uri): SafDocumentItem? {
        if (!isUriWithinTree(treeUri, targetUri)) return null
        val scopedDoc = resolveTreeScopedDocument(treeUri, targetUri) ?: return null
        if (!scopedDoc.exists()) return null
        return scopedDoc.toSafItem()
    }

    override fun openInputStream(uri: Uri): InputStream? =
        context.contentResolver.openInputStream(uri)

    override fun openOutputStream(uri: Uri, mode: String): OutputStream? =
        context.contentResolver.openOutputStream(uri, mode)

    override fun createDirectory(treeUri: Uri, parentUri: Uri?, displayName: String): SafDocumentItem? {
        val parent = resolveDocumentFile(treeUri, parentUri) ?: return null
        return parent.createDirectory(displayName)?.toSafItem()
    }

    override fun createFile(
        treeUri: Uri,
        parentUri: Uri?,
        mimeType: String,
        displayName: String,
    ): SafDocumentItem? {
        val parent = resolveDocumentFile(treeUri, parentUri) ?: return null
        return parent.createFile(mimeType, displayName)?.toSafItem()
    }

    override fun renameDocument(treeUri: Uri, targetUri: Uri, newName: String): SafDocumentItem? {
        if (!isUriWithinTree(treeUri, targetUri)) return null
        val doc = resolveTreeScopedDocument(treeUri, targetUri) ?: return null
        if (!doc.renameTo(newName)) return null
        return doc.toSafItem()
    }

    override fun deleteDocument(targetUri: Uri): Boolean {
        val doc = DocumentFile.fromSingleUri(context, targetUri) ?: return false
        return doc.delete()
    }

    private fun isUriWithinTree(treeUri: Uri, targetUri: Uri): Boolean {
        if (targetUri == treeUri || targetUri.toString() == treeUri.toString()) return true
        if (treeUri.authority != null && targetUri.authority != null && treeUri.authority != targetUri.authority) {
            return false
        }
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        val rootDocUri = rootDocId?.let { DocumentsContract.buildDocumentUriUsingTree(treeUri, it) }
        if (rootDocUri != null) {
            if (targetUri == rootDocUri) return true
            val isChild = runCatching {
                DocumentsContract.isChildDocument(context.contentResolver, rootDocUri, targetUri)
            }.getOrDefault(false)
            if (isChild) return true
        }
        val targetTreeId = runCatching { DocumentsContract.getTreeDocumentId(targetUri) }.getOrNull()
        val targetDocId = runCatching { DocumentsContract.getDocumentId(targetUri) }.getOrNull()
        if (rootDocId != null && targetTreeId != null && targetTreeId == rootDocId) {
            return true
        }
        if (rootDocId != null && targetDocId != null) {
            return targetDocId == rootDocId || targetDocId.startsWith("$rootDocId/")
        }
        return false
    }

    private fun resolveTreeScopedDocument(treeUri: Uri, targetUri: Uri): DocumentFile? {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        if (targetUri == treeUri || targetUri == root.uri) return root
        val docId = runCatching { DocumentsContract.getDocumentId(targetUri) }.getOrNull()
        if (docId != null) {
            val built = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            return DocumentFile.fromTreeUri(context, built) ?: DocumentFile.fromSingleUri(context, built)
        }
        return DocumentFile.fromTreeUri(context, targetUri) ?: DocumentFile.fromSingleUri(context, targetUri)
    }

    private fun resolveDocumentFile(treeUri: Uri, folderUri: Uri?): DocumentFile? {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return null
        if (folderUri == null || folderUri == treeUri) return root
        if (!isUriWithinTree(treeUri, folderUri)) return null
        val single = resolveTreeScopedDocument(treeUri, folderUri)
        return single?.takeIf { it.exists() && it.isDirectory }
    }

    private fun DocumentFile.toSafItem(): SafDocumentItem {
        val docId = runCatching { DocumentsContract.getDocumentId(uri) }
            .getOrElse { uri.toString() }
        return SafDocumentItem(
            uri = uri.toString(),
            documentId = docId,
            name = name ?: "sem-nome",
            isDirectory = isDirectory,
            sizeBytes = length(),
            mimeType = type,
            lastModified = lastModified(),
        )
    }
}

class SafFileManager(
    private val context: Context,
    private val safGrantDao: SafGrantDao,
    private val auditLogger: AuditLogger,
    private val gateway: SafGateway = AndroidSafGateway(context),
) {
    private val richExtractor = RichDocumentExtractor(context)

    fun observeAuthorizedTrees(): Flow<List<SafGrantEntity>> = safGrantDao.observeAll()

    suspend fun getAuthorizedTreesOnce(): List<SafGrantEntity> = safGrantDao.getAllOnce()

    suspend fun countAuthorizedTrees(): Int = safGrantDao.countAll()

    internal fun findAuthorizedDocument(treeUri: Uri, targetUri: Uri): SafDocumentItem? =
        gateway.findDocument(treeUri, targetUri)

    internal fun openAuthorizedInputStream(uri: Uri) =
        gateway.openInputStream(uri)

    suspend fun registerAuthorizedTree(treeUri: Uri): Result<SafGrantEntity> = withContext(Dispatchers.IO) {
        val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.contentResolver.takePersistableUriPermission(treeUri, rwFlags)
        }.onFailure {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        val permissions = runCatching { context.contentResolver.persistedUriPermissions }.getOrNull().orEmpty()
        val persisted = permissions.firstOrNull { it.uri == treeUri || it.uri.toString() == treeUri.toString() }
        if (persisted == null || !persisted.isReadPermission) {
            return@withContext Result.failure(
                IllegalStateException("O sistema Android não concedeu permissão SAF persistente para esta pasta."),
            )
        }

        val doc = DocumentFile.fromTreeUri(context, treeUri)
        val displayName = doc?.name?.takeIf { it.isNotBlank() }
            ?: runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: treeUri.lastPathSegment
            ?: "Pasta SAF"

        val grant = SafGrantEntity(
            uri = treeUri.toString(),
            displayName = displayName,
            canRead = persisted.isReadPermission,
            canWrite = persisted.isWritePermission,
            grantedAt = System.currentTimeMillis(),
        )
        safGrantDao.upsert(grant)
        auditLogger.recordOperation(
            toolName = "saf_grant_register",
            riskLevel = "LEVEL_1_CONTROLLED_CREATE",
            decision = "ALLOWED",
            targetSummary = displayName,
            outcome = "SAF_TREE_AUTHORIZED",
            verified = true,
            durationMs = 0L,
            details = mapOf("uri" to grant.uri, "canWrite" to grant.canWrite),
        )
        Result.success(grant)
    }

    suspend fun revokeAuthorizedTree(uriString: String) = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(uriString),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        safGrantDao.deleteByUri(uriString)
    }

    suspend fun listFiles(treeUriString: String, folderUriString: String? = null): Result<List<SafDocumentItem>> =
        withContext(Dispatchers.IO) {
            ensureAuthorizedTree(treeUriString)?.let { return@withContext Result.failure(it) }
            val treeUri = Uri.parse(treeUriString)
            val folderUri = folderUriString?.takeIf { it.isNotBlank() }?.let(Uri::parse)
            Result.success(gateway.listChildren(treeUri, folderUri))
        }

    suspend fun readFileText(
        treeUriString: String,
        documentUriString: String,
        maxBytes: Int = 128 * 1024,
    ): Result<String> = withContext(Dispatchers.IO) {
        ensureAuthorizedTree(treeUriString)?.let { return@withContext Result.failure(it) }
        val docUri = Uri.parse(documentUriString)
        val item = gateway.findDocument(Uri.parse(treeUriString), docUri)
            ?: return@withContext Result.failure(IllegalArgumentException("Documento não encontrado na pasta SAF."))
        if (item.isDirectory) {
            return@withContext Result.failure(IllegalArgumentException("O URI informado aponta para uma pasta, não um arquivo."))
        }
        if (RichDocumentExtractor.isRichOrImageDocument(item.name, item.mimeType)) {
            val ext = item.name.substringAfterLast('.', "").lowercase()
            val mime = item.mimeType?.lowercase().orEmpty()
            val extracted = if (RichDocumentExtractor.isImage(ext, mime)) {
                richExtractor.extractFromUri(docUri, item.name, item.mimeType, maxChars = maxBytes)
            } else {
                val input = gateway.openInputStream(docUri)
                    ?: return@withContext Result.failure(IllegalStateException("Não foi possível abrir o documento para leitura."))
                input.use { stream ->
                    richExtractor.extractFromStream(stream, item.name, item.mimeType, maxChars = maxBytes)
                }
            }
            return@withContext extracted.map { content ->
                buildString {
                    append("[Formato: ${content.formatLabel}]")
                    if (content.truncated) append(" [Texto truncado para caber no limite de leitura]")
                    append('\n')
                    append(content.text.ifBlank { "(Nenhum texto extraível encontrado no arquivo.)" })
                }
            }
        }
        val input = gateway.openInputStream(docUri)
            ?: return@withContext Result.failure(IllegalStateException("Não foi possível abrir o documento para leitura."))
        val text = input.use { stream ->
            val buf = ByteArray(minOf(maxBytes, 128 * 1024))
            var total = 0
            val out = java.io.ByteArrayOutputStream()
            while (total < maxBytes) {
                val n = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
            }
            out.toString(Charsets.UTF_8.name())
        }
        Result.success(text)
    }

    suspend fun searchFiles(
        treeUriString: String,
        query: String,
        maxResults: Int = 40,
    ): Result<List<SafDocumentItem>> = withContext(Dispatchers.IO) {
        ensureAuthorizedTree(treeUriString)?.let { return@withContext Result.failure(it) }
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return@withContext listFiles(treeUriString, null)

        val treeUri = Uri.parse(treeUriString)
        val matches = mutableListOf<SafDocumentItem>()
        val queue = ArrayDeque<Uri?>()
        queue.add(null)
        var visitedDirs = 0

        while (queue.isNotEmpty() && matches.size < maxResults && visitedDirs < 64) {
            val currentFolder = queue.removeFirst()
            visitedDirs += 1
            val children = gateway.listChildren(treeUri, currentFolder)
            for (child in children) {
                if (child.name.lowercase().contains(needle)) {
                    matches.add(child)
                    if (matches.size >= maxResults) break
                }
                if (child.isDirectory) {
                    queue.add(Uri.parse(child.uri))
                }
            }
        }
        Result.success(matches)
    }

    suspend fun createDirectory(
        treeUriString: String,
        parentUriString: String?,
        name: String,
        disambiguateOnDuplicate: Boolean = false,
    ): SafOperationOutcome = withContext(Dispatchers.IO) {
        ensureAuthorizedTree(treeUriString, requireWrite = true)?.let {
            return@withContext SafOperationOutcome(false, it.message ?: "Pasta SAF não autorizada para escrita.")
        }
        val cleanName = sanitizeName(name)
        if (cleanName.isBlank()) {
            return@withContext SafOperationOutcome(false, "Nome da pasta inválido.")
        }
        val treeUri = Uri.parse(treeUriString)
        val parentUri = parentUriString?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val existingNames = gateway.listChildren(treeUri, parentUri).map { it.name }.toSet()

        val finalName = if (cleanName in existingNames) {
            if (!disambiguateOnDuplicate) {
                return@withContext SafOperationOutcome(
                    success = false,
                    message = "Já existe um item chamado '$cleanName' nesta pasta.",
                    duplicateConflict = true,
                )
            }
            disambiguateName(cleanName, existingNames)
        } else {
            cleanName
        }

        val created = gateway.createDirectory(treeUri, parentUri, finalName)
            ?: return@withContext SafOperationOutcome(false, "Não foi possível criar a pasta '$finalName'.")

        SafOperationOutcome(true, "Pasta '$finalName' criada e verificada.", item = created)
    }

    suspend fun createFile(
        treeUriString: String,
        parentUriString: String?,
        name: String,
        content: String,
        mimeType: String = "text/plain",
        disambiguateOnDuplicate: Boolean = false,
    ): SafOperationOutcome = withContext(Dispatchers.IO) {
        ensureAuthorizedTree(treeUriString, requireWrite = true)?.let {
            return@withContext SafOperationOutcome(false, it.message ?: "Pasta SAF não autorizada para escrita.")
        }
        val cleanName = sanitizeName(name)
        if (cleanName.isBlank()) {
            return@withContext SafOperationOutcome(false, "Nome do arquivo inválido.")
        }
        val treeUri = Uri.parse(treeUriString)
        val parentUri = parentUriString?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val existingNames = gateway.listChildren(treeUri, parentUri).map { it.name }.toSet()

        val finalName = if (cleanName in existingNames) {
            if (!disambiguateOnDuplicate) {
                return@withContext SafOperationOutcome(
                    success = false,
                    message = "Já existe um arquivo chamado '$cleanName' nesta pasta.",
                    duplicateConflict = true,
                )
            }
            disambiguateName(cleanName, existingNames)
        } else {
            cleanName
        }

        val created = gateway.createFile(treeUri, parentUri, mimeType, finalName)
            ?: return@withContext SafOperationOutcome(false, "Falha ao criar documento '$finalName'.")

        val bytes = content.toByteArray(Charsets.UTF_8)
        val written = gateway.openOutputStream(Uri.parse(created.uri), "wt")?.use { out ->
            out.write(bytes)
            out.flush()
            true
        } ?: false

        if (!written) {
            gateway.deleteDocument(Uri.parse(created.uri))
            return@withContext SafOperationOutcome(false, "Falha ao gravar conteúdo em '$finalName'.")
        }

        val verified = gateway.findDocument(treeUri, Uri.parse(created.uri))
        SafOperationOutcome(
            success = verified != null,
            message = "Arquivo '$finalName' criado (${bytes.size} bytes).",
            item = verified ?: created,
            sha256 = sha256Hex(bytes),
        )
    }

    suspend fun editFile(
        treeUriString: String,
        documentUriString: String,
        content: String,
        append: Boolean = false,
    ): SafOperationOutcome = withContext(Dispatchers.IO) {
        ensureAuthorizedTree(treeUriString, requireWrite = true)?.let {
            return@withContext SafOperationOutcome(false, it.message ?: "Pasta SAF não autorizada para escrita.")
        }
        val treeUri = Uri.parse(treeUriString)
        val docUri = Uri.parse(documentUriString)
        val existing = gateway.findDocument(treeUri, docUri)
            ?: return@withContext SafOperationOutcome(false, "Arquivo não encontrado para edição.")

        val finalText = if (append) {
            val previous = readFileText(treeUriString, documentUriString).getOrDefault("")
            previous + content
        } else {
            content
        }
        val bytes = finalText.toByteArray(Charsets.UTF_8)
        val ok = gateway.openOutputStream(docUri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
            true
        } ?: false

        if (!ok) {
            return@withContext SafOperationOutcome(false, "Não foi possível gravar alterações em '${existing.name}'.")
        }
        val verified = gateway.findDocument(treeUri, docUri)
        SafOperationOutcome(
            success = verified != null,
            message = "Arquivo '${existing.name}' atualizado (${bytes.size} bytes).",
            item = verified ?: existing,
            sha256 = sha256Hex(bytes),
        )
    }

    suspend fun renameFile(
        treeUriString: String,
        parentUriString: String?,
        documentUriString: String,
        newName: String,
    ): SafOperationOutcome = withContext(Dispatchers.IO) {
        ensureAuthorizedTree(treeUriString, requireWrite = true)?.let {
            return@withContext SafOperationOutcome(false, it.message ?: "Pasta SAF não autorizada para escrita.")
        }
        val cleanName = sanitizeName(newName)
        if (cleanName.isBlank()) {
            return@withContext SafOperationOutcome(false, "Novo nome inválido.")
        }
        val treeUri = Uri.parse(treeUriString)
        val parentUri = parentUriString?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val siblings = gateway.listChildren(treeUri, parentUri)
        if (siblings.any { it.name == cleanName && it.uri != documentUriString }) {
            return@withContext SafOperationOutcome(
                success = false,
                message = "Já existe um item chamado '$cleanName' no mesmo diretório.",
                duplicateConflict = true,
            )
        }
        val renamed = gateway.renameDocument(treeUri, Uri.parse(documentUriString), cleanName)
            ?: return@withContext SafOperationOutcome(false, "Falha ao renomear documento para '$cleanName'.")

        SafOperationOutcome(true, "Renomeado para '${renamed.name}'.", item = renamed)
    }

    suspend fun copyFile(
        treeUriString: String,
        sourceDocUriString: String,
        destParentUriString: String?,
        newName: String? = null,
        disambiguateOnDuplicate: Boolean = true,
    ): SafOperationOutcome = withContext(Dispatchers.IO) {
        ensureAuthorizedTree(treeUriString, requireWrite = true)?.let {
            return@withContext SafOperationOutcome(false, it.message ?: "Pasta SAF não autorizada para escrita.")
        }
        val treeUri = Uri.parse(treeUriString)
        val sourceUri = Uri.parse(sourceDocUriString)
        val sourceItem = gateway.findDocument(treeUri, sourceUri)
            ?: return@withContext SafOperationOutcome(false, "Arquivo de origem não encontrado.")
        if (sourceItem.isDirectory) {
            return@withContext SafOperationOutcome(false, "Cópia direta suportada apenas para arquivos individuais.")
        }

        val destParentUri = destParentUriString?.takeIf { it.isNotBlank() }?.let(Uri::parse)
        val desiredName = sanitizeName(newName ?: sourceItem.name)
        val existingNames = gateway.listChildren(treeUri, destParentUri).map { it.name }.toSet()
        val targetName = if (desiredName in existingNames) {
            if (!disambiguateOnDuplicate) {
                return@withContext SafOperationOutcome(
                    success = false,
                    message = "Já existe '$desiredName' no destino.",
                    duplicateConflict = true,
                )
            }
            disambiguateName(desiredName, existingNames)
        } else {
            desiredName
        }

        val createdDest = gateway.createFile(
            treeUri = treeUri,
            parentUri = destParentUri,
            mimeType = sourceItem.mimeType ?: "application/octet-stream",
            displayName = targetName,
        ) ?: return@withContext SafOperationOutcome(false, "Falha ao criar arquivo de destino '$targetName'.")

        val destUri = Uri.parse(createdDest.uri)
        val sourceSha = streamCopyAndHash(sourceUri, destUri)
        if (sourceSha == null) {
            gateway.deleteDocument(destUri)
            return@withContext SafOperationOutcome(false, "Erro ao copiar fluxo de bytes para '$targetName'.")
        }

        val destSha = computeStreamSha256(destUri)
        if (destSha == null || destSha != sourceSha) {
            gateway.deleteDocument(destUri)
            auditLogger.recordOperation(
                toolName = "saf_copy_verify",
                riskLevel = "LEVEL_2_CONTROLLED_WRITE",
                decision = "ABORTED_INTEGRITY",
                targetSummary = targetName,
                outcome = "SHA256_MISMATCH_ROLLBACK",
                verified = false,
                durationMs = 0L,
                details = mapOf(
                    "sourceSha256" to sourceSha,
                    "destSha256" to (destSha ?: "null"),
                ),
            )
            return@withContext SafOperationOutcome(
                success = false,
                message = "Falha na verificação SHA-256 após cópia (destino removido; origem preservada).",
            )
        }

        val verified = gateway.findDocument(treeUri, destUri) ?: createdDest
        SafOperationOutcome(
            success = true,
            message = "Arquivo copiado para '$targetName' com integridade SHA-256 verificada.",
            item = verified,
            sha256 = destSha,
        )
    }

    /**
     * Move um arquivo via cópia + verificação SHA-256 antes de excluir a origem.
     * Nunca remove a origem se a cópia ou a checagem de hash falhar.
     */
    suspend fun moveFile(
        treeUriString: String,
        sourceDocUriString: String,
        destParentUriString: String?,
        newName: String? = null,
    ): SafOperationOutcome = withContext(Dispatchers.IO) {
        val copyResult = copyFile(
            treeUriString = treeUriString,
            sourceDocUriString = sourceDocUriString,
            destParentUriString = destParentUriString,
            newName = newName,
            disambiguateOnDuplicate = true,
        )
        if (!copyResult.success || copyResult.sha256 == null) {
            return@withContext copyResult.copy(
                success = false,
                message = "Movimentação abortada antes de remover origem: ${copyResult.message}",
            )
        }
        val deletedOrigin = gateway.deleteDocument(Uri.parse(sourceDocUriString))
        if (!deletedOrigin) {
            return@withContext SafOperationOutcome(
                success = false,
                message = "Cópia verificada em '${copyResult.item?.name}', mas não foi possível remover o arquivo original.",
                item = copyResult.item,
                sha256 = copyResult.sha256,
            )
        }
        SafOperationOutcome(
            success = true,
            message = "Arquivo movido para '${copyResult.item?.name}' com SHA-256 verificado.",
            item = copyResult.item,
            sha256 = copyResult.sha256,
        )
    }

    suspend fun deleteFile(
        treeUriString: String,
        documentUriString: String,
    ): SafOperationOutcome = withContext(Dispatchers.IO) {
        ensureAuthorizedTree(treeUriString, requireWrite = true)?.let {
            return@withContext SafOperationOutcome(false, it.message ?: "Pasta SAF não autorizada para escrita.")
        }
        val treeUri = Uri.parse(treeUriString)
        val docUri = Uri.parse(documentUriString)
        val existing = gateway.findDocument(treeUri, docUri)
            ?: return@withContext SafOperationOutcome(false, "Documento não pertence à pasta autorizada ou já foi removido.")
        val deleted = gateway.deleteDocument(docUri)
        val stillExists = gateway.findDocument(treeUri, docUri) != null
        if (!deleted || stillExists) {
            SafOperationOutcome(false, "Falha ao excluir '${existing.name}'.")
        } else {
            SafOperationOutcome(true, "Item '${existing.name}' excluído com verificação.", item = existing)
        }
    }

    internal suspend fun ensureAuthorizedTree(
        treeUriString: String,
        requireWrite: Boolean = false,
    ): IllegalAccessException? {
        if (treeUriString.isBlank()) {
            return IllegalAccessException("Nenhuma pasta SAF autorizada informada.")
        }
        val grants = safGrantDao.getAllOnce()
        val grant = grants.firstOrNull { it.uri == treeUriString && it.canRead }
            ?: return IllegalAccessException("Acesso negado: a pasta '$treeUriString' não foi autorizada pelo usuário via SAF.")
        if (requireWrite && !grant.canWrite) {
            return IllegalAccessException("Acesso negado: a pasta '$treeUriString' foi autorizada apenas para leitura.")
        }
        val treeUri = Uri.parse(treeUriString)
        if (!gateway.hasPersistedPermission(treeUri, requireWrite)) {
            return IllegalAccessException("Permissão SAF persistente revogada pelo Android para '$treeUriString'.")
        }
        return null
    }

    private fun streamCopyAndHash(sourceUri: Uri, destUri: Uri): String? = runCatching {
        val input = gateway.openInputStream(sourceUri) ?: return@runCatching null
        val output = gateway.openOutputStream(destUri, "wt") ?: run {
            input.close()
            return@runCatching null
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        input.use { inStream ->
            output.use { outStream ->
                while (true) {
                    val n = inStream.read(buffer)
                    if (n < 0) break
                    if (n > 0) {
                        outStream.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                    }
                }
                outStream.flush()
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private fun computeStreamSha256(uri: Uri): String? = runCatching {
        val input = gateway.openInputStream(uri) ?: return@runCatching null
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        input.use { stream ->
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                if (n > 0) digest.update(buffer, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    internal fun sanitizeName(raw: String): String =
        raw.trim().replace(Regex("[/\\\\:*?\"<>|\\x00]"), "_")

    internal fun disambiguateName(original: String, existing: Set<String>): String {
        if (original !in existing) return original
        val dotIdx = original.lastIndexOf('.')
        val base = if (dotIdx > 0) original.substring(0, dotIdx) else original
        val ext = if (dotIdx > 0) original.substring(dotIdx) else ""
        var counter = 1
        while (counter < 10_000) {
            val candidate = "$base ($counter)$ext"
            if (candidate !in existing) return candidate
            counter += 1
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
