package com.example.data.repository

import com.example.data.local.dao.TaskDao
import com.example.data.local.dao.TaskWithSteps
import com.example.data.local.entity.TaskEntity
import com.example.data.local.entity.TaskStatus
import com.example.data.local.entity.TaskStepEntity
import com.example.data.local.entity.TaskStepStatus
import kotlinx.coroutines.flow.Flow
import java.util.UUID

class TaskRepository(
    private val taskDao: TaskDao,
) {
    fun observeTasksWithSteps(): Flow<List<TaskWithSteps>> = taskDao.observeTasksWithSteps()

    fun observeTask(taskId: String): Flow<TaskWithSteps?> = taskDao.observeTaskWithSteps(taskId)

    suspend fun createTask(
        title: String,
        objective: String,
        initialSteps: List<String> = emptyList(),
        initialStatus: TaskStatus = TaskStatus.PENDING,
    ): TaskEntity {
        val now = System.currentTimeMillis()
        val taskId = UUID.randomUUID().toString()
        val task = TaskEntity(
            id = taskId,
            title = title.trim(),
            objective = objective.trim(),
            status = initialStatus,
            notes = "",
            createdAt = now,
            updatedAt = now,
        )
        taskDao.upsertTask(task)

        val steps = initialSteps
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapIndexed { index, desc ->
                TaskStepEntity(
                    id = UUID.randomUUID().toString(),
                    taskId = taskId,
                    stepOrder = index + 1,
                    description = desc,
                    status = TaskStepStatus.PENDING,
                    resultSummary = "",
                    updatedAt = now,
                )
            }
        if (steps.isNotEmpty()) {
            taskDao.upsertSteps(steps)
        }
        return task
    }

    suspend fun updateTaskStatus(taskId: String, status: TaskStatus, notes: String) {
        taskDao.updateTaskStatus(
            taskId = taskId,
            status = status,
            notes = notes.trim(),
            updatedAt = System.currentTimeMillis(),
        )
    }

    suspend fun addStep(taskId: String, stepOrder: Int, description: String): TaskStepEntity {
        val step = TaskStepEntity(
            id = UUID.randomUUID().toString(),
            taskId = taskId,
            stepOrder = stepOrder,
            description = description.trim(),
            status = TaskStepStatus.PENDING,
            resultSummary = "",
            updatedAt = System.currentTimeMillis(),
        )
        taskDao.upsertStep(step)
        return step
    }

    suspend fun updateStepStatus(stepId: String, status: TaskStepStatus, resultSummary: String = "") {
        taskDao.updateStepStatus(
            stepId = stepId,
            status = status,
            resultSummary = resultSummary.trim(),
            updatedAt = System.currentTimeMillis(),
        )
    }

    suspend fun deleteTask(taskId: String) {
        taskDao.deleteTaskById(taskId)
    }

    suspend fun countTasks(): Int = taskDao.countAll()
}
