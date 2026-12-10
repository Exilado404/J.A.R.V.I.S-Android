package com.example.presentation.chat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agent.AgentProcessingState
import com.example.agent.AgentRuntime
import com.example.agent.ConversationManager
import com.example.agent.PermissionManager
import com.example.agent.SubmitResult
import com.example.audio.WhisperVoiceManager
import com.example.audio.WhisperVoiceState
import com.example.data.local.entity.ConversationEntity
import com.example.data.local.entity.LocalModelEntity
import com.example.data.local.entity.MessageEntity
import com.example.data.local.entity.PendingApprovalEntity
import com.example.data.repository.SettingsRepository
import com.example.files.RichDocumentExtractor
import com.example.inference.EngineState
import com.example.inference.InferenceEngine
import com.example.models.ModelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatUiState(
    val conversations: List<ConversationEntity> = emptyList(),
    val activeConversation: ConversationEntity? = null,
    val messages: List<MessageEntity> = emptyList(),
    val searchResults: List<MessageEntity> = emptyList(),
    val searchQuery: String = "",
    val engineState: EngineState = EngineState.UNAVAILABLE,
    val engineName: String = "",
    val activeModel: LocalModelEntity? = null,
    val thinkingEnabled: Boolean = false,
    val processingState: AgentProcessingState = AgentProcessingState.Idle,
    val pendingApprovals: List<PendingApprovalEntity> = emptyList(),
    val attachmentName: String? = null,
    val attachmentText: String? = null,
    val busyNotice: String? = null,
    val hasWhisperModel: Boolean = false,
    val isRecordingVoice: Boolean = false,
    val isTranscribingVoice: Boolean = false,
    val transcribedVoiceDraft: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val conversationManager: ConversationManager,
    private val agentRuntime: AgentRuntime,
    private val inferenceEngine: InferenceEngine,
    private val modelManager: ModelManager? = null,
    private val permissionManager: PermissionManager? = null,
    private val settingsRepository: SettingsRepository? = null,
    private val richDocumentExtractor: RichDocumentExtractor? = null,
    private val whisperVoiceManager: WhisperVoiceManager? = null,
) : ViewModel() {

    private val selectedConversationId = MutableStateFlow<String?>(null)
    private val busyNoticeFlow = MutableStateFlow<String?>(null)
    private val searchQueryFlow = MutableStateFlow("")
    private val searchResultsFlow = MutableStateFlow<List<MessageEntity>>(emptyList())
    private val attachmentNameFlow = MutableStateFlow<String?>(null)
    private val attachmentTextFlow = MutableStateFlow<String?>(null)
    private val transcribedVoiceDraftFlow = MutableStateFlow<String?>(null)
    private var activeSubmitJob: Job? = null

    private val conversationsFlow = conversationManager.observeConversations()

    private val activeConversationIdFlow = combine(
        conversationsFlow,
        selectedConversationId,
    ) { conversations, selectedId ->
        when {
            selectedId != null && conversations.any { it.id == selectedId } -> selectedId
            conversations.isNotEmpty() -> conversations.first().id
            else -> null
        }
    }

    private val messagesFlow = activeConversationIdFlow.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else conversationManager.observeMessages(id)
    }

    private val runtimeCombinedFlow = combine(
        inferenceEngine.diagnostics,
        agentRuntime.processingState,
        busyNoticeFlow,
        modelManager?.observeActiveModel() ?: flowOf(null),
        permissionManager?.observePendingApprovals() ?: flowOf(emptyList()),
    ) { engineDiag, processingState, busyNotice, activeModel, approvals ->
        RuntimeBundle(engineDiag, processingState, busyNotice, activeModel, approvals)
    }

    private val searchAndAttachmentFlow = combine(
        searchQueryFlow,
        searchResultsFlow,
        attachmentNameFlow,
        attachmentTextFlow,
        settingsRepository?.observeSettings() ?: flowOf(null),
    ) { query, results, attName, attText, settings ->
        ExtrasBundle(query, results, attName, attText, settings?.enableThinkingMode ?: false)
    }

    private val voiceCombinedFlow = combine(
        whisperVoiceManager?.state ?: flowOf(WhisperVoiceState()),
        transcribedVoiceDraftFlow,
    ) { voice, draft ->
        voice to draft
    }

    val uiState: StateFlow<ChatUiState> = combine(
        conversationsFlow,
        activeConversationIdFlow,
        messagesFlow,
        combine(runtimeCombinedFlow, searchAndAttachmentFlow, voiceCombinedFlow) { r, e, v -> Triple(r, e, v) },
    ) { conversations, activeId, messages, (runtime, extras, voicePair) ->
        val (voice, voiceDraft) = voicePair
        ChatUiState(
            conversations = conversations,
            activeConversation = conversations.firstOrNull { it.id == activeId },
            messages = messages,
            searchResults = extras.searchResults,
            searchQuery = extras.searchQuery,
            engineState = runtime.engineDiag.state,
            engineName = runtime.engineDiag.engineName,
            activeModel = runtime.activeModel,
            thinkingEnabled = extras.thinkingEnabled,
            processingState = runtime.processingState,
            pendingApprovals = runtime.approvals,
            attachmentName = extras.attName,
            attachmentText = extras.attText,
            busyNotice = runtime.busyNotice,
            hasWhisperModel = voice.activeModelPath != null,
            isRecordingVoice = voice.isRecording,
            isTranscribingVoice = voice.isTranscribing,
            transcribedVoiceDraft = voiceDraft,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ChatUiState(),
    )

    fun sendMessage(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (agentRuntime.isBusy()) {
            busyNoticeFlow.value = "Já existe uma geração em andamento. Aguarde ou cancele antes de enviar outra mensagem."
            return
        }
        val attachmentContext = attachmentTextFlow.value
        busyNoticeFlow.value = null
        activeSubmitJob = viewModelScope.launch {
            val targetId = uiState.value.activeConversation?.id
                ?: conversationManager.createConversation().also {
                    selectedConversationId.value = it.id
                }.id
            attachmentNameFlow.value = null
            attachmentTextFlow.value = null
            val result = agentRuntime.submitUserMessage(targetId, trimmed, attachmentContext)
            if (result == SubmitResult.BUSY) {
                busyNoticeFlow.value = "Já existe uma geração em andamento (BUSY)."
            }
        }
    }

    fun attachTextContent(fileName: String, content: String) {
        attachmentNameFlow.value = fileName
        attachmentTextFlow.value = content.take(8000)
    }

    fun attachUri(context: Context, uri: Uri, defaultName: String = "anexo") {
        viewModelScope.launch {
            val fileName = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }.getOrNull() ?: defaultName
            }
            val mimeType = context.contentResolver.getType(uri)

            if (richDocumentExtractor != null) {
                richDocumentExtractor.extractFromUri(uri, fileName, mimeType, maxChars = 8000)
                    .onSuccess { extracted ->
                        if (extracted.text.isBlank()) {
                            busyNoticeFlow.value = "Nenhum texto extraível encontrado em '$fileName' (${extracted.formatLabel})."
                        } else {
                            attachmentNameFlow.value = "$fileName (${extracted.formatLabel})"
                            attachmentTextFlow.value = extracted.text.take(8000)
                        }
                    }
                    .onFailure { err ->
                        busyNoticeFlow.value = "Falha ao ler '$fileName': ${err.message}"
                    }
            } else {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText().take(8000) }
                    }.getOrNull().orEmpty()
                }
                if (text.isNotBlank()) {
                    attachTextContent(fileName, text)
                }
            }
        }
    }

    fun clearAttachment() {
        attachmentNameFlow.value = null
        attachmentTextFlow.value = null
    }

    fun toggleVoiceRecording() {
        val voiceMgr = whisperVoiceManager ?: run {
            busyNoticeFlow.value = "Módulo de voz Whisper não inicializado."
            return
        }
        if (voiceMgr.state.value.isRecording) {
            viewModelScope.launch {
                voiceMgr.stopRecordingAndTranscribe()
                    .onSuccess { transcript ->
                        if (transcript.isBlank()) {
                            busyNoticeFlow.value = "Nenhuma fala reconhecida na gravação."
                        } else {
                            transcribedVoiceDraftFlow.value = transcript
                        }
                    }
                    .onFailure { err ->
                        busyNoticeFlow.value = "Falha na transcrição Whisper: ${err.message}"
                    }
            }
        } else {
            voiceMgr.startRecording()
                .onFailure { err ->
                    busyNoticeFlow.value = err.message
                }
        }
    }

    fun consumeTranscribedVoiceDraft() {
        transcribedVoiceDraftFlow.value = null
    }

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
        viewModelScope.launch {
            searchResultsFlow.value = if (query.isBlank()) emptyList() else conversationManager.searchMessages(query)
        }
    }

    fun toggleThinkingMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository?.updateSettings(enableThinkingMode = enabled)
        }
    }

    fun resolveApproval(approvalId: String, approved: Boolean) {
        viewModelScope.launch {
            agentRuntime.resolvePendingApproval(approvalId, approved)
        }
    }

    fun cancelGeneration() {
        viewModelScope.launch {
            agentRuntime.cancelActiveGeneration()
            activeSubmitJob?.cancel()
            activeSubmitJob = null
        }
    }

    fun createNewConversation() {
        viewModelScope.launch {
            val created = conversationManager.createConversation()
            selectedConversationId.value = created.id
            busyNoticeFlow.value = null
            agentRuntime.dismissBanner()
        }
    }

    fun selectConversation(conversationId: String) {
        selectedConversationId.value = conversationId
        busyNoticeFlow.value = null
        agentRuntime.dismissBanner()
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            conversationManager.deleteConversation(conversationId)
            if (selectedConversationId.value == conversationId) {
                selectedConversationId.value = null
            }
        }
    }

    fun dismissBanner() {
        busyNoticeFlow.value = null
        agentRuntime.dismissBanner()
    }

    private data class RuntimeBundle(
        val engineDiag: com.example.inference.EngineDiagnostics,
        val processingState: AgentProcessingState,
        val busyNotice: String?,
        val activeModel: LocalModelEntity?,
        val approvals: List<PendingApprovalEntity>,
    )

    private data class ExtrasBundle(
        val searchQuery: String,
        val searchResults: List<MessageEntity>,
        val attName: String?,
        val attText: String?,
        val thinkingEnabled: Boolean,
    )
}
