package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sync_events",
    indices = [
        Index(value = ["status", "clientSeq"]),
        Index(value = ["entityId"]),
    ],
)
data class SyncEventEntity(
    @PrimaryKey val eventId: String,
    val entityId: String,
    val op: String,
    val keyEpoch: Int,
    val clientSeq: Long,
    val serverSeq: Long?,
    val ciphertextB64: String,
    val nonceB64: String,
    val ciphertextSha256: String,
    val status: SyncOutboxStatus,
    val errorMessage: String?,
    val createdAt: Long,
    val updatedAt: Long,
)
