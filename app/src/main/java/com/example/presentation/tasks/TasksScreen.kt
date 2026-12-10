package com.example.presentation.tasks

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.unit.dp
import com.example.data.local.dao.TaskWithSteps
import com.example.data.local.entity.TaskStatus
import com.example.data.local.entity.TaskStepStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TasksScreen(
    uiState: TasksUiState,
    onFilterChange: (TaskStatus?) -> Unit,
    onSelectTask: (String?) -> Unit,
    onCreateTask: (String, String, String) -> Unit,
    onUpdateTaskStatus: (String, TaskStatus, String) -> Unit,
    onAddStep: (String, String) -> Unit,
    onUpdateStepStatus: (String, TaskStepStatus) -> Unit,
    onDeleteTask: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCreateDialog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                modifier = Modifier.testTag("create_task_fab"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Nova tarefa")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                text = "Tarefas Locais",
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "Gerenciamento e verificação de tarefas ativos. Ferramentas destrutivas ou de modificação sempre exigem aprovação humana explícita.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = uiState.selectedStatusFilter == null,
                    onClick = { onFilterChange(null) },
                    label = { Text("Todas (${uiState.allTasks.size})") },
                )
                TaskStatus.entries.forEach { status ->
                    FilterChip(
                        selected = uiState.selectedStatusFilter == status,
                        onClick = { onFilterChange(status) },
                        label = { Text(status.labelPtBr) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (uiState.filteredTasks.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Nenhuma tarefa cadastrada neste filtro.",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Use o botão + para registrar objetivos e acompanhar seus estados no banco local.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 84.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.testTag("tasks_list"),
                ) {
                    items(uiState.filteredTasks, key = { it.task.id }) { item ->
                        TaskCard(
                            item = item,
                            onClick = { onSelectTask(item.task.id) },
                            onDelete = { onDeleteTask(item.task.id) },
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateTaskDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { title, objective, steps ->
                onCreateTask(title, objective, steps)
                showCreateDialog = false
            },
        )
    }

    val selected = uiState.selectedTask
    if (selected != null) {
        TaskDetailDialog(
            item = selected,
            onDismiss = { onSelectTask(null) },
            onUpdateStatus = { status, notes ->
                onUpdateTaskStatus(selected.task.id, status, notes)
            },
            onAddStep = { desc ->
                onAddStep(selected.task.id, desc)
            },
            onUpdateStepStatus = onUpdateStepStatus,
        )
    }
}

@Composable
private fun TaskCard(
    item: TaskWithSteps,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        onClick = onClick,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("task_card_${item.task.id}"),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = item.task.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Excluir tarefa")
                }
            }
            Text(
                text = item.task.objective,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistChip(
                    onClick = onClick,
                    label = { Text("${item.task.status.name} • ${item.task.status.labelPtBr}") },
                )
                Text(
                    text = "${item.steps.size} etapa(s)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CreateTaskDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, String, String) -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var objective by remember { mutableStateOf("") }
    var steps by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nova tarefa") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Título") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("task_title_input"),
                )
                OutlinedTextField(
                    value = objective,
                    onValueChange = { objective = it },
                    label = { Text("Objetivo") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth().testTag("task_objective_input"),
                )
                OutlinedTextField(
                    value = steps,
                    onValueChange = { steps = it },
                    label = { Text("Etapas iniciais (uma por linha)") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("task_steps_input"),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(title, objective, steps) },
                enabled = title.isNotBlank(),
                modifier = Modifier.testTag("save_task_button"),
            ) {
                Text("Salvar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskDetailDialog(
    item: TaskWithSteps,
    onDismiss: () -> Unit,
    onUpdateStatus: (TaskStatus, String) -> Unit,
    onAddStep: (String) -> Unit,
    onUpdateStepStatus: (String, TaskStepStatus) -> Unit,
) {
    var notes by remember(item.task.id) { mutableStateOf(item.task.notes) }
    var newStepText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.task.title) },
        text = {
            LazyColumn(
                modifier = Modifier.height(360.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Text(
                        text = item.task.objective,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Estado da tarefa:", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TaskStatus.entries.forEach { st ->
                            FilterChip(
                                selected = item.task.status == st,
                                onClick = { onUpdateStatus(st, notes) },
                                label = { Text(st.name) },
                                modifier = Modifier.testTag("task_status_${st.name}"),
                            )
                        }
                    }
                }
                item {
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        label = { Text("Observações locais") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(
                        onClick = { onUpdateStatus(item.task.status, notes) },
                    ) {
                        Text("Salvar observações")
                    }
                }
                item {
                    Text("Etapas (${item.steps.size})", style = MaterialTheme.typography.labelLarge)
                }
                items(item.steps.sortedBy { it.stepOrder }, key = { it.id }) { step ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${step.stepOrder}. ${step.description}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    text = step.status.labelPtBr,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            TextButton(
                                onClick = {
                                    val next = if (step.status == TaskStepStatus.COMPLETED) {
                                        TaskStepStatus.PENDING
                                    } else {
                                        TaskStepStatus.COMPLETED
                                    }
                                    onUpdateStepStatus(step.id, next)
                                },
                            ) {
                                Text(
                                    if (step.status == TaskStepStatus.COMPLETED) "Reabrir" else "Concluir",
                                )
                            }
                        }
                    }
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = newStepText,
                            onValueChange = { newStepText = it },
                            label = { Text("Nova etapa") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                onAddStep(newStepText)
                                newStepText = ""
                            },
                            enabled = newStepText.isNotBlank(),
                        ) {
                            Text("Adicionar")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Fechar") }
        },
    )
}
