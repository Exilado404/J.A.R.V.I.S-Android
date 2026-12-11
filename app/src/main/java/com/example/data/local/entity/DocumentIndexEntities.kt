package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "document_sources",
    indices = [
        Index(value = ["treeUri", "updatedAt"]),
        Index(value = ["contentSha256"]),
    ],
)
data class DocumentSourceEntity(
    @PrimaryKey val documentUri: String,
    val treeUri: String,
    val displayName: String,
    val formatLabel: String,
    val sizeBytes: Long,
    val contentSha256: String,
    val totalChunks: Int,
    val ocrApplied: Boolean,
    val indexedAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "document_chunks",
    foreignKeys = [
        ForeignKey(
            entity = DocumentSourceEntity::class,
            parentColumns = ["documentUri"],
            childColumns = ["documentUri"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["documentUri", "chunkIndex"]),
    ],
)
data class DocumentChunkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentUri: String,
    val documentName: String,
    val chunkIndex: Int,
    val citationLabel: String,
    val content: String,
    val createdAt: Long,
)

@Fts4(
    contentEntity = DocumentChunkEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
)
@Entity(tableName = "document_chunks_fts")
data class DocumentChunkFtsEntity(
    val documentName: String,
    val citationLabel: String,
    val content: String,
)
