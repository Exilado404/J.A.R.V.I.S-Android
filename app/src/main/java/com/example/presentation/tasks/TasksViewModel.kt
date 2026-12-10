package com.example.presentation.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.agent.TaskManager
import com.example.data.local.dao.TaskWithSteps
import com.example.data.local.entity.TaskStatus
import com.example.data.local.entity.TaskStepStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TasksUiState(
    val allTasks: List<TaskWithSteps> = emptyList(),
    val filteredTasks: List<TaskWithSteps> = emptyList(),
    val selectedStatusFilter: TaskStatus? = null,
    val selectedTaskId: String? = null,
) {
    val selectedTask: TaskWithSteps?
        get() = allTasks.firstOrNull { it.task.id == selectedTaskId }
}

class TasksViewModel(
    private val taskManager: TaskManager,
) : ViewModel() {

    private val statusFilter = MutableStateFlow<TaskStatus?>(null)
    private val selectedTaskId = MutableStateFlow<String?>(null)

    val uiState: StateFlow<TasksUiState> = combine(
        taskManager.observeTasks(),
        statusFilter,
        selectedTaskId,
    ) { tasks, filter, selectedId ->
        val filtered = if (filter == null) tasks else tasks.filter { it.task.status == filter }
        TasksUiState(
            allTasks = tasks,
            filteredTasks = filtered,
            selectedStatusFilter = filter,
            selectedTaskId = selectedId,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TasksUiState(),
    )

    fun setStatusFilter(status: TaskStatus?) {
        statusFilter.value = status
    }

    fun selectTask(taskId: String?) {
        selectedTaskId.value = taskId
    }

    fun createTask(title: String, objective: String, rawSteps: String) {
        if (title.isBlank()) return
        val steps = rawSteps.lines().map { it.trim() }.filter { it.isNotEmpty() }
        viewModelScope.launch {
            val created = taskManager.createTask(
                title = title,
                objective = objective.ifBlank { title },
                initialSteps = steps,
            )
            selectedTaskId.value = created.id
        }
    }

    fun updateTaskStatus(taskId: String, status: TaskStatus, notes: String) {
        viewModelScope.launch {
            taskManager.updateTaskStatus(taskId, status, notes)
        }
    }

    fun addStep(taskId: String, description: String) {
        if (description.isBlank()) return
        val currentSteps = uiState.value.allTasks.firstOrNull { it.task.id == taskId }?.steps.orEmpty()
        val nextOrder = (currentSteps.maxOfOrNull { it.stepOrder } ?: 0) + 1
        viewModelScope.launch {
            taskManager.addStep(taskId, nextOrder, description)
        }
    }

    fun updateStepStatus(stepId: String, status: TaskStepStatus, summary: String = "") {
        viewModelScope.launch {
            taskManager.updateStepStatus(stepId, status, summary)
        }
    }

    fun deleteTask(taskId: String) {
        viewModelScope.launch {
            taskManager.deleteTask(taskId)
            if (selectedTaskId.value == taskId) {
                selectedTaskId.value = null
            }
        }
    }
}
