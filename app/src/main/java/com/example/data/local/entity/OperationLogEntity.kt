package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "operation_logs",
    indices = [
        Index(value = ["createdAt"]),
        Index(value = ["toolName", "createdAt"]),
    ],
)
data class OperationLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val operationId: String,
    val toolName: String,
    val riskLevel: String,
    val decision: String,
    val targetSummary: String,
    val outcome: String,
    val verified: Boolean,
    val durationMs: Long,
    val detailsJson: String,
    val createdAt: Long,
)
