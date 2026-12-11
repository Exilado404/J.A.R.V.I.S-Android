package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.PairedDeviceEntity
import com.example.data.local.entity.SyncEventEntity
import com.example.data.local.entity.SyncOutboxStatus
import com.example.data.local.entity.SyncState
import com.example.data.local.entity.SyncTombstoneEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PairedDeviceDao {
    @Query("SELECT * FROM paired_devices ORDER BY isLocalDevice DESC, pairedAt DESC")
    fun observeAll(): Flow<List<PairedDeviceEntity>>

    @Query("SELECT * FROM paired_devices ORDER BY isLocalDevice DESC, pairedAt DESC")
    suspend fun getAllOnce(): List<PairedDeviceEntity>

    @Query("SELECT * FROM paired_devices WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getById(deviceId: String): PairedDeviceEntity?

    @Query("SELECT * FROM paired_devices WHERE isLocalDevice = 1 LIMIT 1")
    suspend fun getLocalDevice(): PairedDeviceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: PairedDeviceEntity)

    @Query("DELETE FROM paired_devices WHERE deviceId = :deviceId")
    suspend fun deleteById(deviceId: String)
}

@Dao
interface SyncEventDao {
    @Query("SELECT * FROM sync_events ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<SyncEventEntity>>

    @Query("SELECT * FROM sync_events WHERE status IN ('PENDING', 'FAILED') ORDER BY clientSeq ASC")
    suspend fun getPendingOrFailed(): List<SyncEventEntity>

    @Query("SELECT COALESCE(MAX(clientSeq), 0) FROM sync_events")
    suspend fun getMaxClientSeq(): Long

    @Query("SELECT COALESCE(MAX(serverSeq), 0) FROM sync_events")
    suspend fun getMaxServerSeq(): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(event: SyncEventEntity)

    @Query("UPDATE sync_events SET status = :status, serverSeq = :serverSeq, errorMessage = :errorMessage, updatedAt = :updatedAt WHERE eventId = :eventId")
    suspend fun updateStatus(
        eventId: String,
        status: SyncOutboxStatus,
        serverSeq: Long?,
        errorMessage: String?,
        updatedAt: Long,
    )

    @Query("SELECT COUNT(*) FROM sync_events WHERE status IN ('PENDING', 'FAILED')")
    suspend fun countPendingEvents(): Int
}

@Dao
interface SyncTombstoneDao {
    @Query("SELECT * FROM sync_tombstones WHERE syncState IN ('PENDING_SYNC', 'SYNC_ERROR') ORDER BY deletedAt ASC")
    suspend fun getPendingOnce(): List<SyncTombstoneEntity>

    @Query("SELECT * FROM sync_tombstones WHERE globalId = :globalId LIMIT 1")
    suspend fun getByGlobalId(globalId: String): SyncTombstoneEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tombstone: SyncTombstoneEntity)

    @Query("UPDATE sync_tombstones SET syncState = :syncState WHERE globalId = :globalId")
    suspend fun updateSyncState(globalId: String, syncState: SyncState)

    @Query("SELECT COUNT(*) FROM sync_tombstones WHERE syncState = 'PENDING_SYNC'")
    suspend fun countPending(): Int
}
