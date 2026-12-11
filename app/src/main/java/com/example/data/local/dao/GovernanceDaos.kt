package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.ApprovalStatus
import com.example.data.local.entity.MemoryConflictEntity
import com.example.data.local.entity.MemoryHistoryEntity
import com.example.data.local.entity.OperationLogEntity
import com.example.data.local.entity.PendingApprovalEntity
import com.example.data.local.entity.SafGrantEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OperationLogDao {
    @Query("SELECT * FROM operation_logs ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<OperationLogEntity>>

    @Query("SELECT * FROM operation_logs ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentOnce(limit: Int = 100): List<OperationLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: OperationLogEntity): Long

    @Query("DELETE FROM operation_logs")
    suspend fun clearAll()
}

@Dao
interface PendingApprovalDao {
    @Query("SELECT * FROM pending_approvals WHERE status = 'PENDING' ORDER BY createdAt ASC")
    fun observePending(): Flow<List<PendingApprovalEntity>>

    @Query("SELECT * FROM pending_approvals ORDER BY createdAt DESC LIMIT 50")
    fun observeAll(): Flow<List<PendingApprovalEntity>>

    @Query("SELECT * FROM pending_approvals WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): PendingApprovalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(approval: PendingApprovalEntity)

    @Query(
        """
        UPDATE pending_approvals
        SET status = 'EXECUTING', resolvedAt = :now
        WHERE id = :id AND status = 'PENDING' AND (expiresAt <= 0 OR expiresAt > :now)
        """,
    )
    suspend fun claimPendingForExecution(id: String, now: Long): Int

    @Query(
        """
        UPDATE pending_approvals
        SET status = :finalStatus, resolvedAt = :resolvedAt, executionSummary = :executionSummary
        WHERE id = :id AND status = 'EXECUTING'
        """,
    )
    suspend fun finishExecuting(
        id: String,
        finalStatus: ApprovalStatus,
        resolvedAt: Long,
        executionSummary: String,
    ): Int

    @Query(
        """
        UPDATE pending_approvals
        SET status = 'DENIED', resolvedAt = :resolvedAt, executionSummary = :reason
        WHERE id = :id AND status = 'PENDING'
        """,
    )
    suspend fun denyPending(id: String, resolvedAt: Long, reason: String = "Negada pelo usuário"): Int

    @Query(
        """
        UPDATE pending_approvals
        SET status = 'EXPIRED', resolvedAt = :now, executionSummary = 'Solicitação expirada'
        WHERE status = 'PENDING' AND expiresAt > 0 AND expiresAt <= :now
        """,
    )
    suspend fun expireStalePending(now: Long): Int

    @Query("UPDATE pending_approvals SET status = :status, resolvedAt = :resolvedAt WHERE id = :id")
    suspend fun resolve(id: String, status: ApprovalStatus, resolvedAt: Long)
}

@Dao
interface MemoryHistoryDao {
    @Query("SELECT * FROM memory_history WHERE memoryId = :memoryId ORDER BY version DESC")
    fun observeHistoryForMemory(memoryId: Long): Flow<List<MemoryHistoryEntity>>

    @Query("SELECT * FROM memory_history WHERE memoryId = :memoryId ORDER BY version DESC")
    suspend fun getHistoryForMemoryOnce(memoryId: Long): List<MemoryHistoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: MemoryHistoryEntity): Long
}

@Dao
interface MemoryConflictDao {
    @Query("SELECT * FROM memory_conflicts ORDER BY detectedAt DESC")
    fun observeAll(): Flow<List<MemoryConflictEntity>>

    @Query("SELECT * FROM memory_conflicts WHERE globalId = :globalId LIMIT 1")
    suspend fun getByGlobalId(globalId: String): MemoryConflictEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(conflict: MemoryConflictEntity)

    @Query("DELETE FROM memory_conflicts WHERE globalId = :globalId")
    suspend fun deleteByGlobalId(globalId: String)

    @Query("SELECT COUNT(*) FROM memory_conflicts")
    suspend fun countAll(): Int
}

@Dao
interface SafGrantDao {
    @Query("SELECT * FROM saf_grants ORDER BY grantedAt DESC")
    fun observeAll(): Flow<List<SafGrantEntity>>

    @Query("SELECT * FROM saf_grants ORDER BY grantedAt DESC")
    suspend fun getAllOnce(): List<SafGrantEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(grant: SafGrantEntity)

    @Query("DELETE FROM saf_grants WHERE uri = :uri")
    suspend fun deleteByUri(uri: String)

    @Query("SELECT COUNT(*) FROM saf_grants")
    suspend fun countAll(): Int
}
