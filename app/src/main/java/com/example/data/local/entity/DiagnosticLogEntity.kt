package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "diagnostic_logs",
    indices = [Index(value = ["createdAt"])],
)
data class DiagnosticLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val level: LogLevel,
    val component: String,
    val errorCode: String? = null,
    val message: String,
    val createdAt: Long,
)
