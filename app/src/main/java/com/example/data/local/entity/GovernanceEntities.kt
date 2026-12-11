package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pending_approvals",
    indices = [
        Index(value = ["status", "createdAt"]),
    ],
)
data class PendingApprovalEntity(
    @PrimaryKey val id: String,
    val taskId: String?,
    val conversationId: String?,
    val toolName: String,
    val riskLevel: String,
    val argumentsJson: String,
    val argsHash: String = "",
    val summaryPtBr: String,
    val status: ApprovalStatus,
    val createdAt: Long,
    val expiresAt: Long = 0L,
    val resolvedAt: Long?,
    val executionSummary: String = "",
)

@Entity(
    tableName = "memory_history",
    indices = [
        Index(value = ["memoryId", "version"]),
        Index(value = ["globalId"]),
    ],
)
data class MemoryHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val memoryId: Long,
    val globalId: String,
    val version: Int,
    val title: String,
    val content: String,
    val scope: MemoryScope,
    val changeReason: String,
    val createdAt: Long,
)

@Entity(tableName = "memory_conflicts")
data class MemoryConflictEntity(
    @PrimaryKey val globalId: String,
    val localMemoryId: Long,
    val localTitle: String,
    val localContent: String,
    val remoteTitle: String,
    val remoteContent: String,
    val remoteCategory: String,
    val remoteScope: String,
    val remoteTags: String,
    val remoteImportance: Int,
    val remoteVersion: Int,
    val remoteUpdatedAt: Long,
    val detectedAt: Long,
)

@Entity(tableName = "saf_grants")
data class SafGrantEntity(
    @PrimaryKey val uri: String,
    val displayName: String,
    val canRead: Boolean,
    val canWrite: Boolean,
    val grantedAt: Long,
)

@Entity(
    tableName = "sync_tombstones",
    indices = [
        Index(value = ["syncState", "deletedAt"]),
    ],
)
data class SyncTombstoneEntity(
    @PrimaryKey val globalId: String,
    val memoryVersion: Int,
    val deletedAt: Long,
    val syncState: SyncState,
)
