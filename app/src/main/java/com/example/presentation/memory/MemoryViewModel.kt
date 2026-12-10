package com.example.presentation.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agent.MemoryManager
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryEntity
import com.example.data.local.entity.MemoryHistoryEntity
import com.example.data.local.entity.MemoryScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MemoryUiState(
    val memories: List<MemoryEntity> = emptyList(),
    val searchQuery: String = "",
    val selectedCategory: MemoryCategory? = null,
    val selectedScope: MemoryScope? = null,
    val historyForSelected: List<MemoryHistoryEntity> = emptyList(),
    val historyTargetTitle: String? = null,
    val conflictCount: Int = 0,
    val compactionMessage: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class MemoryViewModel(
    private val memoryManager: MemoryManager,
) : ViewModel() {

    private val searchQuery = MutableStateFlow("")
    private val selectedCategory = MutableStateFlow<MemoryCategory?>(null)
    private val selectedScope = MutableStateFlow<MemoryScope?>(null)
    private val historyMemoryId = MutableStateFlow<Long?>(null)
    private val historyTitle = MutableStateFlow<String?>(null)
    private val compactionMessage = MutableStateFlow<String?>(null)

    private val queriedMemories = searchQuery.flatMapLatest { query ->
        memoryManager.observeMemories(query)
    }

    private val selectedHistoryFlow = historyMemoryId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else memoryManager.observeHistory(id)
    }

    val uiState: StateFlow<MemoryUiState> = combine(
        combine(queriedMemories, searchQuery, selectedCategory, selectedScope) { items, query, cat, scope ->
            FilterBundle(items, query, cat, scope)
        },
        selectedHistoryFlow,
        historyTitle,
        memoryManager.observeConflicts(),
        compactionMessage,
    ) { bundle, history, histTitle, conflicts, compactMsg ->
        val filtered = bundle.items.filter { item ->
            (bundle.category == null || item.category == bundle.category) &&
                (bundle.scope == null || item.scope == bundle.scope)
        }
        MemoryUiState(
            memories = filtered,
            searchQuery = bundle.query,
            selectedCategory = bundle.category,
            selectedScope = bundle.scope,
            historyForSelected = history,
            historyTargetTitle = histTitle,
            conflictCount = conflicts.size,
            compactionMessage = compactMsg,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MemoryUiState(),
    )

    fun setSearchQuery(query: String) {
        searchQuery.value = query
    }

    fun setCategoryFilter(category: MemoryCategory?) {
        selectedCategory.value = category
    }

    fun setScopeFilter(scope: MemoryScope?) {
        selectedScope.value = scope
    }

    fun openHistory(memory: MemoryEntity) {
        historyMemoryId.value = memory.id
        historyTitle.value = memory.title
    }

    fun closeHistory() {
        historyMemoryId.value = null
        historyTitle.value = null
    }

    fun compactSummaries() {
        viewModelScope.launch {
            val report = memoryManager.compactSimilarMemories(MemoryScope.LOCAL_ONLY)
            compactionMessage.value = if (report.consolidatedCount > 0) {
                "Compactação segura: ${report.consolidatedCount} resumos consolidados; versões anteriores preservadas no histórico."
            } else {
                "Nenhum bloco repetido de resumos para compactar."
            }
        }
    }

    fun dismissCompactionMessage() {
        compactionMessage.value = null
    }

    fun createMemory(
        category: MemoryCategory,
        title: String,
        content: String,
        scope: MemoryScope,
        tags: String,
        importance: Int,
    ) {
        if (title.isBlank() || content.isBlank()) return
        viewModelScope.launch {
            memoryManager.createMemory(category, title, content, scope, tags, importance)
        }
    }

    fun updateMemory(
        id: Long,
        category: MemoryCategory,
        title: String,
        content: String,
        scope: MemoryScope,
        tags: String,
        importance: Int,
    ) {
        if (title.isBlank() || content.isBlank()) return
        viewModelScope.launch {
            memoryManager.updateMemory(id, category, title, content, scope, tags, importance)
        }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch {
            memoryManager.deleteMemory(id)
        }
    }

    private data class FilterBundle(
        val items: List<MemoryEntity>,
        val query: String,
        val category: MemoryCategory?,
        val scope: MemoryScope?,
    )
}
