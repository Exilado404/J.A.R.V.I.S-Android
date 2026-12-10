package com.example.agent

import com.example.data.local.entity.ConversationEntity
import com.example.data.local.entity.MessageEntity
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.MessageStatus
import com.example.data.repository.ConversationRepository
import kotlinx.coroutines.flow.Flow

class ConversationManager(
    private val repository: ConversationRepository,
) {
    fun observeConversations(): Flow<List<ConversationEntity>> =
        repository.observeConversations()

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        repository.observeMessages(conversationId)

    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity> =
        repository.getMessagesOnce(conversationId)

    suspend fun searchMessages(query: String): List<MessageEntity> =
        repository.searchMessages(query)

    suspend fun createConversation(title: String = "Nova conversa"): ConversationEntity =
        repository.createConversation(title)

    suspend fun recordUserMessage(conversationId: String, content: String): MessageEntity =
        repository.appendMessage(
            conversationId = conversationId,
            role = MessageRole.USER,
            content = content,
            status = MessageStatus.SENT,
        )

    suspend fun createAssistantStreamingMessage(conversationId: String): MessageEntity =
        repository.appendMessage(
            conversationId = conversationId,
            role = MessageRole.ASSISTANT,
            content = "",
            status = MessageStatus.STREAMING,
        )

    suspend fun appendSystemNotice(conversationId: String, content: String): MessageEntity =
        repository.appendMessage(
            conversationId = conversationId,
            role = MessageRole.SYSTEM,
            content = content,
            status = MessageStatus.COMPLETED,
        )

    suspend fun updateAssistantMessage(
        messageId: String,
        content: String,
        status: MessageStatus,
        errorCode: String? = null,
    ) {
        repository.updateMessage(
            messageId = messageId,
            content = content,
            status = status,
            errorCode = errorCode,
        )
    }

    suspend fun deleteConversation(conversationId: String) =
        repository.deleteConversation(conversationId)
}
