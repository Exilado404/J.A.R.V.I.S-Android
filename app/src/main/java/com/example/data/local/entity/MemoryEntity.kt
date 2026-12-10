package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "memory_entries",
    indices = [
        Index(value = ["globalId"], unique = true),
        Index(value = ["category", "updatedAt"]),
        Index(value = ["scope", "updatedAt"]),
        Index(value = ["scope", "syncState"]),
    ],
)
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val globalId: String,
    val category: MemoryCategory,
    val title: String,
    val content: String,
    val scope: MemoryScope,
    val source: String,
    val importance: Int,
    val tags: String,
    val version: Int,
    val syncState: SyncState,
    val createdAt: Long,
    val updatedAt: Long,
)

@Fts4(
    contentEntity = MemoryEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
)
@Entity(tableName = "memory_fts")
data class MemoryFtsEntity(
    val title: String,
    val content: String,
    val tags: String,
)
