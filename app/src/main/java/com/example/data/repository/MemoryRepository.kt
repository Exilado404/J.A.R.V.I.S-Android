package com.example.data.repository

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.example.data.local.dao.MemoryConflictDao
import com.example.data.local.dao.MemoryDao
import com.example.data.local.dao.MemoryHistoryDao
import com.example.data.local.dao.SyncTombstoneDao
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryConflictEntity
import com.example.data.local.entity.MemoryEntity
import com.example.data.local.entity.MemoryHistoryEntity
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.SyncState
import com.example.data.local.entity.SyncTombstoneEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

data class MemoryCompactionReport(
    val consolidatedCount: Int,
    val preservedHistoryEntries: Int,
    val summaryMemoryId: Long?,
)

class MemoryRepository(
    private val memoryDao: MemoryDao,
    private val memoryHistoryDao: MemoryHistoryDao? = null,
    private val memoryConflictDao: MemoryConflictDao? = null,
    private val syncTombstoneDao: SyncTombstoneDao? = null,
    private val database: RoomDatabase? = null,
) {
    fun observeAll(): Flow<List<MemoryEntity>> = memoryDao.observeAll()

    fun observeContextEligible(): Flow<List<MemoryEntity>> = memoryDao.observeContextEligible()

    fun observeConflicts(): Flow<List<MemoryConflictEntity>> =
        memoryConflictDao?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList())

    fun observeHistory(memoryId: Long): Flow<List<MemoryHistoryEntity>> =
        memoryHistoryDao?.observeHistoryForMemory(memoryId) ?: kotlinx.coroutines.flow.flowOf(emptyList())

    fun search(query: String): Flow<List<MemoryEntity>> {
        val ftsQuery = buildSafeFtsQuery(query)
        return if (ftsQuery.isEmpty()) {
            memoryDao.observeAll()
        } else {
            memoryDao.searchByFts(ftsQuery)
        }
    }

    suspend fun searchOnce(query: String, limit: Int = 20): List<MemoryEntity> {
        val ftsQuery = buildSafeFtsQuery(query)
        return if (ftsQuery.isEmpty()) {
            memoryDao.getContextEligibleOnce(limit)
        } else {
            memoryDao.searchByFtsOnce(ftsQuery, limit)
        }
    }

    suspend fun getContextEligibleOnce(limit: Int = 16): List<MemoryEntity> =
        memoryDao.getContextEligibleOnce(limit)

    suspend fun getById(id: Long): MemoryEntity? = memoryDao.getById(id)

    suspend fun getByGlobalId(globalId: String): MemoryEntity? = memoryDao.getByGlobalId(globalId)

    suspend fun getPendingSharedOnce(): List<MemoryEntity> = memoryDao.getPendingSharedOnce()

    suspend fun createMemory(
        category: MemoryCategory,
        title: String,
        content: String,
        scope: MemoryScope,
        tags: String,
        importance: Int = 3,
        source: String = "manual",
        globalId: String = UUID.randomUUID().toString(),
    ): Long {
        val normalizedTitle = title.trim()
        val normalizedContent = content.trim()

        // Deduplicação controlada: se existir memória idêntica no mesmo escopo/categoria, atualiza versão preservando histórico
        val existing = findNearDuplicate(normalizedTitle, normalizedContent, scope)
        if (existing != null) {
            updateMemory(
                id = existing.id,
                category = category,
                title = normalizedTitle,
                content = normalizedContent,
                scope = scope,
                tags = mergeTags(existing.tags, tags),
                importance = maxOf(existing.importance, importance.coerceIn(1, 5)),
                changeReason = "deduplication_merge",
            )
            return existing.id
        }

        val now = System.currentTimeMillis()
        val syncState = defaultSyncStateForScope(scope)
        val entity = MemoryEntity(
            globalId = globalId,
            category = category,
            title = normalizedTitle,
            content = normalizedContent,
            scope = scope,
            source = source,
            importance = importance.coerceIn(1, 5),
            tags = tags.trim(),
            version = 1,
            syncState = syncState,
            createdAt = now,
            updatedAt = now,
        )
        return memoryDao.insert(entity)
    }

    suspend fun updateMemory(
        id: Long,
        category: MemoryCategory,
        title: String,
        content: String,
        scope: MemoryScope,
        tags: String,
        importance: Int,
        changeReason: String = "user_or_agent_update",
    ) {
        val existing = memoryDao.getById(id) ?: return
        val now = System.currentTimeMillis()
        memoryHistoryDao?.insert(
            MemoryHistoryEntity(
                memoryId = existing.id,
                globalId = existing.globalId,
                version = existing.version,
                title = existing.title,
                content = existing.content,
                scope = existing.scope,
                changeReason = changeReason,
                createdAt = now,
            ),
        )
        val syncState = defaultSyncStateForScope(scope)
        memoryDao.update(
            existing.copy(
                category = category,
                title = title.trim(),
                content = content.trim(),
                scope = scope,
                tags = tags.trim(),
                importance = importance.coerceIn(1, 5),
                version = existing.version + 1,
                syncState = syncState,
                updatedAt = now,
            ),
        )
    }

    /**
     * Compacta memórias de resumo duplicadas em uma única transação:
     * preserva versões completas em memory_history, remove os registros antigos de memory_entries (e FTS4),
     * e emite tombstones quando escopo == SHARED.
     */
    suspend fun compactSimilarMemories(scope: MemoryScope = MemoryScope.LOCAL_ONLY): MemoryCompactionReport {
        return runInTransaction {
            val candidates = memoryDao.getAllOnce()
                .filter { it.scope == scope && it.category == MemoryCategory.SUMMARIES }
            if (candidates.size < 3) {
                return@runInTransaction MemoryCompactionReport(0, 0, null)
            }
            val ordered = candidates.sortedBy { it.updatedAt }
            val combinedBody = ordered.joinToString("\n• ", prefix = "• ") { "${it.title}: ${it.content}" }
            val primary = ordered.last()
            val archived = ordered.dropLast(1)
            var historyCount = 0
            val now = System.currentTimeMillis()
            archived.forEach { old ->
                memoryHistoryDao?.insert(
                    MemoryHistoryEntity(
                        memoryId = old.id,
                        globalId = old.globalId,
                        version = old.version,
                        title = old.title,
                        content = old.content,
                        scope = old.scope,
                        changeReason = "compacted_into_${primary.globalId}",
                        createdAt = now,
                    ),
                )
                memoryDao.deleteById(old.id)
                if (old.scope == MemoryScope.SHARED) {
                    syncTombstoneDao?.upsert(
                        SyncTombstoneEntity(
                            globalId = old.globalId,
                            memoryVersion = old.version,
                            deletedAt = now,
                            syncState = SyncState.PENDING_SYNC,
                        ),
                    )
                }
                historyCount += 1
            }
            updateMemory(
                id = primary.id,
                category = MemoryCategory.SUMMARIES,
                title = "Resumo consolidado (${ordered.size} registros)",
                content = combinedBody.take(4000),
                scope = scope,
                tags = ordered.flatMap { it.tags.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(","),
                importance = primary.importance,
                changeReason = "compaction_summary",
            )
            MemoryCompactionReport(
                consolidatedCount = archived.size,
                preservedHistoryEntries = historyCount,
                summaryMemoryId = primary.id,
            )
        }
    }

    suspend fun upsertFromRemoteSync(
        globalId: String,
        category: MemoryCategory,
        title: String,
        content: String,
        scope: MemoryScope,
        tags: String,
        importance: Int,
        remoteVersion: Int,
        remoteUpdatedAt: Long,
        originDeviceId: String,
    ) {
        if (scope != MemoryScope.SHARED) return
        val existing = memoryDao.getByGlobalId(globalId)
        val now = System.currentTimeMillis()
        if (existing == null) {
            memoryDao.insert(
                MemoryEntity(
                    globalId = globalId,
                    category = category,
                    title = title,
                    content = content,
                    scope = MemoryScope.SHARED,
                    source = "sync:$originDeviceId",
                    importance = importance.coerceIn(1, 5),
                    tags = tags,
                    version = remoteVersion,
                    syncState = SyncState.SYNCED,
                    createdAt = remoteUpdatedAt,
                    updatedAt = remoteUpdatedAt,
                ),
            )
            return
        }

        if (existing.syncState == SyncState.PENDING_SYNC &&
            (existing.content != content || existing.title != title)
        ) {
            // Preserva versão local, marca conflito e guarda versão remota para resolução explícita do usuário
            memoryDao.updateSharedSyncState(existing.id, SyncState.CONFLICT, now)
            memoryConflictDao?.upsert(
                MemoryConflictEntity(
                    globalId = globalId,
                    localMemoryId = existing.id,
                    localTitle = existing.title,
                    localContent = existing.content,
                    remoteTitle = title,
                    remoteContent = content,
                    remoteCategory = category.name,
                    remoteScope = scope.name,
                    remoteTags = tags,
                    remoteImportance = importance,
                    remoteVersion = remoteVersion,
                    remoteUpdatedAt = remoteUpdatedAt,
                    detectedAt = now,
                ),
            )
            return
        }

        if (remoteVersion >= existing.version) {
            memoryHistoryDao?.insert(
                MemoryHistoryEntity(
                    memoryId = existing.id,
                    globalId = existing.globalId,
                    version = existing.version,
                    title = existing.title,
                    content = existing.content,
                    scope = existing.scope,
                    changeReason = "remote_sync_update_from_$originDeviceId",
                    createdAt = now,
                ),
            )
            memoryDao.update(
                existing.copy(
                    category = category,
                    title = title,
                    content = content,
                    scope = MemoryScope.SHARED,
                    tags = tags,
                    importance = importance.coerceIn(1, 5),
                    version = remoteVersion,
                    syncState = SyncState.SYNCED,
                    updatedAt = remoteUpdatedAt,
                ),
            )
        }
    }

    suspend fun resolveConflictKeepLocal(globalId: String) {
        val existing = memoryDao.getByGlobalId(globalId) ?: return
        memoryConflictDao?.deleteByGlobalId(globalId)
        memoryDao.update(
            existing.copy(
                version = existing.version + 1,
                syncState = if (existing.scope == MemoryScope.SHARED) SyncState.PENDING_SYNC else SyncState.LOCAL_ONLY,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun resolveConflictAcceptRemote(globalId: String) {
        val conflict = memoryConflictDao?.getByGlobalId(globalId) ?: return
        val existing = memoryDao.getByGlobalId(globalId) ?: return
        val now = System.currentTimeMillis()
        memoryHistoryDao?.insert(
            MemoryHistoryEntity(
                memoryId = existing.id,
                globalId = existing.globalId,
                version = existing.version,
                title = existing.title,
                content = existing.content,
                scope = existing.scope,
                changeReason = "conflict_replaced_with_remote",
                createdAt = now,
            ),
        )
        val cat = MemoryCategory.entries.firstOrNull { it.name == conflict.remoteCategory } ?: existing.category
        memoryDao.update(
            existing.copy(
                category = cat,
                title = conflict.remoteTitle,
                content = conflict.remoteContent,
                tags = conflict.remoteTags,
                importance = conflict.remoteImportance,
                version = maxOf(existing.version + 1, conflict.remoteVersion),
                syncState = SyncState.SYNCED,
                updatedAt = now,
            ),
        )
        memoryConflictDao.deleteByGlobalId(globalId)
    }

    suspend fun updateSyncState(id: Long, targetState: SyncState) {
        val existing = memoryDao.getById(id) ?: return
        if (existing.scope != MemoryScope.SHARED) {
            if (existing.syncState != SyncState.LOCAL_ONLY) {
                memoryDao.update(
                    existing.copy(
                        syncState = SyncState.LOCAL_ONLY,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            return
        }
        val safeState = if (targetState == SyncState.LOCAL_ONLY) SyncState.PENDING_SYNC else targetState
        memoryDao.updateSharedSyncState(
            id = id,
            syncState = safeState,
            updatedAt = System.currentTimeMillis(),
        )
    }

    suspend fun applyRemoteDelete(globalId: String, remoteVersion: Int, originDeviceId: String) {
        runInTransaction {
            val now = System.currentTimeMillis()
            val existing = memoryDao.getByGlobalId(globalId)
            if (existing != null) {
                memoryHistoryDao?.insert(
                    MemoryHistoryEntity(
                        memoryId = existing.id,
                        globalId = existing.globalId,
                        version = existing.version,
                        title = existing.title,
                        content = existing.content,
                        scope = existing.scope,
                        changeReason = "remote_delete_from_$originDeviceId",
                        createdAt = now,
                    ),
                )
                memoryDao.deleteById(existing.id)
                memoryConflictDao?.deleteByGlobalId(globalId)
            }
            syncTombstoneDao?.upsert(
                SyncTombstoneEntity(
                    globalId = globalId,
                    memoryVersion = maxOf(remoteVersion, existing?.version ?: 1),
                    deletedAt = now,
                    syncState = SyncState.SYNCED,
                ),
            )
        }
    }

    suspend fun getPendingTombstonesOnce(): List<SyncTombstoneEntity> =
        syncTombstoneDao?.getPendingOnce().orEmpty()

    suspend fun markTombstoneSynced(globalId: String) {
        syncTombstoneDao?.updateSyncState(globalId, SyncState.SYNCED)
    }

    suspend fun deleteMemory(id: Long) {
        runInTransaction {
            val existing = memoryDao.getById(id) ?: return@runInTransaction
            memoryDao.deleteById(id)
            if (existing.scope == MemoryScope.SHARED) {
                syncTombstoneDao?.upsert(
                    SyncTombstoneEntity(
                        globalId = existing.globalId,
                        memoryVersion = existing.version,
                        deletedAt = System.currentTimeMillis(),
                        syncState = SyncState.PENDING_SYNC,
                    ),
                )
            }
        }
    }

    private suspend fun <T> runInTransaction(block: suspend () -> T): T {
        val db = database
        return if (db != null) {
            db.withTransaction { block() }
        } else {
            block()
        }
    }

    suspend fun countAll(): Int = memoryDao.countAll()

    suspend fun countPendingShared(): Int = memoryDao.countPendingShared()

    suspend fun countConflicts(): Int = memoryConflictDao?.countAll() ?: 0

    private suspend fun findNearDuplicate(
        title: String,
        content: String,
        scope: MemoryScope,
    ): MemoryEntity? {
        val normTitle = normalizeText(title)
        val normContent = normalizeText(content)
        if (normTitle.isEmpty() || normContent.isEmpty()) return null
        return memoryDao.getAllOnce().firstOrNull { entry ->
            entry.scope == scope &&
                (normalizeText(entry.content) == normContent ||
                    (normalizeText(entry.title) == normTitle && normContent.length <= 40))
        }
    }

    private fun normalizeText(value: String): String =
        value.lowercase().replace(Regex("\\s+"), " ").trim()

    private fun mergeTags(existing: String, incoming: String): String =
        (existing.split(",") + incoming.split(","))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")

    private fun defaultSyncStateForScope(scope: MemoryScope): SyncState = when (scope) {
        MemoryScope.LOCAL_ONLY, MemoryScope.PRIVATE -> SyncState.LOCAL_ONLY
        MemoryScope.SHARED -> SyncState.PENDING_SYNC
    }

    internal fun buildSafeFtsQuery(raw: String): String {
        val tokens = raw.trim()
            .split(Regex("\\s+"))
            .map { token -> token.filter { it.isLetterOrDigit() || it == '_' } }
            .filter { it.isNotEmpty() }
        return tokens.joinToString(" ") { "$it*" }
    }
}
