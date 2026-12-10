package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.entity.MemoryEntity
import com.example.data.local.entity.SyncState
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_entries ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memory_entries ORDER BY updatedAt DESC")
    suspend fun getAllOnce(): List<MemoryEntity>

    @Query(
        """
        SELECT * FROM memory_entries
        WHERE scope != 'PRIVATE'
        ORDER BY importance DESC, updatedAt DESC
        """,
    )
    fun observeContextEligible(): Flow<List<MemoryEntity>>

    @Query(
        """
        SELECT * FROM memory_entries
        WHERE scope != 'PRIVATE'
        ORDER BY importance DESC, updatedAt DESC
        LIMIT :limit
        """,
    )
    suspend fun getContextEligibleOnce(limit: Int = 20): List<MemoryEntity>

    @Query(
        """
        SELECT memory_entries.* FROM memory_entries
        JOIN memory_fts ON memory_entries.id = memory_fts.rowid
        WHERE memory_fts MATCH :ftsQuery
        ORDER BY memory_entries.updatedAt DESC
        """,
    )
    fun searchByFts(ftsQuery: String): Flow<List<MemoryEntity>>

    @Query(
        """
        SELECT memory_entries.* FROM memory_entries
        JOIN memory_fts ON memory_entries.id = memory_fts.rowid
        WHERE memory_fts MATCH :ftsQuery
        ORDER BY memory_entries.updatedAt DESC
        LIMIT :limit
        """,
    )
    suspend fun searchByFtsOnce(ftsQuery: String, limit: Int = 25): List<MemoryEntity>

    @Query("SELECT * FROM memory_entries WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): MemoryEntity?

    @Query("SELECT * FROM memory_entries WHERE globalId = :globalId LIMIT 1")
    suspend fun getByGlobalId(globalId: String): MemoryEntity?

    @Query("SELECT * FROM memory_entries WHERE scope = 'SHARED' AND syncState IN ('PENDING_SYNC', 'SYNC_ERROR') ORDER BY updatedAt ASC")
    suspend fun getPendingSharedOnce(): List<MemoryEntity>

    @Query("SELECT COUNT(*) FROM memory_entries")
    suspend fun countAll(): Int

    @Query(
        """
        SELECT COUNT(*) FROM memory_entries
        WHERE scope = 'SHARED' AND syncState = 'PENDING_SYNC'
        """,
    )
    suspend fun countPendingShared(): Int

    @Query(
        """
        UPDATE memory_entries
        SET syncState = :syncState, updatedAt = :updatedAt
        WHERE id = :id AND scope = 'SHARED'
        """,
    )
    suspend fun updateSharedSyncState(id: Long, syncState: SyncState, updatedAt: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(memory: MemoryEntity): Long

    @Update
    suspend fun update(memory: MemoryEntity)

    @Query("DELETE FROM memory_entries WHERE id = :id")
    suspend fun deleteById(id: Long)
}
