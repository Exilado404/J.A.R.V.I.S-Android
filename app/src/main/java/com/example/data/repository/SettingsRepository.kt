package com.example.data.repository

import com.example.data.local.dao.AppSettingsDao
import com.example.data.local.entity.AppSettingsEntity
import com.example.data.local.entity.SearchProviderType
import com.example.data.local.entity.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SettingsRepository(
    private val settingsDao: AppSettingsDao,
) {
    fun observeSettings(): Flow<AppSettingsEntity> =
        settingsDao.observeSettings().map { it ?: AppSettingsEntity() }

    suspend fun getSettings(): AppSettingsEntity {
        val current = settingsDao.getSettingsOnce()
        if (current != null) return current
        val defaults = AppSettingsEntity()
        settingsDao.upsert(defaults)
        return defaults
    }

    suspend fun updateSettings(
        preferredModelPath: String? = null,
        contextLength: Int? = null,
        temperature: Float? = null,
        maxOutputTokens: Int? = null,
        threadsCount: Int? = null,
        enableThinkingMode: Boolean? = null,
        themePreference: ThemePreference? = null,
        cloudSyncEnabled: Boolean? = null,
        activeModelId: String? = null,
        cloudflareWorkerUrl: String? = null,
        vaultId: String? = null,
        localDeviceId: String? = null,
        searchProvider: SearchProviderType? = null,
        searxngBaseUrl: String? = null,
        maxToolIterations: Int? = null,
        toolTimeoutMs: Long? = null,
        allowInternetSearch: Boolean? = null,
    ): AppSettingsEntity {
        val current = getSettings()
        val updated = current.copy(
            preferredModelPath = preferredModelPath?.trim() ?: current.preferredModelPath,
            contextLength = contextLength?.coerceIn(512, 32768) ?: current.contextLength,
            temperature = temperature?.coerceIn(0.0f, 2.0f) ?: current.temperature,
            maxOutputTokens = maxOutputTokens?.coerceIn(64, 8192) ?: current.maxOutputTokens,
            threadsCount = threadsCount?.coerceIn(0, 8) ?: current.threadsCount,
            enableThinkingMode = enableThinkingMode ?: current.enableThinkingMode,
            themePreference = themePreference ?: current.themePreference,
            cloudSyncEnabled = cloudSyncEnabled ?: current.cloudSyncEnabled,
            activeModelId = activeModelId?.trim() ?: current.activeModelId,
            cloudflareWorkerUrl = cloudflareWorkerUrl?.trim()?.trimEnd('/') ?: current.cloudflareWorkerUrl,
            vaultId = vaultId?.trim() ?: current.vaultId,
            localDeviceId = localDeviceId?.trim() ?: current.localDeviceId,
            searchProvider = searchProvider ?: current.searchProvider,
            searxngBaseUrl = searxngBaseUrl?.trim()?.trimEnd('/') ?: current.searxngBaseUrl,
            maxToolIterations = maxToolIterations?.coerceIn(1, 15) ?: current.maxToolIterations,
            toolTimeoutMs = toolTimeoutMs?.coerceIn(3000L, 120000L) ?: current.toolTimeoutMs,
            allowInternetSearch = allowInternetSearch ?: current.allowInternetSearch,
            updatedAt = System.currentTimeMillis(),
        )
        settingsDao.upsert(updated)
        return updated
    }
}
