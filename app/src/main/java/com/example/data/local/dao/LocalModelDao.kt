package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.local.entity.LocalModelEntity
import com.example.data.local.entity.ModelImportState
import kotlinx.coroutines.flow.Flow

@Dao
interface LocalModelDao {
    @Query("SELECT * FROM local_models ORDER BY isActiveDefault DESC, updatedAt DESC")
    fun observeAll(): Flow<List<LocalModelEntity>>

    @Query("SELECT * FROM local_models ORDER BY isActiveDefault DESC, updatedAt DESC")
    suspend fun getAllOnce(): List<LocalModelEntity>

    @Query("SELECT * FROM local_models WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): LocalModelEntity?

    @Query("SELECT * FROM local_models WHERE isActiveDefault = 1 LIMIT 1")
    suspend fun getActiveDefault(): LocalModelEntity?

    @Query("SELECT * FROM local_models WHERE isActiveDefault = 1 LIMIT 1")
    fun observeActiveDefault(): Flow<LocalModelEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(model: LocalModelEntity)

    @Update
    suspend fun update(model: LocalModelEntity)

    @Query("UPDATE local_models SET isActiveDefault = 0, updatedAt = :updatedAt")
    suspend fun clearAllDefaults(updatedAt: Long)

    @Query("UPDATE local_models SET isActiveDefault = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun markDefault(id: String, updatedAt: Long)

    @Transaction
    suspend fun setSingleActiveDefault(id: String, updatedAt: Long) {
        clearAllDefaults(updatedAt)
        markDefault(id, updatedAt)
    }

    @Query("UPDATE local_models SET importState = :state, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateImportState(id: String, state: ModelImportState, updatedAt: Long)

    @Query("DELETE FROM local_models WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM local_models")
    suspend fun countAll(): Int
}
