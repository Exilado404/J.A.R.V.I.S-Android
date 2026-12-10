package com.example.data.repository

import com.example.data.local.dao.ConversationDao
import com.example.data.local.dao.MessageDao
import com.example.data.local.entity.ConversationEntity
import com.example.data.local.entity.MessageEntity
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.MessageStatus
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class ConversationRepository(
    private val conversationDao: ConversationDao,
    private val messageDao: MessageDao,
) {
    fun observeConversations(): Flow<List<ConversationEntity>> =
        conversationDao.observeActiveConversations()

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        messageDao.observeMessages(conversationId)

    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity> =
        messageDao.getMessagesOnce(conversationId)

    suspend fun searchMessages(query: String): List<MessageEntity> =
        if (query.isBlank()) emptyList() else messageDao.searchByContent(query.trim())

    suspend fun getConversation(id: String): ConversationEntity? =
        conversationDao.getById(id)

    suspend fun createConversation(title: String = "Nova conversa"): ConversationEntity {
        val now = System.currentTimeMillis()
        val entity = ConversationEntity(
            id = UUID.randomUUID().toString(),
            title = title.trim().ifEmpty { "Nova conversa" },
            createdAt = now,
            updatedAt = now,
        )
        conversationDao.upsert(entity)
        return entity
    }

    suspend fun appendMessage(
        conversationId: String,
        role: MessageRole,
        content: String,
        status: MessageStatus,
        errorCode: String? = null,
    ): MessageEntity {
        val now = System.currentTimeMillis()
        val existingConversation = conversationDao.getById(conversationId)
        if (existingConversation == null) {
            conversationDao.upsert(
                ConversationEntity(
                    id = conversationId,
                    title = deriveTitle(content),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        } else {
            val shouldRename = existingConversation.title == "Nova conversa" && role == MessageRole.USER
            if (shouldRename) {
                conversationDao.updateTitle(conversationId, deriveTitle(content), now)
            } else {
                conversationDao.touchUpdatedAt(conversationId, now)
            }
        }

        val message = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            role = role,
            content = content,
            status = status,
            errorCode = errorCode,
            createdAt = now,
        )
        messageDao.upsert(message)
        return message
    }

    suspend fun updateMessage(
        messageId: String,
        content: String,
        status: MessageStatus,
        errorCode: String? = null,
    ) {
        messageDao.updateContentAndStatus(messageId, content, status, errorCode)
    }

    suspend fun deleteConversation(conversationId: String) {
        conversationDao.deleteById(conversationId)
    }

    suspend fun countConversations(): Int = conversationDao.countAll()
    suspend fun countMessages(): Int = messageDao.countAll()

    private fun deriveTitle(content: String): String {
        val cleaned = content.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return "Nova conversa"
        return if (cleaned.length <= 42) cleaned else cleaned.take(40).trimEnd() + "…"
    }
}
