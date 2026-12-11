package com.example.presentation.files

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.entity.DocumentSourceEntity
import com.example.data.local.entity.SafGrantEntity
import com.example.files.DocumentIndexRepository
import com.example.files.DocumentSearchHit
import com.example.files.SafDocumentItem
import com.example.files.SafFileManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class FolderBreadcrumb(
    val uri: String?,
    val label: String,
)

data class FilesUiState(
    val authorizedTrees: List<SafGrantEntity> = emptyList(),
    val activeTree: SafGrantEntity? = null,
    val breadcrumbs: List<FolderBreadcrumb> = emptyList(),
    val items: List<SafDocumentItem> = emptyList(),
    val searchQuery: String = "",
    val indexedSources: Map<String, DocumentSourceEntity> = emptyMap(),
    val docIndexQuery: String = "",
    val docSearchHits: List<DocumentSearchHit> = emptyList(),
    val previewFileTitle: String? = null,
    val previewFileContent: String? = null,
    val statusMessage: String? = null,
    val duplicatePromptName: String? = null,
    val isBusy: Boolean = false,
)

class FilesViewModel(
    private val safFileManager: SafFileManager,
    private val documentIndexRepository: DocumentIndexRepository? = null,
) : ViewModel() {

    private val selectedTreeUri = MutableStateFlow<String?>(null)
    private val breadcrumbsFlow = MutableStateFlow<List<FolderBreadcrumb>>(emptyList())
    private val itemsFlow = MutableStateFlow<List<SafDocumentItem>>(emptyList())
    private val searchQueryFlow = MutableStateFlow("")
    private val docIndexQueryFlow = MutableStateFlow("")
    private val docSearchHitsFlow = MutableStateFlow<List<DocumentSearchHit>>(emptyList())
    private val previewTitleFlow = MutableStateFlow<String?>(null)
    private val previewContentFlow = MutableStateFlow<String?>(null)
    private val statusMessageFlow = MutableStateFlow<String?>(null)
    private val duplicatePromptFlow = MutableStateFlow<String?>(null)
    private val busyFlow = MutableStateFlow(false)

    private val baseFlow = combine(
        safFileManager.observeAuthorizedTrees(),
        selectedTreeUri,
        breadcrumbsFlow,
        itemsFlow,
        searchQueryFlow,
    ) { trees, selUri, crumbs, items, query ->
        val active = trees.firstOrNull { it.uri == selUri } ?: trees.firstOrNull()
        FilesPartial(trees, active, crumbs, items, query)
    }

    private val indexFlow = combine(
        documentIndexRepository?.observeIndexedSources() ?: flowOf(emptyList()),
        docIndexQueryFlow,
        docSearchHitsFlow,
    ) { sources, docQuery, hits ->
        Triple(sources.associateBy { it.documentUri }, docQuery, hits)
    }

    val uiState: StateFlow<FilesUiState> = combine(
        baseFlow,
        indexFlow,
        previewTitleFlow,
        previewContentFlow,
        combine(statusMessageFlow, duplicatePromptFlow, busyFlow, ::Triple),
    ) { partial, (indexedMap, docQuery, docHits), prevTitle, prevBody, (status, dupName, busy) ->
        FilesUiState(
            authorizedTrees = partial.trees,
            activeTree = partial.active,
            breadcrumbs = partial.crumbs,
            items = partial.items,
            searchQuery = partial.query,
            indexedSources = indexedMap,
            docIndexQuery = docQuery,
            docSearchHits = docHits,
            previewFileTitle = prevTitle,
            previewFileContent = prevBody,
            statusMessage = status,
            duplicatePromptName = dupName,
            isBusy = busy,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = FilesUiState(),
    )

    fun authorizeTree(uri: Uri) {
        viewModelScope.launch {
            busyFlow.value = true
            safFileManager.registerAuthorizedTree(uri)
                .onSuccess { grant ->
                    selectedTreeUri.value = grant.uri
                    breadcrumbsFlow.value = listOf(FolderBreadcrumb(null, grant.displayName))
                    statusMessageFlow.value = "Pasta '${grant.displayName}' autorizada via SAF."
                    loadCurrentFolder(grant.uri, null)
                }
                .onFailure {
                    statusMessageFlow.value = "Falha ao autorizar pasta: ${it.message}"
                }
            busyFlow.value = false
        }
    }

    fun revokeTree(uriString: String) {
        viewModelScope.launch {
            safFileManager.revokeAuthorizedTree(uriString)
            if (selectedTreeUri.value == uriString) {
                selectedTreeUri.value = null
                breadcrumbsFlow.value = emptyList()
                itemsFlow.value = emptyList()
            }
            statusMessageFlow.value = "Permissão da pasta revogada no app."
        }
    }

    fun selectTree(grant: SafGrantEntity) {
        selectedTreeUri.value = grant.uri
        breadcrumbsFlow.value = listOf(FolderBreadcrumb(null, grant.displayName))
        searchQueryFlow.value = ""
        refreshCurrentFolder()
    }

    fun openFolder(folder: SafDocumentItem) {
        if (!folder.isDirectory) return
        val tree = uiState.value.activeTree ?: return
        breadcrumbsFlow.value = breadcrumbsFlow.value + FolderBreadcrumb(folder.uri, folder.name)
        loadCurrentFolder(tree.uri, folder.uri)
    }

    fun navigateToBreadcrumb(index: Int) {
        val tree = uiState.value.activeTree ?: return
        val current = breadcrumbsFlow.value
        if (index !in current.indices) return
        val trimmed = current.take(index + 1)
        breadcrumbsFlow.value = trimmed
        loadCurrentFolder(tree.uri, trimmed.lastOrNull()?.uri)
    }

    fun refreshCurrentFolder() {
        val tree = uiState.value.activeTree ?: return
        val currentFolder = breadcrumbsFlow.value.lastOrNull()?.uri
        loadCurrentFolder(tree.uri, currentFolder)
    }

    private fun loadCurrentFolder(treeUri: String, folderUri: String?) {
        viewModelScope.launch {
            busyFlow.value = true
            val q = searchQueryFlow.value.trim()
            val result = if (q.isNotBlank()) {
                safFileManager.searchFiles(treeUri, q)
            } else {
                safFileManager.listFiles(treeUri, folderUri)
            }
            result.onSuccess { itemsFlow.value = it }
                .onFailure { statusMessageFlow.value = it.message }
            busyFlow.value = false
        }
    }

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
        refreshCurrentFolder()
    }

    fun indexDocument(item: SafDocumentItem) {
        val repo = documentIndexRepository ?: return
        val tree = uiState.value.activeTree ?: return
        if (item.isDirectory) return
        viewModelScope.launch {
            busyFlow.value = true
            repo.indexSafDocument(tree.uri, item.uri, forceReindex = true)
                .onSuccess { src ->
                    statusMessageFlow.value = "'${src.displayName}' indexado localmente (${src.totalChunks} trechos, ${src.formatLabel})."
                    val q = docIndexQueryFlow.value.trim()
                    if (q.isNotBlank()) {
                        docSearchHitsFlow.value = repo.searchDocuments(q)
                    }
                }
                .onFailure { err ->
                    statusMessageFlow.value = "Falha ao indexar '${item.name}': ${err.message}"
                }
            busyFlow.value = false
        }
    }

    fun searchIndexedDocuments(query: String) {
        docIndexQueryFlow.value = query
        val repo = documentIndexRepository ?: return
        viewModelScope.launch {
            val trimmed = query.trim()
            docSearchHitsFlow.value = if (trimmed.isBlank()) {
                emptyList()
            } else {
                repo.searchDocuments(trimmed, limit = 12)
            }
        }
    }

    fun readPreview(item: SafDocumentItem) {
        val tree = uiState.value.activeTree ?: return
        viewModelScope.launch {
            safFileManager.readFileText(tree.uri, item.uri)
                .onSuccess { text ->
                    previewTitleFlow.value = item.name
                    previewContentFlow.value = text
                }
                .onFailure {
                    statusMessageFlow.value = it.message ?: "Erro ao ler arquivo."
                }
        }
    }

    fun dismissPreview() {
        previewTitleFlow.value = null
        previewContentFlow.value = null
    }

    fun createDirectory(name: String, disambiguateOnDuplicate: Boolean = false) {
        val tree = uiState.value.activeTree ?: return
        val parentUri = breadcrumbsFlow.value.lastOrNull()?.uri
        viewModelScope.launch {
            val out = safFileManager.createDirectory(tree.uri, parentUri, name, disambiguateOnDuplicate)
            statusMessageFlow.value = out.message
            if (out.duplicateConflict) {
                duplicatePromptFlow.value = name
            } else {
                duplicatePromptFlow.value = null
                refreshCurrentFolder()
            }
        }
    }

    fun createFile(name: String, content: String, disambiguateOnDuplicate: Boolean = false) {
        val tree = uiState.value.activeTree ?: return
        val parentUri = breadcrumbsFlow.value.lastOrNull()?.uri
        viewModelScope.launch {
            val out = safFileManager.createFile(tree.uri, parentUri, name, content, "text/plain", disambiguateOnDuplicate)
            statusMessageFlow.value = out.message
            if (out.duplicateConflict) {
                duplicatePromptFlow.value = name
            } else {
                duplicatePromptFlow.value = null
                refreshCurrentFolder()
            }
        }
    }

    fun renameItem(item: SafDocumentItem, newName: String) {
        val tree = uiState.value.activeTree ?: return
        val parentUri = breadcrumbsFlow.value.lastOrNull()?.uri
        viewModelScope.launch {
            val out = safFileManager.renameFile(tree.uri, parentUri, item.uri, newName)
            statusMessageFlow.value = out.message
            refreshCurrentFolder()
        }
    }

    fun duplicateCopyItem(item: SafDocumentItem) {
        val tree = uiState.value.activeTree ?: return
        val parentUri = breadcrumbsFlow.value.lastOrNull()?.uri
        viewModelScope.launch {
            val out = safFileManager.copyFile(tree.uri, item.uri, parentUri, null, disambiguateOnDuplicate = true)
            statusMessageFlow.value = out.message
            refreshCurrentFolder()
        }
    }

    fun deleteItem(item: SafDocumentItem) {
        val tree = uiState.value.activeTree ?: return
        viewModelScope.launch {
            val out = safFileManager.deleteFile(tree.uri, item.uri)
            if (out.success) {
                documentIndexRepository?.removeDocumentIndex(item.uri)
            }
            statusMessageFlow.value = out.message
            refreshCurrentFolder()
        }
    }

    fun dismissDuplicatePrompt() {
        duplicatePromptFlow.value = null
    }

    fun dismissStatus() {
        statusMessageFlow.value = null
    }

    private data class FilesPartial(
        val trees: List<SafGrantEntity>,
        val active: SafGrantEntity?,
        val crumbs: List<FolderBreadcrumb>,
        val items: List<SafDocumentItem>,
        val query: String,
    )
}
