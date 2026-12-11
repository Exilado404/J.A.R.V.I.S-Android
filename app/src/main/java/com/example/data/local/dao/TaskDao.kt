package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.data.local.entity.TaskEntity
import com.example.data.local.entity.TaskStatus
import com.example.data.local.entity.TaskStepEntity
import com.example.data.local.entity.TaskStepStatus
import kotlinx.coroutines.flow.Flow

data class TaskWithSteps(
    @Embedded val task: TaskEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "taskId",
    )
    val steps: List<TaskStepEntity>,
)

@Dao
interface TaskDao {
    @Transaction
    @Query("SELECT * FROM tasks ORDER BY updatedAt DESC")
    fun observeTasksWithSteps(): Flow<List<TaskWithSteps>>

    @Transaction
    @Query("SELECT * FROM tasks WHERE id = :taskId LIMIT 1")
    fun observeTaskWithSteps(taskId: String): Flow<TaskWithSteps?>

    @Query("SELECT COUNT(*) FROM tasks")
    suspend fun countAll(): Int

    @Upsert
    suspend fun upsertTask(task: TaskEntity)

    @Upsert
    suspend fun upsertSteps(steps: List<TaskStepEntity>)

    @Upsert
    suspend fun upsertStep(step: TaskStepEntity)

    @Query("UPDATE tasks SET status = :status, notes = :notes, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateTaskStatus(taskId: String, status: TaskStatus, notes: String, updatedAt: Long)

    @Query("UPDATE task_steps SET status = :status, resultSummary = :resultSummary, updatedAt = :updatedAt WHERE id = :stepId")
    suspend fun updateStepStatus(
        stepId: String,
        status: TaskStepStatus,
        resultSummary: String,
        updatedAt: Long,
    )

    @Query("DELETE FROM tasks WHERE id = :taskId")
    suspend fun deleteTaskById(taskId: String)
}
