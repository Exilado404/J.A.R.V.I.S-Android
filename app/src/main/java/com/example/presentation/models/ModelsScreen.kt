package com.example.presentation.models

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.LocalModelEntity
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsScreen(
    uiState: ModelsUiState,
    onImportUri: (Uri) -> Unit,
    onCancelImport: () -> Unit,
    onSelectActive: (String) -> Unit,
    onLoadActiveModel: () -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteManagedModel: (String) -> Unit,
    onImportWhisperUri: (Uri) -> Unit = {},
    onSelectWhisperModel: (String) -> Unit = {},
    onDeleteWhisperModel: (String) -> Unit = {},
    onImportOnnxUri: (Uri) -> Unit = {},
    onDeleteOnnxModel: (String) -> Unit = {},
    onImportPiperUris: (List<Uri>) -> Unit = {},
    onSelectPiperVoice: (String) -> Unit = {},
    onDeletePiperVoice: (String) -> Unit = {},
    onTestSpeakPiper: () -> Unit = {},
    onStopPiper: () -> Unit = {},
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportUri(uri)
    }
    val whisperPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportWhisperUri(uri)
    }
    val onnxPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportOnnxUri(uri)
    }
    val piperPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onImportPiperUris(uris)
    }
    var pendingDelete by remember { mutableStateOf<LocalModelEntity?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Modelos Locais (GGUF)", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Importação por streaming SAF + validação real de cabeçalho GGUF",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(
                onClick = { filePicker.launch(arrayOf("*/*")) },
                enabled = !uiState.importProgress.isRunning,
                modifier = Modifier.testTag("import_gguf_button"),
            ) {
                Icon(Icons.Filled.FileOpen, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Importar GGUF")
            }
        }

        Spacer(Modifier.height(10.dp))

        if (uiState.importProgress.isRunning) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Importando modelo: ${uiState.importProgress.percent}% (${uiState.importProgress.bytesCopiedMb}/${uiState.importProgress.totalMb} MB)",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    LinearProgressIndicator(
                        progress = { uiState.importProgress.percent / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        OutlinedButton(onClick = onCancelImport) {
                            Icon(Icons.Filled.StopCircle, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Cancelar")
                        }
                    }
                }
            }
        }

        val notice = uiState.statusNotice ?: uiState.importProgress.message
        if (!notice.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(notice, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismissNotice) { Text("OK") }
                }
            }
        }

        // Cartão do Motor + RAM Real
        uiState.engineDiagnostics?.let { diag ->
            Card(
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Motor: ${diag.state.labelPtBr} (${diag.engineName})", style = MaterialTheme.typography.titleSmall)
                    }
                    uiState.hardwareSnapshot?.let { hw ->
                        val ramText = if (hw.availableRamMb != null && hw.totalRamMb != null) {
                            "${hw.availableRamMb} MB livres de ${hw.totalRamMb} MB"
                        } else "Indisponível"
                        Text("RAM do sistema: $ramText • Térmico: ${hw.thermalStatusLabel}", style = MaterialTheme.typography.bodySmall)
                    }
                    uiState.ramAdvisory?.let { advisoryText ->
                        Text(
                            text = advisoryText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (advisoryText.startsWith("Aviso")) {
                                MaterialTheme.colorScheme.secondary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    uiState.resourceSnapshot?.let { res ->
                        val loadedParts = listOfNotNull(
                            if (res.qwenLoaded) "Qwen3.5" else null,
                            if (res.whisperLoaded) "Whisper" else null,
                            if (res.piperLoaded) "Piper" else null,
                        )
                        Text(
                            text = "Motores em RAM: ${if (loadedParts.isEmpty()) "nenhum" else loadedParts.joinToString(", ")}" +
                                (res.lastEvictionNote?.let { " • $it" } ?: ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onLoadActiveModel,
                            enabled = uiState.activeModel != null && !uiState.isLoadingEngine,
                            modifier = Modifier.testTag("load_active_model_button"),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(if (uiState.isLoadingEngine) "Carregando…" else "Carregar no Motor")
                        }
                        if (diag.isModelLoaded) {
                            OutlinedButton(onClick = onUnloadModel) {
                                Text("Descarregar")
                            }
                        }
                    }
                }
            }
        }

        LazyColumn(
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize().testTag("models_list"),
        ) {
            if (uiState.models.isEmpty()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Nenhum modelo GGUF importado", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Toque em \"Importar GGUF\" e selecione o arquivo Qwen3.5-4B Q4_K_M (.gguf) na pasta Downloads. O aplicativo copia para área interna gerenciada, verifica SHA-256 e valida o cabeçalho GGUF.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            } else {
                items(uiState.models, key = { it.id }) { model ->
                    val sizeGb = String.format(Locale.US, "%.2f GB", model.sizeBytes / (1024.0 * 1024.0 * 1024.0))
                    Card(
                        border = BorderStroke(
                            if (model.isActiveDefault) 2.dp else 1.dp,
                            if (model.isActiveDefault) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                        ),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(model.displayName, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "${model.architecture} • ${model.quantizationLabel} • $sizeGb",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { pendingDelete = model }) {
                                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Remover cópia gerenciada")
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                AssistChip(
                                    onClick = {},
                                    label = { Text(if (model.isRuntimeCompatible) "Compatível ARM64" else "Incompatível / Atenção") },
                                )
                                AssistChip(
                                    onClick = {},
                                    label = { Text("Estado: ${model.importState.labelPtBr}") },
                                )
                                if (model.supportsThinkingHint) {
                                    AssistChip(onClick = {}, label = { Text("Suporta Thinking") })
                                }
                            }
                            Text(
                                "SHA-256: ${model.sha256.take(24)}…",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                model.compatibilityNote,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (model.isActiveDefault) {
                                    AssistChip(
                                        onClick = {},
                                        leadingIcon = { Icon(Icons.Filled.CheckCircle, contentDescription = null) },
                                        label = { Text("Modelo padrão ativo") },
                                    )
                                } else {
                                    FilledTonalButton(onClick = { onSelectActive(model.id) }) {
                                        Icon(Icons.Filled.DownloadDone, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Usar como Padrão")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Seção Whisper Offline (.bin)
            item {
                Card(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Voz Offline • Whisper (.bin)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "whisper-android • ${uiState.whisperState.models.size} modelo(s) importado(s)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                onClick = { whisperPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.testTag("import_whisper_button"),
                            ) {
                                Text("Importar .bin")
                            }
                        }
                        uiState.whisperState.models.forEach { wModel ->
                            val isActive = wModel.absolutePath == uiState.whisperState.activeModelPath
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(wModel.fileName, style = MaterialTheme.typography.bodyMedium)
                                    Text("${wModel.sizeBytes / (1024L * 1024L)} MB", style = MaterialTheme.typography.labelSmall)
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (isActive) {
                                        AssistChip(onClick = {}, label = { Text("Ativo") })
                                    } else {
                                        TextButton(onClick = { onSelectWhisperModel(wModel.absolutePath) }) { Text("Usar") }
                                    }
                                    IconButton(onClick = { onDeleteWhisperModel(wModel.absolutePath) }) {
                                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Remover modelo Whisper")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Seção Piper TTS Offline (.onnx + .onnx.json)
            item {
                val piper = uiState.piperState
                Card(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Síntese de Voz Offline • Piper TTS", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "${piper.voices.size} voz(es) • selecione os arquivos .onnx e .onnx.json juntos",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                onClick = { piperPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.testTag("import_piper_button"),
                            ) {
                                Icon(Icons.Filled.RecordVoiceOver, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Importar Voz")
                            }
                        }
                        piper.voices.forEach { voice ->
                            val isActive = voice.onnxPath == piper.activeVoicePath
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(voice.voiceName, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "${voice.onnxSizeBytes / (1024L * 1024L)} MB • ${voice.languageCode ?: "pt-br"} • " +
                                            if (voice.hasConfigJson) "${voice.sampleRate ?: 22050} Hz" else "Falta .onnx.json",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (voice.hasConfigJson) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if (isActive) {
                                        AssistChip(onClick = {}, label = { Text("Ativa") })
                                    } else {
                                        TextButton(onClick = { onSelectPiperVoice(voice.onnxPath) }) { Text("Usar") }
                                    }
                                    IconButton(onClick = { onDeletePiperVoice(voice.onnxPath) }) {
                                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Remover voz Piper")
                                    }
                                }
                            }
                        }
                        if (piper.voices.any { it.hasConfigJson }) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (piper.isSpeaking) {
                                    OutlinedButton(onClick = onStopPiper) {
                                        Icon(Icons.Filled.Stop, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Parar Fala")
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = onTestSpeakPiper,
                                        modifier = Modifier.testTag("test_piper_speak_button"),
                                    ) {
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Testar Voz Piper")
                                    }
                                }
                            }
                        }
                        piper.lastError?.let { err ->
                            Text(err, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // Seção ONNX Runtime Local (.onnx)
            item {
                val onnx = uiState.onnxStatus
                Card(
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("ONNX Runtime Local (.onnx)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (onnx?.runtimeAvailable == true) {
                                        "Runtime v${onnx.runtimeVersion} ativo • ${onnx.models.size} modelo(s)"
                                    } else {
                                        onnx?.runtimeVersion ?: "Verificando ONNX Runtime…"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(
                                onClick = { onnxPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.testTag("import_onnx_button"),
                            ) {
                                Text("Importar .onnx")
                            }
                        }
                        onnx?.models.orEmpty().forEach { oModel ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(oModel.fileName, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "Entradas: ${oModel.inputNames.joinToString(", ").ifBlank { "-" }} • Saídas: ${oModel.outputNames.joinToString(", ").ifBlank { "-" }}",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                                IconButton(onClick = { onDeleteOnnxModel(oModel.absolutePath) }) {
                                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Remover modelo ONNX")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val del = pendingDelete
    if (del != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remover cópia gerenciada?") },
            text = { Text("Isso apagará apenas a cópia interna de '${del.displayName}' em filesDir/models. Seu arquivo original na pasta externa não será alterado.") },
            confirmButton = {
                TextButton(onClick = { onDeleteManagedModel(del.id); pendingDelete = null }) { Text("Remover") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancelar") }
            },
        )
    }
}
