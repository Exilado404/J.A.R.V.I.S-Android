package com.example.presentation.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.ModelTraining
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.ModelTraining
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector

enum class JarvisDestination(
    val route: String,
    val label: String,
    val testTag: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    CHAT(
        route = "chat",
        label = "Conversa",
        testTag = "nav_chat",
        selectedIcon = Icons.Filled.ChatBubble,
        unselectedIcon = Icons.Outlined.ChatBubbleOutline,
    ),
    FILES(
        route = "files",
        label = "Arquivos",
        testTag = "nav_files",
        selectedIcon = Icons.Filled.Folder,
        unselectedIcon = Icons.Outlined.Folder,
    ),
    TASKS(
        route = "tasks",
        label = "Tarefas",
        testTag = "nav_tasks",
        selectedIcon = Icons.Filled.CheckCircle,
        unselectedIcon = Icons.Outlined.CheckCircleOutline,
    ),
    MEMORY(
        route = "memory",
        label = "Memória",
        testTag = "nav_memory",
        selectedIcon = Icons.Filled.Memory,
        unselectedIcon = Icons.Outlined.Memory,
    ),
    MODELS(
        route = "models",
        label = "Modelos",
        testTag = "nav_models",
        selectedIcon = Icons.Filled.ModelTraining,
        unselectedIcon = Icons.Outlined.ModelTraining,
    ),
    SYNC(
        route = "sync",
        label = "Sincronização",
        testTag = "nav_sync",
        selectedIcon = Icons.Filled.CloudSync,
        unselectedIcon = Icons.Outlined.CloudSync,
    ),
    DIAGNOSTICS(
        route = "diagnostics",
        label = "Diagnóstico",
        testTag = "nav_diagnostics",
        selectedIcon = Icons.Filled.Build,
        unselectedIcon = Icons.Outlined.Build,
    ),
    SETTINGS(
        route = "settings",
        label = "Config.",
        testTag = "nav_settings",
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
    ),
}
