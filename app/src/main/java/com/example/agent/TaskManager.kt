package com.example.agent

import com.example.data.local.dao.TaskWithSteps
import com.example.data.local.entity.TaskEntity
import com.example.data.local.entity.TaskStatus
import com.example.data.local.entity.TaskStepEntity
import com.example.data.local.entity.TaskStepStatus
import com.example.data.repository.TaskRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

class TaskManager(
    private val repository: TaskRepository,
) {
    fun observeTasks(): Flow<List<TaskWithSteps>> = repository.observeTasksWithSteps()

    fun observeTask(taskId: String): Flow<TaskWithSteps?> = repository.observeTask(taskId)

    suspend fun getTaskOnce(taskId: String): TaskWithSteps? = repository.observeTask(taskId).first()

    suspend fun getAllTasksOnce(): List<TaskWithSteps> = repository.observeTasksWithSteps().first()

    suspend fun createTask(
        title: String,
        objective: String,
        initialSteps: List<String> = emptyList(),
    ): TaskEntity = repository.createTask(
        title = title,
        objective = objective,
        initialSteps = initialSteps,
        initialStatus = TaskStatus.PENDING,
    )

    suspend fun updateTaskStatus(taskId: String, status: TaskStatus, notes: String) {
        repository.updateTaskStatus(taskId, status, notes)
    }

    suspend fun addStep(taskId: String, nextOrder: Int, description: String): TaskStepEntity =
        repository.addStep(taskId, nextOrder, description)

    suspend fun updateStepStatus(stepId: String, status: TaskStepStatus, resultSummary: String = "") {
        repository.updateStepStatus(stepId, status, resultSummary)
    }

    suspend fun deleteTask(taskId: String) {
        repository.deleteTask(taskId)
    }
}
