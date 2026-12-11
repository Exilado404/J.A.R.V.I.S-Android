package com.example.presentation

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.JarvisContainer
import com.example.presentation.chat.ChatScreen
import com.example.presentation.chat.ChatViewModel
import com.example.presentation.diagnostics.DiagnosticsScreen
import com.example.presentation.diagnostics.DiagnosticsViewModel
import com.example.presentation.files.FilesScreen
import com.example.presentation.files.FilesViewModel
import com.example.presentation.memory.MemoryScreen
import com.example.presentation.memory.MemoryViewModel
import com.example.presentation.models.ModelsScreen
import com.example.presentation.models.ModelsViewModel
import com.example.presentation.navigation.JarvisDestination
import com.example.presentation.settings.SettingsScreen
import com.example.presentation.settings.SettingsViewModel
import com.example.presentation.sync.SyncScreen
import com.example.presentation.sync.SyncViewModel
import com.example.presentation.tasks.TasksScreen
import com.example.presentation.tasks.TasksViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JarvisApp(
    container: JarvisContainer,
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val app = LocalContext.current.applicationContext as Application
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val chatViewModel: ChatViewModel = viewModel(
        factory = singleFactory {
            ChatViewModel(
                conversationManager = container.conversationManager,
                agentRuntime = container.agentRuntime,
                inferenceEngine = container.inferenceEngine,
                modelManager = container.modelManager,
                permissionManager = container.permissionManager,
                settingsRepository = container.settingsRepository,
                richDocumentExtractor = container.richDocumentExtractor,
                whisperVoiceManager = container.whisperVoiceManager,
                piperTtsManager = container.piperTtsManager,
                engineResourceCoordinator = container.engineResourceCoordinator,
            )
        },
    )
    val filesViewModel: FilesViewModel = viewModel(
        factory = singleFactory {
            FilesViewModel(
                safFileManager = container.safFileManager,
                documentIndexRepository = container.documentIndexRepository,
            )
        },
    )
    val tasksViewModel: TasksViewModel = viewModel(
        factory = singleFactory { TasksViewModel(taskManager = container.taskManager) },
    )
    val memoryViewModel: MemoryViewModel = viewModel(
        factory = singleFactory { MemoryViewModel(memoryManager = container.memoryManager) },
    )
    val modelsViewModel: ModelsViewModel = viewModel(
        factory = singleFactory {
            ModelsViewModel(
                app = app,
                modelManager = container.modelManager,
                inferenceEngine = container.inferenceEngine,
                telemetryCollector = container.telemetryCollector,
                whisperVoiceManager = container.whisperVoiceManager,
                onnxModelManager = container.onnxModelManager,
                piperTtsManager = container.piperTtsManager,
                engineResourceCoordinator = container.engineResourceCoordinator,
            )
        },
    )
    val syncViewModel: SyncViewModel = viewModel(
        factory = singleFactory {
            SyncViewModel(
                syncEngine = container.syncEngine,
                settingsRepository = container.settingsRepository,
                memoryRepository = container.memoryRepository,
            )
        },
    )
    val diagnosticsViewModel: DiagnosticsViewModel = viewModel(
        factory = singleFactory {
            DiagnosticsViewModel(
                diagnosticManager = container.diagnosticManager,
                permissionManager = container.permissionManager,
                auditLogger = container.auditLogger,
            )
        },
    )
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = singleFactory { SettingsViewModel(settingsRepository = container.settingsRepository) },
    )

    val navigateToDestination: (JarvisDestination) -> Unit = { dest ->
        if (dest == JarvisDestination.DIAGNOSTICS) {
            diagnosticsViewModel.refresh()
        }
        if (dest == JarvisDestination.MODELS) {
            modelsViewModel.refreshHardwareAndIntegrity()
        }
        navController.navigate(dest.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val currentDest = JarvisDestination.entries.firstOrNull { it.route == currentRoute } ?: JarvisDestination.CHAT

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        val mainContent: @Composable () -> Unit = {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                topBar = {
                    if (!useNavigationRail) {
                        TopAppBar(
                            title = { Text("J.A.R.V.I.S. • ${currentDest.label}") },
                            navigationIcon = {
                                IconButton(
                                    onClick = { scope.launch { drawerState.open() } },
                                    modifier = Modifier.testTag("open_nav_drawer"),
                                ) {
                                    Icon(Icons.Filled.Menu, contentDescription = "Abrir menu de navegação")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                            ),
                        )
                    }
                },
            ) { innerPadding ->
                Row(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                ) {
                    if (useNavigationRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxHeight(),
                        ) {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                                JarvisDestination.entries.forEach { dest ->
                                    val selected = currentRoute == dest.route
                                    NavigationRailItem(
                                        selected = selected,
                                        onClick = { navigateToDestination(dest) },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = dest.label,
                                            )
                                        },
                                        label = { Text(dest.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        modifier = Modifier.testTag(dest.testTag),
                                    )
                                }
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        NavHost(
                            navController = navController,
                            startDestination = JarvisDestination.CHAT.route,
                        ) {
                            composable(JarvisDestination.CHAT.route) {
                                val chatState by chatViewModel.uiState.collectAsStateWithLifecycle()
                                val localContext = LocalContext.current
                                ChatScreen(
                                    uiState = chatState,
                                    onSendMessage = chatViewModel::sendMessage,
                                    onAttachUri = { uri, defaultName ->
                                        chatViewModel.attachUri(localContext, uri, defaultName)
                                    },
                                    onClearAttachment = chatViewModel::clearAttachment,
                                    onToggleVoiceRecording = chatViewModel::toggleVoiceRecording,
                                    onCancelVoiceRecording = chatViewModel::cancelVoiceRecording,
                                    onConsumeVoiceDraft = chatViewModel::consumeTranscribedVoiceDraft,
                                    onSpeakText = chatViewModel::speakText,
                                    onStopSpeaking = chatViewModel::stopSpeaking,
                                    onToggleAutoSpeak = chatViewModel::toggleAutoSpeak,
                                    onTranslateMessage = chatViewModel::translateMessage,
                                    onSearchQueryChange = chatViewModel::updateSearchQuery,
                                    onToggleThinking = chatViewModel::toggleThinkingMode,
                                    onResolveApproval = chatViewModel::resolveApproval,
                                    onCancelGeneration = chatViewModel::cancelGeneration,
                                    onNewConversation = chatViewModel::createNewConversation,
                                    onSelectConversation = chatViewModel::selectConversation,
                                    onDeleteConversation = chatViewModel::deleteConversation,
                                    onDismissBanner = chatViewModel::dismissBanner,
                                )
                            }
                            composable(JarvisDestination.FILES.route) {
                                val filesState by filesViewModel.uiState.collectAsStateWithLifecycle()
                                FilesScreen(
                                    uiState = filesState,
                                    onAuthorizeTree = filesViewModel::authorizeTree,
                                    onSelectTree = filesViewModel::selectTree,
                                    onRevokeTree = filesViewModel::revokeTree,
                                    onNavigateBreadcrumb = filesViewModel::navigateToBreadcrumb,
                                    onOpenFolder = filesViewModel::openFolder,
                                    onSearchChange = filesViewModel::setSearchQuery,
                                    onRefresh = filesViewModel::refreshCurrentFolder,
                                    onReadPreview = filesViewModel::readPreview,
                                    onDismissPreview = filesViewModel::dismissPreview,
                                    onCreateDirectory = filesViewModel::createDirectory,
                                    onCreateFile = filesViewModel::createFile,
                                    onRenameItem = filesViewModel::renameItem,
                                    onDuplicateCopy = filesViewModel::duplicateCopyItem,
                                    onDeleteItem = filesViewModel::deleteItem,
                                    onDismissStatus = filesViewModel::dismissStatus,
                                    onIndexDocument = filesViewModel::indexDocument,
                                    onDocIndexQueryChange = filesViewModel::searchIndexedDocuments,
                                )
                            }
                            composable(JarvisDestination.TASKS.route) {
                                val tasksState by tasksViewModel.uiState.collectAsStateWithLifecycle()
                                TasksScreen(
                                    uiState = tasksState,
                                    onFilterChange = tasksViewModel::setStatusFilter,
                                    onSelectTask = tasksViewModel::selectTask,
                                    onCreateTask = tasksViewModel::createTask,
                                    onUpdateTaskStatus = tasksViewModel::updateTaskStatus,
                                    onAddStep = tasksViewModel::addStep,
                                    onUpdateStepStatus = tasksViewModel::updateStepStatus,
                                    onDeleteTask = tasksViewModel::deleteTask,
                                )
                            }
                            composable(JarvisDestination.MEMORY.route) {
                                val memoryState by memoryViewModel.uiState.collectAsStateWithLifecycle()
                                MemoryScreen(
                                    uiState = memoryState,
                                    onSearchChange = memoryViewModel::setSearchQuery,
                                    onCategoryFilterChange = memoryViewModel::setCategoryFilter,
                                    onScopeFilterChange = memoryViewModel::setScopeFilter,
                                    onCreateMemory = memoryViewModel::createMemory,
                                    onUpdateMemory = memoryViewModel::updateMemory,
                                    onDeleteMemory = memoryViewModel::deleteMemory,
                                    onOpenHistory = memoryViewModel::openHistory,
                                    onCloseHistory = memoryViewModel::closeHistory,
                                    onCompactSummaries = memoryViewModel::compactSummaries,
                                    onDismissCompactionMessage = memoryViewModel::dismissCompactionMessage,
                                )
                            }
                            composable(JarvisDestination.MODELS.route) {
                                val modelsState by modelsViewModel.uiState.collectAsStateWithLifecycle()
                                ModelsScreen(
                                    uiState = modelsState,
                                    onImportUri = modelsViewModel::startImport,
                                    onCancelImport = modelsViewModel::cancelImport,
                                    onSelectActive = modelsViewModel::selectActiveModel,
                                    onLoadActiveModel = modelsViewModel::loadActiveModel,
                                    onUnloadModel = modelsViewModel::unloadModel,
                                    onDeleteManagedModel = modelsViewModel::deleteManagedModel,
                                    onImportWhisperUri = modelsViewModel::importWhisperModel,
                                    onSelectWhisperModel = modelsViewModel::selectWhisperModel,
                                    onDeleteWhisperModel = modelsViewModel::deleteWhisperModel,
                                    onImportOnnxUri = modelsViewModel::importOnnxModel,
                                    onDeleteOnnxModel = modelsViewModel::deleteOnnxModel,
                                    onImportPiperUris = modelsViewModel::importPiperVoiceFiles,
                                    onSelectPiperVoice = modelsViewModel::selectPiperVoice,
                                    onDeletePiperVoice = modelsViewModel::deletePiperVoice,
                                    onTestSpeakPiper = modelsViewModel::testSpeakPiper,
                                    onStopPiper = modelsViewModel::stopPiperSpeech,
                                    onDismissNotice = modelsViewModel::dismissNotice,
                                )
                            }
                            composable(JarvisDestination.SYNC.route) {
                                val syncState by syncViewModel.uiState.collectAsStateWithLifecycle()
                                SyncScreen(
                                    uiState = syncState,
                                    onTestHealth = syncViewModel::testWorkerHealth,
                                    onBootstrapOwner = syncViewModel::bootstrapOwner,
                                    onPreparePairQr = syncViewModel::prepareMemberQrPairing,
                                    onConfirmSas = syncViewModel::confirmMemberPairingWithSas,
                                    onDismissSas = syncViewModel::dismissSasChallenge,
                                    onAcceptPendingKeys = syncViewModel::acceptPendingKeys,
                                    onSyncNow = syncViewModel::syncNow,
                                    onRevokeDevice = syncViewModel::revokeDevice,
                                    onResolveKeepLocal = syncViewModel::resolveConflictKeepLocal,
                                    onResolveAcceptRemote = syncViewModel::resolveConflictAcceptRemote,
                                    onToggleCloudSync = syncViewModel::toggleCloudSync,
                                    onDismissStatus = syncViewModel::dismissStatus,
                                )
                            }
                            composable(JarvisDestination.DIAGNOSTICS.route) {
                                val diagState by diagnosticsViewModel.uiState.collectAsStateWithLifecycle()
                                DiagnosticsScreen(
                                    uiState = diagState,
                                    onRefresh = diagnosticsViewModel::refresh,
                                    onClearLogs = diagnosticsViewModel::clearLogs,
                                    onExportJson = diagnosticsViewModel::exportSanitizedJson,
                                    onDismissExport = diagnosticsViewModel::dismissExportPreview,
                                )
                            }
                            composable(JarvisDestination.SETTINGS.route) {
                                val settingsState by settingsViewModel.settings.collectAsStateWithLifecycle()
                                val filesState by filesViewModel.uiState.collectAsStateWithLifecycle()
                                val modelsState by modelsViewModel.uiState.collectAsStateWithLifecycle()
                                SettingsScreen(
                                    settings = settingsState,
                                    activeModel = modelsState.activeModel,
                                    safAuthorizedCount = filesState.authorizedTrees.size,
                                    onApplyHelioPreset = settingsViewModel::applyHelioG100ConservativePreset,
                                    onSaveModelPath = settingsViewModel::saveModelPath,
                                    onSaveContextLength = settingsViewModel::saveContextLength,
                                    onSaveTemperature = settingsViewModel::saveTemperature,
                                    onSaveMaxOutputTokens = settingsViewModel::saveMaxOutputTokens,
                                    onSaveThreadsCount = settingsViewModel::saveThreadsCount,
                                    onSaveThinkingMode = settingsViewModel::saveThinkingMode,
                                    onSaveThemePreference = settingsViewModel::saveThemePreference,
                                    onSaveAllowInternetSearch = settingsViewModel::saveAllowInternetSearch,
                                    onSaveSearchProvider = settingsViewModel::saveSearchProvider,
                                    onSaveSearxngUrl = settingsViewModel::saveSearxngUrl,
                                    onSaveMaxToolIterations = settingsViewModel::saveMaxToolIterations,
                                    onSaveToolTimeoutMs = settingsViewModel::saveToolTimeoutMs,
                                    onOpenSyncScreen = { navigateToDestination(JarvisDestination.SYNC) },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (useNavigationRail) {
            mainContent()
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet {
                        Column(
                            modifier = Modifier
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 16.dp),
                        ) {
                            Text(
                                text = "J.A.R.V.I.S.",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                            Text(
                                text = "Assistente Autônomo Local",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                            Spacer(Modifier.height(12.dp))
                            JarvisDestination.entries.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationDrawerItem(
                                    label = { Text(dest.label) },
                                    selected = selected,
                                    onClick = {
                                        scope.launch { drawerState.close() }
                                        navigateToDestination(dest)
                                    },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = dest.label,
                                        )
                                    },
                                    modifier = Modifier.testTag(dest.testTag),
                                )
                            }
                        }
                    }
                },
                content = mainContent,
            )
        }
    }
}

private inline fun <reified VM : ViewModel> singleFactory(
    crossinline creator: () -> VM,
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = creator() as T
}
