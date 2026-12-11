package com.example.presentation.files

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.files.SafDocumentItem

@Composable
fun FilesScreen(
    uiState: FilesUiState,
    onAuthorizeTree: (Uri) -> Unit,
    onSelectTree: (com.example.data.local.entity.SafGrantEntity) -> Unit,
    onRevokeTree: (String) -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onOpenFolder: (SafDocumentItem) -> Unit,
    onSearchChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onReadPreview: (SafDocumentItem) -> Unit,
    onDismissPreview: () -> Unit,
    onCreateDirectory: (String) -> Unit,
    onCreateFile: (String, String) -> Unit,
    onRenameItem: (SafDocumentItem, String) -> Unit,
    onDuplicateCopy: (SafDocumentItem) -> Unit,
    onDeleteItem: (SafDocumentItem) -> Unit,
    onDismissStatus: () -> Unit,
    onIndexDocument: (SafDocumentItem) -> Unit = {},
    onDocIndexQueryChange: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) onAuthorizeTree(uri)
    }

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var renamingItem by remember { mutableStateOf<SafDocumentItem?>(null) }
    var deletingItem by remember { mutableStateOf<SafDocumentItem?>(null) }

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
                Text("Arquivos (SAF)", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Somente pastas autorizadas por você via Storage Access Framework",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(
                onClick = { treePicker.launch(null) },
                modifier = Modifier.testTag("saf_authorize_folder_button"),
            ) {
                Icon(Icons.Filled.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("Autorizar Pasta")
            }
        }

        Spacer(Modifier.height(8.dp))

        if (uiState.authorizedTrees.isEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Nenhuma pasta SAF autorizada", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Recomendação: no seletor do Android, navegue até Downloads e crie ou selecione a pasta \"JARVIS\" para organizar textos, projetos e exportações com segurança.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                uiState.authorizedTrees.forEach { grant ->
                    val selected = grant.uri == uiState.activeTree?.uri
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectTree(grant) },
                        label = { Text(grant.displayName) },
                    )
                }
                uiState.activeTree?.let { active ->
                    OutlinedButton(onClick = { onRevokeTree(active.uri) }) {
                        Text("Revogar pasta")
                    }
                }
            }
        }

        if (!uiState.statusMessage.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(uiState.statusMessage, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onDismissStatus) { Text("OK") }
                }
            }
        }

        if (uiState.indexedSources.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = uiState.docIndexQuery,
                onValueChange = onDocIndexQueryChange,
                leadingIcon = { Icon(Icons.Filled.FindInPage, contentDescription = null) },
                placeholder = { Text("Buscar conteúdo em ${uiState.indexedSources.size} doc(s) indexados (FTS4)…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("saf_doc_index_search_input"),
            )
            if (uiState.docSearchHits.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "Trechos encontrados (${uiState.docSearchHits.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        uiState.docSearchHits.take(4).forEach { hit ->
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Text(
                                        "${hit.documentName} • ${hit.citationLabel}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        hit.snippet,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (uiState.activeTree != null) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                uiState.breadcrumbs.forEachIndexed { idx, crumb ->
                    AssistChip(onClick = { onNavigateBreadcrumb(idx) }, label = { Text(crumb.label) })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = onSearchChange,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    placeholder = { Text("Buscar arquivo nesta pasta…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("saf_search_input"),
                )
                IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, contentDescription = "Atualizar") }
                IconButton(onClick = { showNewFolderDialog = true }, modifier = Modifier.testTag("saf_new_folder_button")) {
                    Icon(Icons.Filled.CreateNewFolder, contentDescription = "Nova pasta")
                }
                IconButton(onClick = { showNewFileDialog = true }, modifier = Modifier.testTag("saf_new_file_button")) {
                    Icon(Icons.Filled.NoteAdd, contentDescription = "Novo arquivo")
                }
            }

            Spacer(Modifier.height(8.dp))

            LazyColumn(
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().testTag("saf_files_list"),
            ) {
                items(uiState.items, key = { it.uri }) { item ->
                    val indexedSource = uiState.indexedSources[item.uri]
                    Card(
                        onClick = { if (item.isDirectory) onOpenFolder(item) else onReadPreview(item) },
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = if (item.isDirectory) Icons.Filled.Folder else Icons.Filled.Description,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    buildString {
                                        append(if (item.isDirectory) "Pasta" else "${item.sizeBytes} bytes")
                                        if (indexedSource != null) {
                                            append(" • Indexado (${indexedSource.totalChunks} trechos)")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (indexedSource != null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!item.isDirectory) {
                                IconButton(
                                    onClick = { onIndexDocument(item) },
                                    modifier = Modifier.testTag("saf_index_doc_${item.name}"),
                                ) {
                                    Icon(Icons.Filled.FindInPage, contentDescription = "Indexar documento (FTS4)")
                                }
                                IconButton(onClick = { onDuplicateCopy(item) }) {
                                    Icon(Icons.Filled.ContentCopy, contentDescription = "Copiar arquivo")
                                }
                            }
                            IconButton(onClick = { renamingItem = item }) {
                                Icon(Icons.Filled.DriveFileRenameOutline, contentDescription = "Renomear")
                            }
                            IconButton(onClick = { deletingItem = item }) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Excluir")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNewFolderDialog) {
        SimpleTextInputDialog(
            title = "Criar subpasta",
            label = "Nome da pasta",
            onDismiss = { showNewFolderDialog = false },
            onConfirm = { name -> onCreateDirectory(name); showNewFolderDialog = false },
        )
    }

    if (showNewFileDialog) {
        NewSafFileDialog(
            onDismiss = { showNewFileDialog = false },
            onConfirm = { name, body -> onCreateFile(name, body); showNewFileDialog = false },
        )
    }

    val toRename = renamingItem
    if (toRename != null) {
        SimpleTextInputDialog(
            title = "Renomear '${toRename.name}'",
            label = "Novo nome",
            initial = toRename.name,
            onDismiss = { renamingItem = null },
            onConfirm = { name -> onRenameItem(toRename, name); renamingItem = null },
        )
    }

    val toDelete = deletingItem
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { deletingItem = null },
            title = { Text("Confirmar exclusão SAF") },
            text = { Text("Excluir permanentemente '${toDelete.name}' da pasta autorizada?") },
            confirmButton = {
                TextButton(onClick = { onDeleteItem(toDelete); deletingItem = null }) { Text("Excluir") }
            },
            dismissButton = {
                TextButton(onClick = { deletingItem = null }) { Text("Cancelar") }
            },
        )
    }

    if (uiState.previewFileTitle != null && uiState.previewFileContent != null) {
        AlertDialog(
            onDismissRequest = onDismissPreview,
            title = { Text(uiState.previewFileTitle) },
            text = {
                LazyColumn(modifier = Modifier.height(320.dp)) {
                    item {
                        Text(
                            text = uiState.previewFileContent.ifBlank { "(arquivo vazio)" },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismissPreview) { Text("Fechar") } },
        )
    }
}

@Composable
private fun SimpleTextInputDialog(
    title: String,
    label: String,
    initial: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember(initial) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value) }, enabled = value.isNotBlank()) { Text("Confirmar") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}

@Composable
private fun NewSafFileDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf("nota.txt") }
    var body by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Novo arquivo SAF") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Nome do arquivo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Conteúdo") }, maxLines = 6, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, body) }, enabled = name.isNotBlank()) { Text("Criar") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}
