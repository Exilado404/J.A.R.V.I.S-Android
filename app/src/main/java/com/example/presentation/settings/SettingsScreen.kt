package com.example.presentation.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.entity.AppSettingsEntity
import com.example.data.local.entity.LocalModelEntity
import com.example.data.local.entity.SearchProviderType
import com.example.data.local.entity.ThemePreference
import java.util.Locale

private val CONTEXT_OPTIONS = listOf(2048, 4096, 8192)
private val MAX_TOKEN_OPTIONS = listOf(512, 1024, 2048)
private val THREAD_OPTIONS = listOf(0, 2, 4, 6, 8)
private val ITERATION_OPTIONS = listOf(3, 5, 8)
private val TIMEOUT_OPTIONS = listOf(10_000L, 15_000L, 30_000L)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettingsEntity,
    activeModel: LocalModelEntity? = null,
    safAuthorizedCount: Int = 0,
    onApplyHelioPreset: () -> Unit = {},
    onSaveModelPath: (String) -> Unit,
    onSaveContextLength: (Int) -> Unit,
    onSaveTemperature: (Float) -> Unit,
    onSaveMaxOutputTokens: (Int) -> Unit,
    onSaveThreadsCount: (Int) -> Unit,
    onSaveThinkingMode: (Boolean) -> Unit,
    onSaveThemePreference: (ThemePreference) -> Unit,
    onSaveAllowInternetSearch: (Boolean) -> Unit = {},
    onSaveSearchProvider: (SearchProviderType) -> Unit = {},
    onSaveSearxngUrl: (String) -> Unit = {},
    onSaveMaxToolIterations: (Int) -> Unit = {},
    onSaveToolTimeoutMs: (Long) -> Unit = {},
    onOpenSyncScreen: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var modelPathDraft by remember(settings.preferredModelPath) { mutableStateOf(settings.preferredModelPath) }
    var temperatureDraft by remember(settings.temperature) { mutableFloatStateOf(settings.temperature.coerceIn(0.0f, 1.5f)) }
    var searxngDraft by remember(settings.searxngBaseUrl) { mutableStateOf(settings.searxngBaseUrl) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(text = "Configurações", style = MaterialTheme.typography.headlineMedium)
        Text(
            text = "Preferências locais persistidas no SQLite/Room (v4)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(12.dp))

        LazyColumn(
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().testTag("settings_list"),
        ) {
            item {
                SettingsSectionCard(title = "Modelo Local (GGUF)", icon = Icons.Filled.FolderOpen) {
                    if (activeModel != null) {
                        Text(
                            text = "Padrão ativo (local_models): ${activeModel.displayName} • ${activeModel.architecture} (${activeModel.quantizationLabel}) • SHA-256 ${activeModel.sha256.take(16)}… • ${activeModel.importState.labelPtBr}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("settings_active_model_summary"),
                        )
                    }
                    OutlinedTextField(
                        value = modelPathDraft,
                        onValueChange = { modelPathDraft = it },
                        label = { Text("Caminho do modelo ativo") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_model_path_input"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Use a aba Modelos para importar via SAF com validação SHA-256.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = { onSaveModelPath(modelPathDraft.trim()) },
                            enabled = modelPathDraft.trim() != settings.preferredModelPath && modelPathDraft.isNotBlank(),
                            modifier = Modifier.testTag("save_model_path_button"),
                        ) {
                            Text("Salvar")
                        }
                    }
                }
            }

            item {
                SettingsSectionCard(title = "Parâmetros de Inferência", icon = Icons.Filled.Tune) {
                    FilledTonalButton(
                        onClick = onApplyHelioPreset,
                        modifier = Modifier.testTag("preset_helio_g100_button"),
                    ) {
                        Text("Aplicar Perfil Conservador (Helio G100: 2048 ctx / 4 threads / 512 tokens)")
                    }
                    Text("Tamanho de contexto (tokens)", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CONTEXT_OPTIONS.forEach { length ->
                            FilterChip(
                                selected = settings.contextLength == length,
                                onClick = { onSaveContextLength(length) },
                                label = { Text("$length") },
                                modifier = Modifier.testTag("context_chip_$length"),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Temperatura", style = MaterialTheme.typography.labelLarge)
                        Text(
                            String.format(Locale.US, "%.2f", temperatureDraft),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = temperatureDraft,
                        onValueChange = { temperatureDraft = it },
                        onValueChangeFinished = { onSaveTemperature(temperatureDraft) },
                        valueRange = 0.0f..1.5f,
                        steps = 14,
                    )

                    Text("Máximo de tokens na resposta", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MAX_TOKEN_OPTIONS.forEach { maxTokens ->
                            FilterChip(
                                selected = settings.maxOutputTokens == maxTokens,
                                onClick = { onSaveMaxOutputTokens(maxTokens) },
                                label = { Text("$maxTokens") },
                                modifier = Modifier.testTag("max_tokens_chip_$maxTokens"),
                            )
                        }
                    }

                    Text("Threads de CPU", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        THREAD_OPTIONS.forEach { threads ->
                            FilterChip(
                                selected = settings.threadsCount == threads,
                                onClick = { onSaveThreadsCount(threads) },
                                label = { Text(if (threads == 0) "Auto" else "$threads") },
                                modifier = Modifier.testTag("threads_chip_$threads"),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Modo Thinking (Qwen3.5)", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "Ativado apenas quando o modelo GGUF possui suporte explícito no template.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = settings.enableThinkingMode,
                            onCheckedChange = onSaveThinkingMode,
                            modifier = Modifier.testTag("thinking_mode_switch"),
                        )
                    }
                }
            }

            item {
                SettingsSectionCard(title = "Pesquisa Web & Ferramentas", icon = Icons.Filled.Public) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Permitir internet_search e open_url", style = MaterialTheme.typography.labelLarge)
                            Text("Usa OkHttp sem IA paga. Bloqueado quando desativado.", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = settings.allowInternetSearch, onCheckedChange = onSaveAllowInternetSearch)
                    }
                    Text("Provedor de busca", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SearchProviderType.entries.forEach { prov ->
                            FilterChip(
                                selected = settings.searchProvider == prov,
                                onClick = { onSaveSearchProvider(prov) },
                                label = { Text(prov.labelPtBr) },
                            )
                        }
                    }
                    if (settings.searchProvider == SearchProviderType.SEARXNG) {
                        OutlinedTextField(
                            value = searxngDraft,
                            onValueChange = { searxngDraft = it },
                            label = { Text("URL base da instância SearXNG (HTTPS)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { onSaveSearxngUrl(searxngDraft) },
                            enabled = searxngDraft.isNotBlank() && searxngDraft.trim() != settings.searxngBaseUrl,
                        ) { Text("Salvar URL SearXNG") }
                    }
                    Text("Máximo de passos de ferramenta por turno", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ITERATION_OPTIONS.forEach { iters ->
                            FilterChip(
                                selected = settings.maxToolIterations == iters,
                                onClick = { onSaveMaxToolIterations(iters) },
                                label = { Text("$iters iterações") },
                            )
                        }
                    }
                    Text("Timeout por ferramenta", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TIMEOUT_OPTIONS.forEach { ms ->
                            FilterChip(
                                selected = settings.toolTimeoutMs == ms,
                                onClick = { onSaveToolTimeoutMs(ms) },
                                label = { Text("${ms / 1000}s") },
                            )
                        }
                    }
                }
            }

            item {
                SettingsSectionCard(title = "Aparência", icon = Icons.Filled.Palette) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemePreference.entries.forEach { pref ->
                            FilterChip(
                                selected = settings.themePreference == pref,
                                onClick = { onSaveThemePreference(pref) },
                                label = { Text(pref.labelPtBr) },
                                modifier = Modifier.testTag("theme_chip_${pref.name}"),
                            )
                        }
                    }
                }
            }

            item {
                SettingsSectionCard(title = "Sincronização E2EE (Cloudflare)", icon = Icons.Filled.CloudSync) {
                    Text(
                        if (settings.cloudflareWorkerUrl.isBlank()) {
                            "Worker não configurado."
                        } else {
                            "Worker: ${settings.cloudflareWorkerUrl} • Sync: ${if (settings.cloudSyncEnabled) "Ativa" else "Pausada"}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    FilledTonalButton(onClick = onOpenSyncScreen) {
                        Text("Gerenciar Cofre e Pareamento")
                    }
                }
            }

            item {
                SettingsSectionCard(title = "Governança e Permissões", icon = Icons.Filled.Security) {
                    Text(
                        "• Regras imutáveis pelo modelo de IA (PermissionManager independente).\n" +
                            "• Terminal/Root desativados (Nível 4 bloqueado por padrão).\n" +
                            "• Edições, movimentações e exclusões via SAF exigem confirmação explícita.\n" +
                            "• Pastas SAF autorizadas atualmente: $safAuthorizedCount",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit,
) {
    Card(
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(text = title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}
