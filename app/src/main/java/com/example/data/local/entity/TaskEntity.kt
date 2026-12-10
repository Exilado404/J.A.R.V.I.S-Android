package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "tasks",
    indices = [
        Index(value = ["status", "updatedAt"]),
    ],
)
data class TaskEntity(
    @PrimaryKey val id: String,
    val title: String,
    val objective: String,
    val status: TaskStatus,
    val notes: String = "",
    val createdAt: Long,
    val updatedAt: Long,
)
