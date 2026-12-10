package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "local_models",
    indices = [
        Index(value = ["isActiveDefault"]),
        Index(value = ["sha256"]),
    ],
)
data class LocalModelEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val sourceFileName: String,
    val managedFilePath: String,
    val sizeBytes: Long,
    val sha256: String,
    val architecture: String,
    val quantizationLabel: String,
    val ggufFileType: Int?,
    val ggufVersion: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val contextLengthHint: Int?,
    val hasChatTemplate: Boolean,
    val supportsThinkingHint: Boolean,
    val isStructurallyValid: Boolean,
    val isRuntimeCompatible: Boolean,
    val compatibilityNote: String,
    val importState: ModelImportState,
    val isActiveDefault: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)
