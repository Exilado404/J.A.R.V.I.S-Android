package com.example.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.entity.AppSettingsEntity
import com.example.data.local.entity.SearchProviderType
import com.example.data.local.entity.ThemePreference
import com.example.data.repository.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    val settings: StateFlow<AppSettingsEntity> = settingsRepository.observeSettings()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = AppSettingsEntity(),
        )

    fun applyHelioG100ConservativePreset() {
        viewModelScope.launch {
            settingsRepository.updateSettings(
                contextLength = 2048,
                threadsCount = 4,
                maxOutputTokens = 512,
                temperature = 0.6f,
                enableThinkingMode = false,
            )
        }
    }

    fun saveModelPath(path: String) {
        viewModelScope.launch { settingsRepository.updateSettings(preferredModelPath = path) }
    }

    fun saveContextLength(length: Int) {
        viewModelScope.launch { settingsRepository.updateSettings(contextLength = length) }
    }

    fun saveTemperature(temperature: Float) {
        viewModelScope.launch { settingsRepository.updateSettings(temperature = temperature) }
    }

    fun saveMaxOutputTokens(maxTokens: Int) {
        viewModelScope.launch { settingsRepository.updateSettings(maxOutputTokens = maxTokens) }
    }

    fun saveThreadsCount(threads: Int) {
        viewModelScope.launch { settingsRepository.updateSettings(threadsCount = threads) }
    }

    fun saveThinkingMode(enabled: Boolean) {
        viewModelScope.launch { settingsRepository.updateSettings(enableThinkingMode = enabled) }
    }

    fun saveThemePreference(theme: ThemePreference) {
        viewModelScope.launch { settingsRepository.updateSettings(themePreference = theme) }
    }

    fun saveAllowInternetSearch(allowed: Boolean) {
        viewModelScope.launch { settingsRepository.updateSettings(allowInternetSearch = allowed) }
    }

    fun saveSearchProvider(provider: SearchProviderType) {
        viewModelScope.launch { settingsRepository.updateSettings(searchProvider = provider) }
    }

    fun saveSearxngUrl(url: String) {
        viewModelScope.launch { settingsRepository.updateSettings(searxngBaseUrl = url) }
    }

    fun saveMaxToolIterations(iterations: Int) {
        viewModelScope.launch { settingsRepository.updateSettings(maxToolIterations = iterations) }
    }

    fun saveToolTimeoutMs(timeoutMs: Long) {
        viewModelScope.launch { settingsRepository.updateSettings(toolTimeoutMs = timeoutMs) }
    }
}
