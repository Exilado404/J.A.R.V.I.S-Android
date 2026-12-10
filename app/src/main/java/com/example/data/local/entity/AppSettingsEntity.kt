package com.example.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "app_settings")
data class AppSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val preferredModelPath: String = "",
    val contextLength: Int = 2048,
    val temperature: Float = 0.7f,
    val maxOutputTokens: Int = 512,
    val threadsCount: Int = 4,
    val enableThinkingMode: Boolean = false,
    val themePreference: ThemePreference = ThemePreference.DARK,
    val cloudSyncEnabled: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
    val activeModelId: String = "",
    val cloudflareWorkerUrl: String = "",
    val vaultId: String = "",
    val localDeviceId: String = "",
    val searchProvider: SearchProviderType = SearchProviderType.DUCKDUCKGO,
    val searxngBaseUrl: String = "",
    val maxToolIterations: Int = 6,
    val toolTimeoutMs: Long = 20000L,
    val allowInternetSearch: Boolean = true,
)
