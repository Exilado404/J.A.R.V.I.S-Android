package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.example.data.local.dao.AppSettingsDao
import com.example.data.local.dao.ConversationDao
import com.example.data.local.dao.DiagnosticLogDao
import com.example.data.local.dao.DocumentIndexDao
import com.example.data.local.dao.LocalModelDao
import com.example.data.local.dao.MemoryConflictDao
import com.example.data.local.dao.MemoryDao
import com.example.data.local.dao.MemoryHistoryDao
import com.example.data.local.dao.MessageDao
import com.example.data.local.dao.OperationLogDao
import com.example.data.local.dao.PairedDeviceDao
import com.example.data.local.dao.PendingApprovalDao
import com.example.data.local.dao.SafGrantDao
import com.example.data.local.dao.SyncEventDao
import com.example.data.local.dao.SyncTombstoneDao
import com.example.data.local.dao.TaskDao
import com.example.data.local.entity.AppSettingsEntity
import com.example.data.local.entity.ConversationEntity
import com.example.data.local.entity.DiagnosticLogEntity
import com.example.data.local.entity.DocumentChunkEntity
import com.example.data.local.entity.DocumentChunkFtsEntity
import com.example.data.local.entity.DocumentSourceEntity
import com.example.data.local.entity.LocalModelEntity
import com.example.data.local.entity.MemoryConflictEntity
import com.example.data.local.entity.MemoryEntity
import com.example.data.local.entity.MemoryFtsEntity
import com.example.data.local.entity.MemoryHistoryEntity
import com.example.data.local.entity.MessageEntity
import com.example.data.local.entity.OperationLogEntity
import com.example.data.local.entity.PairedDeviceEntity
import com.example.data.local.entity.PendingApprovalEntity
import com.example.data.local.entity.SafGrantEntity
import com.example.data.local.entity.SyncEventEntity
import com.example.data.local.entity.SyncTombstoneEntity
import com.example.data.local.entity.TaskEntity
import com.example.data.local.entity.TaskStepEntity

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        TaskEntity::class,
        TaskStepEntity::class,
        MemoryEntity::class,
        MemoryFtsEntity::class,
        AppSettingsEntity::class,
        DiagnosticLogEntity::class,
        LocalModelEntity::class,
        PairedDeviceEntity::class,
        SyncEventEntity::class,
        OperationLogEntity::class,
        PendingApprovalEntity::class,
        MemoryHistoryEntity::class,
        MemoryConflictEntity::class,
        SafGrantEntity::class,
        SyncTombstoneEntity::class,
        DocumentSourceEntity::class,
        DocumentChunkEntity::class,
        DocumentChunkFtsEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
@TypeConverters(JarvisTypeConverters::class)
abstract class JarvisDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun taskDao(): TaskDao
    abstract fun memoryDao(): MemoryDao
    abstract fun appSettingsDao(): AppSettingsDao
    abstract fun diagnosticLogDao(): DiagnosticLogDao
    abstract fun localModelDao(): LocalModelDao
    abstract fun pairedDeviceDao(): PairedDeviceDao
    abstract fun syncEventDao(): SyncEventDao
    abstract fun syncTombstoneDao(): SyncTombstoneDao
    abstract fun operationLogDao(): OperationLogDao
    abstract fun pendingApprovalDao(): PendingApprovalDao
    abstract fun memoryHistoryDao(): MemoryHistoryDao
    abstract fun memoryConflictDao(): MemoryConflictDao
    abstract fun safGrantDao(): SafGrantDao
    abstract fun documentIndexDao(): DocumentIndexDao

    companion object {
        const val DATABASE_NAME = "jarvis_local.db"

        fun buildPersistent(context: Context): JarvisDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                JarvisDatabase::class.java,
                DATABASE_NAME,
            )
                .addMigrations(*JarvisMigrations.ALL_MIGRATIONS)
                .build()
        }
    }
}
