package com.example.agent

import com.example.data.local.dao.TaskWithSteps
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryEntity
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.SyncState
import com.example.data.repository.MemoryRepository
import kotlinx.coroutines.flow.Flow

class MemoryManager(
    private val repository: MemoryRepository,
) {
    fun observeMemories(query: String): Flow<List<MemoryEntity>> =
        if (query.isBlank()) repository.observeAll() else repository.search(query)

    fun observeContextEligibleMemories(): Flow<List<MemoryEntity>> =
        repository.observeContextEligible()

    suspend fun getContextEligibleOnce(limit: Int = 16): List<MemoryEntity> =
        repository.getContextEligibleOnce(limit)

    suspend fun searchOnce(query: String, limit: Int = 20): List<MemoryEntity> =
        repository.searchOnce(query, limit)

    suspend fun getById(id: Long): MemoryEntity? = repository.getById(id)

    suspend fun createMemory(
        category: MemoryCategory,
        title: String,
        content: String,
        scope: MemoryScope,
        tags: String,
        importance: Int = 3,
        source: String = "manual",
    ): Long = repository.createMemory(
        category = category,
        title = title,
        content = content,
        scope = scope,
        tags = tags,
        importance = importance,
        source = source,
    )

    suspend fun updateMemory(
        id: Long,
        category: MemoryCategory,
        title: String,
        content: String,
        scope: MemoryScope,
        tags: String,
        importance: Int,
    ) {
        repository.updateMemory(
            id = id,
            category = category,
            title = title,
            content = content,
            scope = scope,
            tags = tags,
            importance = importance,
        )
    }

    fun observeHistory(memoryId: Long) = repository.observeHistory(memoryId)

    fun observeConflicts() = repository.observeConflicts()

    suspend fun compactSimilarMemories(scope: MemoryScope = MemoryScope.LOCAL_ONLY) =
        repository.compactSimilarMemories(scope)

    suspend fun resolveConflictKeepLocal(globalId: String) {
        repository.resolveConflictKeepLocal(globalId)
    }

    suspend fun resolveConflictAcceptRemote(globalId: String) {
        repository.resolveConflictAcceptRemote(globalId)
    }

    suspend fun updateSyncState(id: Long, targetState: SyncState) {
        repository.updateSyncState(id, targetState)
    }

    suspend fun deleteMemory(id: Long) {
        repository.deleteMemory(id)
    }
}
