package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.data.local.entity.DocumentChunkEntity
import com.example.data.local.entity.DocumentSourceEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentIndexDao {
    @Query("SELECT * FROM document_sources ORDER BY updatedAt DESC")
    fun observeSources(): Flow<List<DocumentSourceEntity>>

    @Query("SELECT * FROM document_sources ORDER BY updatedAt DESC")
    suspend fun getSourcesOnce(): List<DocumentSourceEntity>

    @Query("SELECT * FROM document_sources WHERE documentUri = :documentUri LIMIT 1")
    suspend fun getSource(documentUri: String): DocumentSourceEntity?

    @Upsert
    suspend fun upsertSource(source: DocumentSourceEntity)

    @Insert
    suspend fun insertChunks(chunks: List<DocumentChunkEntity>)

    @Query("DELETE FROM document_chunks WHERE documentUri = :documentUri")
    suspend fun deleteChunksForDocument(documentUri: String)

    @Query("DELETE FROM document_sources WHERE documentUri = :documentUri")
    suspend fun deleteSource(documentUri: String)

    @Query("SELECT * FROM document_chunks WHERE documentUri = :documentUri ORDER BY chunkIndex ASC")
    suspend fun getChunksForDocument(documentUri: String): List<DocumentChunkEntity>

    @Query(
        """
        SELECT document_chunks.* FROM document_chunks
        JOIN document_chunks_fts ON document_chunks.id = document_chunks_fts.rowid
        WHERE document_chunks_fts MATCH :ftsQuery
        ORDER BY document_chunks.createdAt DESC, document_chunks.chunkIndex ASC
        LIMIT :limit
        """,
    )
    suspend fun searchChunksFts(ftsQuery: String, limit: Int = 20): List<DocumentChunkEntity>

    @Query(
        """
        SELECT document_chunks.* FROM document_chunks
        JOIN document_chunks_fts ON document_chunks.id = document_chunks_fts.rowid
        WHERE document_chunks_fts MATCH :ftsQuery
          AND document_chunks.documentUri = :documentUri
        ORDER BY document_chunks.chunkIndex ASC
        LIMIT :limit
        """,
    )
    suspend fun searchChunksFtsInDocument(
        documentUri: String,
        ftsQuery: String,
        limit: Int = 20,
    ): List<DocumentChunkEntity>

    @Query("SELECT COUNT(*) FROM document_sources")
    suspend fun countSources(): Int

    @Query("SELECT COUNT(*) FROM document_chunks")
    suspend fun countChunks(): Int

    @Transaction
    suspend fun replaceDocumentIndex(source: DocumentSourceEntity, chunks: List<DocumentChunkEntity>) {
        upsertSource(source)
        deleteChunksForDocument(source.documentUri)
        if (chunks.isNotEmpty()) {
            insertChunks(chunks)
        }
    }
}
