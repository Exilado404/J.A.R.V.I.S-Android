package com.example.presentation.chat

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.agent.AgentProcessingState
import com.example.data.local.entity.MessageEntity
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.MessageStatus
import com.example.inference.EngineState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(
    uiState: ChatUiState,
    onSendMessage: (String) -> Unit,
    onAttachUri: (Uri, String) -> Unit = { _, _ -> },
    onClearAttachment: () -> Unit = {},
    onToggleVoiceRecording: () -> Unit = {},
    onCancelVoiceRecording: () -> Unit = {},
    onConsumeVoiceDraft: () -> Unit = {},
    onSpeakText: (String) -> Unit = {},
    onStopSpeaking: () -> Unit = {},
    onToggleAutoSpeak: (Boolean) -> Unit = {},
    onTranslateMessage: (String, String) -> Unit = { _, _ -> },
    onSearchQueryChange: (String) -> Unit = {},
    onToggleThinking: (Boolean) -> Unit = {},
    onResolveApproval: (String, Boolean) -> Unit = { _, _ -> },
    onCancelGeneration: () -> Unit,
    onNewConversation: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var draft by rememberSaveable { mutableStateOf("") }
    var showConversationsDialog by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.transcribedVoiceDraft) {
        val voiceText = uiState.transcribedVoiceDraft
        if (!voiceText.isNullOrBlank()) {
            draft = if (draft.isBlank()) voiceText else "${draft.trimEnd()} $voiceText"
            onConsumeVoiceDraft()
        }
    }

    val attachPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            onAttachUri(uri, "documento")
        }
    }

    val photoOcrPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            onAttachUri(uri, "imagem_ocr.jpg")
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            onToggleVoiceRecording()
        }
    }

    // Smart bottom-only auto-scroll: só rola se já estiver próximo do fim para não puxar usuário lendo histórico
    val shouldAutoScroll by remember {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= (listState.layoutInfo.totalItemsCount - 2).coerceAtLeast(0)
        }
    }
    LaunchedEffect(uiState.messages.size, uiState.messages.lastOrNull()?.content?.length) {
        if (uiState.messages.isNotEmpty() && shouldAutoScroll) {
            listState.animateScrollToItem(uiState.messages.lastIndex)
        }
    }

    val isProcessing = uiState.processingState is AgentProcessingState.CheckingEngine ||
        uiState.processingState is AgentProcessingState.Generating ||
        uiState.processingState is AgentProcessingState.RunningTool

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        // Barra de contexto da conversa + modelo ativo + busca
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = uiState.activeConversation?.title ?: "J.A.R.V.I.S.",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Motor: ${uiState.engineState.labelPtBr}" +
                            (uiState.activeModel?.let { " • ${it.displayName}" } ?: ""),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (uiState.engineState == EngineState.READY) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.secondary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chat_engine_state_label"),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (uiState.hasPiperVoice) {
                        FilterChip(
                            selected = uiState.autoSpeakEnabled,
                            onClick = { onToggleAutoSpeak(!uiState.autoSpeakEnabled) },
                            leadingIcon = { Icon(Icons.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Voz") },
                            modifier = Modifier.testTag("auto_speak_chip"),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    if (uiState.activeModel?.supportsThinkingHint == true) {
                        FilterChip(
                            selected = uiState.thinkingEnabled,
                            onClick = { onToggleThinking(!uiState.thinkingEnabled) },
                            leadingIcon = { Icon(Icons.Filled.Psychology, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Think") },
                        )
                    }
                    IconButton(onClick = { showSearchBar = !showSearchBar }) {
                        Icon(Icons.Filled.Search, contentDescription = "Buscar no histórico")
                    }
                    IconButton(
                        onClick = { showConversationsDialog = true },
                        modifier = Modifier.testTag("open_conversations_button"),
                    ) { Icon(Icons.Filled.Forum, contentDescription = "Selecionar conversa") }
                    IconButton(
                        onClick = onNewConversation,
                        modifier = Modifier.testTag("new_conversation_button"),
                    ) { Icon(Icons.Filled.AddComment, contentDescription = "Nova conversa") }
                }
            }
        }

        AnimatedVisibility(visible = showSearchBar) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Buscar em todas as mensagens salvas…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Cartões de aprovação pendente (Nivel 2/3)
        uiState.pendingApprovals.forEach { approval ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("pending_approval_card_${approval.id}"),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Aprovação Necessária • ${approval.toolName}", style = MaterialTheme.typography.titleSmall)
                    Text(approval.summaryPtBr, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onResolveApproval(approval.id, true) }) { Text("Aprovar e Executar") }
                        OutlinedButton(onClick = { onResolveApproval(approval.id, false) }) { Text("Negar") }
                    }
                }
            }
        }

        AnimatedVisibility(visible = isProcessing) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val label = when (val st = uiState.processingState) {
                            is AgentProcessingState.CheckingEngine -> "Verificando motor local…"
                            is AgentProcessingState.RunningTool -> "Executando ferramenta: ${st.toolName} (passo ${st.step})…"
                            else -> "Processando resposta local…"
                        }
                        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                        FilledTonalButton(
                            onClick = onCancelGeneration,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                            modifier = Modifier.testTag("cancel_generation_button"),
                        ) {
                            Icon(Icons.Filled.StopCircle, contentDescription = "Cancelar", modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cancelar")
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        when (val state = uiState.processingState) {
            is AgentProcessingState.EngineUnavailable -> StatusNoticeCard(
                icon = Icons.Filled.WarningAmber,
                title = "Motor local indisponível",
                body = "${state.reason} Sua mensagem foi salva no histórico local sem resposta simulada.",
                isError = false,
                onDismiss = onDismissBanner,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("engine_unavailable_banner"),
            )
            is AgentProcessingState.Error -> StatusNoticeCard(
                icon = Icons.Filled.ErrorOutline,
                title = "Falha no processamento (${state.errorCode ?: "ERRO"})",
                body = state.message,
                isError = true,
                onDismiss = onDismissBanner,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("chat_error_banner"),
            )
            else -> Unit
        }

        if (!uiState.busyNotice.isNullOrBlank()) {
            StatusNoticeCard(
                icon = Icons.Filled.WarningAmber,
                title = "Agente ocupado",
                body = uiState.busyNotice,
                isError = false,
                onDismiss = onDismissBanner,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("chat_busy_banner"),
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val displayList = if (uiState.searchQuery.isNotBlank()) uiState.searchResults else uiState.messages
            if (displayList.isEmpty()) {
                EmptyChatState(
                    engineState = uiState.engineState,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize().testTag("chat_message_list"),
                ) {
                    items(displayList, key = { it.id }) { message ->
                        MessageBubble(
                            message = message,
                            canSpeak = uiState.hasPiperVoice && message.content.isNotBlank(),
                            isSpeaking = uiState.isSpeakingTts,
                            canTranslate = uiState.engineState == EngineState.READY && message.content.isNotBlank(),
                            onSpeak = { onSpeakText(message.content) },
                            onStopSpeak = onStopSpeaking,
                            onTranslate = { onTranslateMessage(message.content, "Português (BR)") },
                        )
                    }
                }
            }
        }

        if (uiState.isRecordingVoice || uiState.isTranscribingVoice) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistChip(
                    onClick = {},
                    modifier = Modifier.weight(1f),
                    label = {
                        Text(
                            if (uiState.isRecordingVoice) {
                                "Gravando áudio offline (toque Parar para transcrever)…"
                            } else {
                                "Transcrevendo fala localmente (Whisper)…"
                            },
                        )
                    },
                )
                OutlinedButton(
                    onClick = onCancelVoiceRecording,
                    modifier = Modifier.testTag("cancel_voice_button"),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Cancelar voz", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Cancelar")
                }
            }
        }

        if (uiState.attachmentName != null) {
            AssistChip(
                onClick = onClearAttachment,
                label = { Text("Anexo: ${uiState.attachmentName} (toque para remover)") },
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = { attachPicker.launch(arrayOf("*/*")) },
                modifier = Modifier.testTag("attach_document_button"),
            ) {
                Icon(Icons.Filled.AttachFile, contentDescription = "Anexar PDF, Office ou texto")
            }
            IconButton(
                onClick = {
                    photoOcrPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
                modifier = Modifier.testTag("ocr_image_button"),
            ) {
                Icon(Icons.Filled.ImageSearch, contentDescription = "Extrair texto de imagem (OCR)")
            }
            IconButton(
                onClick = {
                    val hasMic = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (hasMic) {
                        onToggleVoiceRecording()
                    } else {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                enabled = !uiState.isTranscribingVoice,
                modifier = Modifier.testTag("voice_mic_button"),
            ) {
                Icon(
                    imageVector = if (uiState.isRecordingVoice) Icons.Filled.Stop else Icons.Filled.Mic,
                    contentDescription = if (uiState.isRecordingVoice) "Parar gravação e transcrever" else "Falar (Whisper offline)",
                    tint = if (uiState.isRecordingVoice) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = { Text("Digite uma mensagem ou instrução…") },
                maxLines = 5,
                modifier = Modifier.weight(1f).testTag("chat_message_input"),
            )
            FilledIconButton(
                onClick = {
                    val toSend = draft
                    draft = ""
                    onSendMessage(toSend)
                },
                enabled = draft.isNotBlank() && !isProcessing,
                modifier = Modifier.size(52.dp).testTag("send_message_button"),
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Enviar mensagem")
            }
        }
    }

    if (showConversationsDialog) {
        AlertDialog(
            onDismissRequest = { showConversationsDialog = false },
            title = { Text("Conversas salvas (${uiState.conversations.size})") },
            text = {
                if (uiState.conversations.isEmpty()) {
                    Text("Nenhuma conversa registrada no banco local.")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.height(280.dp)) {
                        items(uiState.conversations, key = { it.id }) { conv ->
                            val isSelected = conv.id == uiState.activeConversation?.id
                            Surface(
                                onClick = {
                                    onSelectConversation(conv.id)
                                    showConversationsDialog = false
                                },
                                shape = MaterialTheme.shapes.small,
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(conv.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(formatTimestamp(conv.updatedAt), style = MaterialTheme.typography.labelSmall)
                                    }
                                    IconButton(onClick = { onDeleteConversation(conv.id) }) {
                                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Excluir conversa")
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onNewConversation(); showConversationsDialog = false }) { Text("Nova conversa") }
            },
            dismissButton = { TextButton(onClick = { showConversationsDialog = false }) { Text("Fechar") } },
        )
    }
}

@Composable
private fun EmptyChatState(engineState: EngineState, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.widthIn(max = 380.dp).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("J.A.R.V.I.S.", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Text(
            "Assistente local autônomo com Qwen3.5 via llama.cpp, ferramentas SAF, pesquisa web e memória persistente.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        AssistChip(onClick = {}, label = { Text("Motor de IA: ${engineState.labelPtBr}") })
    }
}

@Composable
private fun MessageBubble(
    message: MessageEntity,
    canSpeak: Boolean = false,
    isSpeaking: Boolean = false,
    canTranslate: Boolean = false,
    onSpeak: () -> Unit = {},
    onStopSpeak: () -> Unit = {},
    onTranslate: () -> Unit = {},
) {
    val isUser = message.role == MessageRole.USER
    val containerColor = when (message.role) {
        MessageRole.USER -> MaterialTheme.colorScheme.primaryContainer
        MessageRole.ASSISTANT -> MaterialTheme.colorScheme.surfaceVariant
        MessageRole.SYSTEM, MessageRole.DIAGNOSTIC -> MaterialTheme.colorScheme.secondaryContainer
    }
    val roleLabel = when (message.role) {
        MessageRole.USER -> "Você"
        MessageRole.ASSISTANT -> "J.A.R.V.I.S."
        MessageRole.SYSTEM -> "Sistema"
        MessageRole.DIAGNOSTIC -> "Diagnóstico"
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
    ) {
        Surface(
            color = containerColor,
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp,
            ),
            modifier = Modifier.widthIn(max = 540.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(roleLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(formatTimestamp(message.createdAt), style = MaterialTheme.typography.labelSmall)
                    if (message.status != MessageStatus.SENT && message.status != MessageStatus.COMPLETED) {
                        Text("• ${message.status.name}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(Modifier.height(4.dp))
                val bodyText = message.content.ifBlank { "…" }
                if (isUser) {
                    Text(text = bodyText, style = MaterialTheme.typography.bodyLarge)
                } else {
                    MarkdownBlockText(markdown = bodyText)
                }
                if (!isUser && message.status == MessageStatus.COMPLETED && (canSpeak || canTranslate)) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (canSpeak) {
                            TextButton(
                                onClick = if (isSpeaking) onStopSpeak else onSpeak,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Icon(
                                    imageVector = if (isSpeaking) Icons.Filled.Stop else Icons.Filled.VolumeUp,
                                    contentDescription = if (isSpeaking) "Parar leitura" else "Ouvir com Piper TTS",
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (isSpeaking) "Parar" else "Ouvir", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (canTranslate) {
                            TextButton(
                                onClick = onTranslate,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Icon(Icons.Filled.Translate, contentDescription = "Traduzir offline com Qwen3.5", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Traduzir", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusNoticeCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    isError: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer

    Card(colors = CardDefaults.cardColors(containerColor = container, contentColor = content), modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(imageVector = icon, contentDescription = title)
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(2.dp))
                Text(text = body, style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Dispensar aviso") }
        }
    }
}

private fun formatTimestamp(epochMillis: Long): String =
    SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(epochMillis))
