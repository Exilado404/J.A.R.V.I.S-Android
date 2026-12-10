package com.example

import android.app.Application
import com.example.data.local.entity.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class JarvisApplication : Application() {
    lateinit var container: JarvisContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = JarvisContainer(this)
        appScope.launch {
            container.settingsRepository.getSettings()
            container.diagnosticManager.recordEvent(
                level = LogLevel.INFO,
                component = "JarvisApplication",
                message = "Aplicativo inicializado. Motor local atual: ${container.inferenceEngine.getDiagnostics().engineName}.",
            )
        }
    }
}
