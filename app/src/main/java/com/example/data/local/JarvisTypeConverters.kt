package com.example.data.local

import androidx.room.TypeConverter
import com.example.data.local.entity.ApprovalStatus
import com.example.data.local.entity.DevicePairingStatus
import com.example.data.local.entity.DeviceRole
import com.example.data.local.entity.LogLevel
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.MessageRole
import com.example.data.local.entity.MessageStatus
import com.example.data.local.entity.ModelImportState
import com.example.data.local.entity.SearchProviderType
import com.example.data.local.entity.SyncOutboxStatus
import com.example.data.local.entity.SyncState
import com.example.data.local.entity.TaskStatus
import com.example.data.local.entity.TaskStepStatus
import com.example.data.local.entity.ThemePreference

class JarvisTypeConverters {
    @TypeConverter fun fromMessageRole(value: MessageRole): String = value.name
    @TypeConverter fun toMessageRole(value: String): MessageRole =
        MessageRole.entries.firstOrNull { it.name == value } ?: MessageRole.SYSTEM

    @TypeConverter fun fromMessageStatus(value: MessageStatus): String = value.name
    @TypeConverter fun toMessageStatus(value: String): MessageStatus =
        MessageStatus.entries.firstOrNull { it.name == value } ?: MessageStatus.ERROR

    @TypeConverter fun fromTaskStatus(value: TaskStatus): String = value.name
    @TypeConverter fun toTaskStatus(value: String): TaskStatus =
        TaskStatus.entries.firstOrNull { it.name == value } ?: TaskStatus.PENDING

    @TypeConverter fun fromTaskStepStatus(value: TaskStepStatus): String = value.name
    @TypeConverter fun toTaskStepStatus(value: String): TaskStepStatus =
        TaskStepStatus.entries.firstOrNull { it.name == value } ?: TaskStepStatus.PENDING

    @TypeConverter fun fromMemoryCategory(value: MemoryCategory): String = value.name
    @TypeConverter fun toMemoryCategory(value: String): MemoryCategory =
        MemoryCategory.entries.firstOrNull { it.name == value } ?: MemoryCategory.KNOWLEDGE

    @TypeConverter fun fromMemoryScope(value: MemoryScope): String = value.name
    @TypeConverter fun toMemoryScope(value: String): MemoryScope = when (value) {
        "LOCAL_ONLY" -> MemoryScope.LOCAL_ONLY
        "SHARED", "SHARED_PENDING" -> MemoryScope.SHARED
        "PRIVATE" -> MemoryScope.PRIVATE
        else -> MemoryScope.LOCAL_ONLY
    }

    @TypeConverter fun fromSyncState(value: SyncState): String = value.name
    @TypeConverter fun toSyncState(value: String): SyncState = when (value) {
        "LOCAL_ONLY", "SYNC_DISABLED" -> SyncState.LOCAL_ONLY
        "PENDING_SYNC" -> SyncState.PENDING_SYNC
        "SYNCING" -> SyncState.SYNCING
        "SYNCED" -> SyncState.SYNCED
        "SYNC_ERROR" -> SyncState.SYNC_ERROR
        "CONFLICT" -> SyncState.CONFLICT
        else -> SyncState.LOCAL_ONLY
    }

    @TypeConverter fun fromThemePreference(value: ThemePreference): String = value.name
    @TypeConverter fun toThemePreference(value: String): ThemePreference =
        ThemePreference.entries.firstOrNull { it.name == value } ?: ThemePreference.DARK

    @TypeConverter fun fromLogLevel(value: LogLevel): String = value.name
    @TypeConverter fun toLogLevel(value: String): LogLevel =
        LogLevel.entries.firstOrNull { it.name == value } ?: LogLevel.INFO

    @TypeConverter fun fromModelImportState(value: ModelImportState): String = value.name
    @TypeConverter fun toModelImportState(value: String): ModelImportState =
        ModelImportState.entries.firstOrNull { it.name == value } ?: ModelImportState.FAILED

    @TypeConverter fun fromDeviceRole(value: DeviceRole): String = value.name
    @TypeConverter fun toDeviceRole(value: String): DeviceRole =
        DeviceRole.entries.firstOrNull { it.name == value } ?: DeviceRole.MEMBER

    @TypeConverter fun fromDevicePairingStatus(value: DevicePairingStatus): String = value.name
    @TypeConverter fun toDevicePairingStatus(value: String): DevicePairingStatus =
        DevicePairingStatus.entries.firstOrNull { it.name == value } ?: DevicePairingStatus.PENDING_KEY

    @TypeConverter fun fromSyncOutboxStatus(value: SyncOutboxStatus): String = value.name
    @TypeConverter fun toSyncOutboxStatus(value: String): SyncOutboxStatus =
        SyncOutboxStatus.entries.firstOrNull { it.name == value } ?: SyncOutboxStatus.PENDING

    @TypeConverter fun fromApprovalStatus(value: ApprovalStatus): String = value.name
    @TypeConverter fun toApprovalStatus(value: String): ApprovalStatus =
        ApprovalStatus.entries.firstOrNull { it.name == value } ?: ApprovalStatus.PENDING

    @TypeConverter fun fromSearchProviderType(value: SearchProviderType): String = value.name
    @TypeConverter fun toSearchProviderType(value: String): SearchProviderType =
        SearchProviderType.entries.firstOrNull { it.name == value } ?: SearchProviderType.DUCKDUCKGO
}
