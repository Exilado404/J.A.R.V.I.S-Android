package com.example.presentation.memory

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesomeMotion
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryEntity
import com.example.data.local.entity.MemoryScope

@Composable
fun MemoryScreen(
    uiState: MemoryUiState,
    onSearchChange: (String) -> Unit,
    onCategoryFilterChange: (MemoryCategory?) -> Unit,
    onScopeFilterChange: (MemoryScope?) -> Unit,
    onCreateMemory: (MemoryCategory, String, String, MemoryScope, String, Int) -> Unit,
    onUpdateMemory: (Long, MemoryCategory, String, String, MemoryScope, String, Int) -> Unit,
    onDeleteMemory: (Long) -> Unit,
    onOpenHistory: (MemoryEntity) -> Unit = {},
    onCloseHistory: () -> Unit = {},
    onCompactSummaries: () -> Unit = {},
    onDismissCompactionMessage: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var editingMemory by remember { mutableStateOf<MemoryEntity?>(null) }
    var pendingDeleteMemory by remember { mutableStateOf<MemoryEntity?>(null) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                modifier = Modifier.testTag("create_memory_fab"),
            ) { Icon(Icons.Filled.Add, contentDescription = "Nova memória") }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Memória Persistente", style = MaterialTheme.typography.headlineMedium)
                    if (uiState.conflictCount > 0) {
                        Text(
                            "${uiState.conflictCount} conflito(s) aguardando resolução em Sincronização.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                OutlinedButton(onClick = onCompactSummaries, modifier = Modifier.testTag("compact_memories_button")) {
                    Icon(Icons.Filled.AutoAwesomeMotion, contentDescription = null)
                    Text(" Compactar")
                }
            }

            if (!uiState.compactionMessage.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(uiState.compactionMessage, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = onDismissCompactionMessage) { Text("OK") }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchChange,
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                placeholder = { Text("Buscar por título, conteúdo ou tags…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("memory_search_input"),
            )
            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(selected = uiState.selectedCategory == null, onClick = { onCategoryFilterChange(null) }, label = { Text("Todas categorias") })
                MemoryCategory.entries.forEach { category ->
                    FilterChip(selected = uiState.selectedCategory == category, onClick = { onCategoryFilterChange(category) }, label = { Text(category.labelPtBr) })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(selected = uiState.selectedScope == null, onClick = { onScopeFilterChange(null) }, label = { Text("Todos escopos") })
                MemoryScope.entries.forEach { scope ->
                    FilterChip(selected = uiState.selectedScope == scope, onClick = { onScopeFilterChange(scope) }, label = { Text(scope.labelPtBr) })
                }
            }

            Spacer(Modifier.height(10.dp))

            if (uiState.memories.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Nenhum registro de memória encontrado.", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Memórias LOCAL_ONLY nunca saem do aparelho; PRIVATE nunca entram no contexto automático do modelo; SHARED participam do sync E2EE.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 84.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.testTag("memory_list"),
                ) {
                    items(uiState.memories, key = { it.id }) { memory ->
                        MemoryCard(
                            memory = memory,
                            onHistory = { onOpenHistory(memory) },
                            onEdit = { editingMemory = memory },
                            onDelete = { pendingDeleteMemory = memory },
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        MemoryEditorDialog(
            initial = null,
            onDismiss = { showCreateDialog = false },
            onSave = { cat, title, content, scope, tags, importance ->
                onCreateMemory(cat, title, content, scope, tags, importance)
                showCreateDialog = false
            },
        )
    }

    val toEdit = editingMemory
    if (toEdit != null) {
        MemoryEditorDialog(
            initial = toEdit,
            onDismiss = { editingMemory = null },
            onSave = { cat, title, content, scope, tags, importance ->
                onUpdateMemory(toEdit.id, cat, title, content, scope, tags, importance)
                editingMemory = null
            },
        )
    }

    val toDelete = pendingDeleteMemory
    if (toDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteMemory = null },
            title = { Text("Excluir memória?") },
            text = { Text("Esta ação removerá permanentemente \"${toDelete.title}\" do armazenamento local.") },
            confirmButton = {
                TextButton(
                    onClick = { onDeleteMemory(toDelete.id); pendingDeleteMemory = null },
                    modifier = Modifier.testTag("confirm_delete_memory_button"),
                ) { Text("Excluir") }
            },
            dismissButton = { TextButton(onClick = { pendingDeleteMemory = null }) { Text("Cancelar") } },
        )
    }

    if (uiState.historyTargetTitle != null) {
        AlertDialog(
            onDismissRequest = onCloseHistory,
            title = { Text("Histórico: ${uiState.historyTargetTitle}") },
            text = {
                if (uiState.historyForSelected.isEmpty()) {
                    Text("Nenhuma versão anterior gravada para este registro ainda.")
                } else {
                    LazyColumn(modifier = Modifier.height(300.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(uiState.historyForSelected, key = { it.id }) { h ->
                            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("v${h.version} • ${h.changeReason}", style = MaterialTheme.typography.labelMedium)
                                    Text(h.content, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onCloseHistory) { Text("Fechar") } },
        )
    }
}

@Composable
private fun MemoryCard(
    memory: MemoryEntity,
    onHistory: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().testTag("memory_card_${memory.id}"),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(memory.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Row {
                    IconButton(onClick = onHistory) { Icon(Icons.Filled.History, contentDescription = "Histórico de versões") }
                    IconButton(onClick = onEdit, modifier = Modifier.testTag("edit_memory_${memory.id}")) {
                        Icon(Icons.Filled.Edit, contentDescription = "Editar memória")
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.testTag("delete_memory_${memory.id}")) {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Excluir memória")
                    }
                }
            }
            Text(memory.content, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = {}, label = { Text(memory.category.labelPtBr) })
                AssistChip(onClick = {}, label = { Text(memory.scope.labelPtBr) })
                AssistChip(onClick = {}, label = { Text("Sync: ${memory.syncState.labelPtBr}") })
                AssistChip(onClick = {}, label = { Text("v${memory.version} • Imp ${memory.importance}") })
            }
            if (memory.tags.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text("Tags: ${memory.tags}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryEditorDialog(
    initial: MemoryEntity?,
    onDismiss: () -> Unit,
    onSave: (MemoryCategory, String, String, MemoryScope, String, Int) -> Unit,
) {
    var category by remember(initial) { mutableStateOf(initial?.category ?: MemoryCategory.KNOWLEDGE) }
    var title by remember(initial) { mutableStateOf(initial?.title ?: "") }
    var content by remember(initial) { mutableStateOf(initial?.content ?: "") }
    var scope by remember(initial) { mutableStateOf(initial?.scope ?: MemoryScope.LOCAL_ONLY) }
    var tags by remember(initial) { mutableStateOf(initial?.tags ?: "") }
    var importance by remember(initial) { mutableIntStateOf(initial?.importance ?: 3) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Nova memória" else "Editar memória") },
        text = {
            LazyColumn(modifier = Modifier.height(380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Título") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("memory_title_input")) }
                item { OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("Conteúdo") }, maxLines = 4, modifier = Modifier.fillMaxWidth().testTag("memory_content_input")) }
                item { OutlinedTextField(value = tags, onValueChange = { tags = it }, label = { Text("Tags (separadas por vírgula)") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
                item {
                    Text("Categoria", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MemoryCategory.entries.forEach { cat -> FilterChip(selected = category == cat, onClick = { category = cat }, label = { Text(cat.labelPtBr) }) }
                    }
                }
                item {
                    Text("Escopo", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MemoryScope.entries.forEach { sc -> FilterChip(selected = scope == sc, onClick = { scope = sc }, label = { Text(sc.labelPtBr) }) }
                    }
                }
                item {
                    Text("Importância (1 a 5): $importance", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (1..5).forEach { lvl -> FilterChip(selected = importance == lvl, onClick = { importance = lvl }, label = { Text("$lvl") }) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(category, title, content, scope, tags, importance) }, enabled = title.isNotBlank() && content.isNotBlank(), modifier = Modifier.testTag("save_memory_button")) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
