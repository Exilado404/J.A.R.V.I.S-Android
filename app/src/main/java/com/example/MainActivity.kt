package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.entity.AppSettingsEntity
import com.example.presentation.JarvisApp
import com.example.ui.theme.JarvisTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as JarvisApplication).container

        setContent {
            val settings by container.settingsRepository
                .observeSettings()
                .collectAsStateWithLifecycle(initialValue = AppSettingsEntity())

            JarvisTheme(themePreference = settings.themePreference) {
                JarvisApp(container = container)
            }
        }
    }
}
