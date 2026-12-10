package com.example.tools

import com.example.agent.MemoryManager
import com.example.agent.PermissionRiskLevel
import com.example.agent.TaskManager
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryScope
import com.example.data.local.entity.TaskStatus
import com.example.files.SafFileManager
import com.example.search.InternetSearchManager
import org.json.JSONArray
import org.json.JSONObject

class ToolFactory(
    private val safFileManager: SafFileManager,
    private val internetSearchManager: InternetSearchManager,
    private val memoryManager: MemoryManager,
    private val taskManager: TaskManager,
) {
    fun buildAllTools(): List<JarvisTool> = listOf(
        listFilesTool(),
        readFileTool(),
        searchFilesTool(),
        createFileTool(),
        createDirectoryTool(),
        editFileTool(),
        renameFileTool(),
        copyFileTool(),
        moveFileTool(),
        deleteFileTool(),
        internetSearchTool(),
        openUrlTool(),
        memorySearchTool(),
        memoryCreateTool(),
        memoryUpdateTool(),
        taskCreateTool(),
        taskStatusTool(),
    )

    private suspend fun resolveTreeUri(explicit: String): String? {
        if (explicit.isNotBlank()) return explicit
        return safFileManager.getAuthorizedTreesOnce().firstOrNull()?.uri
    }

    private fun listFilesTool() = object : JarvisTool {
        override val name = "list_files"
        override val description = "Lista arquivos e pastas dentro de uma pasta SAF autorizada."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF autorizada (opcional se houver única)"),
                ToolParamSpec("folderUri", "string", false, "URI da subpasta"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val folder = args.optString("folderUri").takeIf { it.isNotBlank() }
            return safFileManager.listFiles(tree, folder).fold(
                onSuccess = { items ->
                    val json = JSONArray().apply {
                        items.forEach {
                            put(JSONObject().apply {
                                put("uri", it.uri)
                                put("name", it.name)
                                put("isDirectory", it.isDirectory)
                                put("sizeBytes", it.sizeBytes)
                            })
                        }
                    }.toString()
                    ToolExecutionResult(name, true, true, "${items.size} itens encontrados.", json)
                },
                onFailure = { e ->
                    ToolExecutionResult(name, false, false, e.message ?: "Falha ao listar.", "", errorCode = "SAF_LIST_ERROR")
                },
            )
        }
    }

    private fun readFileTool() = object : JarvisTool {
        override val name = "read_file"
        override val description = "Lê conteúdo textual de um arquivo dentro da pasta SAF autorizada."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("documentUri", "string", true, "URI do documento a ler"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val docUri = args.optString("documentUri")
            return safFileManager.readFileText(tree, docUri).fold(
                onSuccess = { text ->
                    ToolExecutionResult(name, true, true, "Arquivo lido (${text.length} chars).", text)
                },
                onFailure = { e ->
                    ToolExecutionResult(name, false, false, e.message ?: "Falha ao ler.", "", errorCode = "SAF_READ_ERROR")
                },
            )
        }
    }

    private fun searchFilesTool() = object : JarvisTool {
        override val name = "search_files"
        override val description = "Busca arquivos por nome dentro da pasta SAF autorizada."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("query", "string", true, "Termo de busca no nome"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val query = args.optString("query")
            return safFileManager.searchFiles(tree, query).fold(
                onSuccess = { items ->
                    val arr = JSONArray().apply {
                        items.forEach {
                            put(JSONObject().apply {
                                put("uri", it.uri)
                                put("name", it.name)
                                put("isDirectory", it.isDirectory)
                            })
                        }
                    }.toString()
                    ToolExecutionResult(name, true, true, "${items.size} correspondências encontradas.", arr)
                },
                onFailure = { e ->
                    ToolExecutionResult(name, false, false, e.message ?: "Erro na busca.", "", errorCode = "SAF_SEARCH_ERROR")
                },
            )
        }
    }

    private fun createFileTool() = object : JarvisTool {
        override val name = "create_file"
        override val description = "Cria um arquivo dentro da pasta SAF autorizada."
        override val riskLevel = PermissionRiskLevel.LEVEL_1_CONTROLLED_CREATE
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("parentUri", "string", false, "URI da subpasta"),
                ToolParamSpec("name", "string", true, "Nome do arquivo"),
                ToolParamSpec("content", "string", true, "Conteúdo do arquivo"),
                ToolParamSpec("mimeType", "string", false, "MIME type"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val outcome = safFileManager.createFile(
                treeUriString = tree,
                parentUriString = args.optString("parentUri").takeIf { it.isNotBlank() },
                name = args.optString("name"),
                content = args.optString("content"),
                mimeType = args.optString("mimeType").ifBlank { "text/plain" },
                disambiguateOnDuplicate = args.optBoolean("disambiguate", true),
            )
            return ToolExecutionResult(
                toolName = name,
                success = outcome.success,
                verified = outcome.success && outcome.item != null,
                summary = outcome.message,
                outputData = outcome.item?.uri.orEmpty(),
                errorCode = if (outcome.success) null else "CREATE_FILE_FAILED",
            )
        }
    }

    private fun createDirectoryTool() = object : JarvisTool {
        override val name = "create_directory"
        override val description = "Cria uma subpasta dentro da pasta SAF autorizada."
        override val riskLevel = PermissionRiskLevel.LEVEL_1_CONTROLLED_CREATE
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("parentUri", "string", false, "URI da pasta pai"),
                ToolParamSpec("name", "string", true, "Nome da pasta"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val outcome = safFileManager.createDirectory(
                treeUriString = tree,
                parentUriString = args.optString("parentUri").takeIf { it.isNotBlank() },
                name = args.optString("name"),
                disambiguateOnDuplicate = args.optBoolean("disambiguate", true),
            )
            return ToolExecutionResult(
                toolName = name,
                success = outcome.success,
                verified = outcome.success && outcome.item != null,
                summary = outcome.message,
                outputData = outcome.item?.uri.orEmpty(),
                errorCode = if (outcome.success) null else "CREATE_DIR_FAILED",
            )
        }
    }

    private fun editFileTool() = object : JarvisTool {
        override val name = "edit_file"
        override val description = "Sobrescreve ou anexa conteúdo a um arquivo SAF existente (requer aprovação)."
        override val riskLevel = PermissionRiskLevel.LEVEL_2_MODIFY
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("documentUri", "string", true, "URI do arquivo"),
                ToolParamSpec("content", "string", true, "Novo conteúdo"),
                ToolParamSpec("append", "boolean", false, "Anexar ao final"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val outcome = safFileManager.editFile(
                treeUriString = tree,
                documentUriString = args.optString("documentUri"),
                content = args.optString("content"),
                append = args.optBoolean("append", false),
            )
            return ToolExecutionResult(
                toolName = name,
                success = outcome.success,
                verified = outcome.success && outcome.sha256 != null,
                summary = outcome.message,
                outputData = outcome.sha256.orEmpty(),
                errorCode = if (outcome.success) null else "EDIT_FILE_FAILED",
            )
        }
    }

    private fun renameFileTool() = object : JarvisTool {
        override val name = "rename_file"
        override val description = "Renomeia um item dentro da pasta SAF autorizada (requer aprovação)."
        override val riskLevel = PermissionRiskLevel.LEVEL_2_MODIFY
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("parentUri", "string", false, "URI da pasta pai"),
                ToolParamSpec("documentUri", "string", true, "URI do documento"),
                ToolParamSpec("newName", "string", true, "Novo nome"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val outcome = safFileManager.renameFile(
                treeUriString = tree,
                parentUriString = args.optString("parentUri").takeIf { it.isNotBlank() },
                documentUriString = args.optString("documentUri"),
                newName = args.optString("newName"),
            )
            return ToolExecutionResult(
                toolName = name,
                success = outcome.success,
                verified = outcome.success && outcome.item != null,
                summary = outcome.message,
                outputData = outcome.item?.uri.orEmpty(),
                errorCode = if (outcome.success) null else "RENAME_FAILED",
            )
        }
    }

    private fun copyFileTool() = object : JarvisTool {
        override val name = "copy_file"
        override val description = "Copia um arquivo dentro da pasta SAF com verificação SHA-256."
        override val riskLevel = PermissionRiskLevel.LEVEL_1_CONTROLLED_CREATE
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("sourceUri", "string", true, "URI de origem"),
                ToolParamSpec("destParentUri", "string", false, "URI da pasta destino"),
                ToolParamSpec("newName", "string", false, "Nome opcional no destino"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val outcome = safFileManager.copyFile(
                treeUriString = tree,
                sourceDocUriString = args.optString("sourceUri"),
                destParentUriString = args.optString("destParentUri").takeIf { it.isNotBlank() },
                newName = args.optString("newName").takeIf { it.isNotBlank() },
            )
            return ToolExecutionResult(
                toolName = name,
                success = outcome.success,
                verified = outcome.success && outcome.sha256 != null,
                summary = outcome.message,
                outputData = outcome.item?.uri.orEmpty(),
                errorCode = if (outcome.success) null else "COPY_FAILED",
            )
        }
    }

    private fun moveFileTool() = object : JarvisTool {
        override val name = "move_file"
        override val description = "Move arquivo via cópia + SHA-256 verificado antes de remover origem (requer aprovação)."
        override val riskLevel = PermissionRiskLevel.LEVEL_2_MODIFY
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("sourceUri", "string", true, "URI de origem"),
                ToolParamSpec("destParentUri", "string", false, "URI da pasta destino"),
                ToolParamSpec("newName", "string", false, "Nome opcional no destino"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val outcome = safFileManager.moveFile(
                treeUriString = tree,
                sourceDocUriString = args.optString("sourceUri"),
                destParentUriString = args.optString("destParentUri").takeIf { it.isNotBlank() },
                newName = args.optString("newName").takeIf { it.isNotBlank() },
            )
            return ToolExecutionResult(
                toolName = name,
                success = outcome.success,
                verified = outcome.success && outcome.sha256 != null,
                summary = outcome.message,
                outputData = outcome.item?.uri.orEmpty(),
                errorCode = if (outcome.success) null else "MOVE_FAILED",
            )
        }
    }

    private fun deleteFileTool() = object : JarvisTool {
        override val name = "delete_file"
        override val description = "Exclui um item da pasta SAF autorizada (requer confirmação explícita)."
        override val riskLevel = PermissionRiskLevel.LEVEL_3_DESTRUCTIVE_OR_EXEC
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF"),
                ToolParamSpec("documentUri", "string", true, "URI do documento"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val outcome = safFileManager.deleteFile(tree, args.optString("documentUri"))
            return ToolExecutionResult(
                toolName = name,
                success = outcome.success,
                verified = outcome.success,
                summary = outcome.message,
                outputData = "",
                errorCode = if (outcome.success) null else "DELETE_FAILED",
            )
        }
    }

    private fun internetSearchTool() = object : JarvisTool {
        override val name = "internet_search"
        override val description = "Pesquisa na internet sem API paga (DuckDuckGo / SearXNG configurável) com fontes reais."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("query", "string", true, "Consulta de busca"),
                ToolParamSpec("maxResults", "integer", false, "Máximo de resultados"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val resp = internetSearchManager.search(
                query = args.optString("query"),
                maxResults = args.optInt("maxResults", 6),
            )
            if (!resp.success) {
                return ToolExecutionResult(
                    name,
                    false,
                    false,
                    resp.errorMessage ?: "Falha na busca.",
                    "",
                    errorCode = "SEARCH_FAILED",
                )
            }
            val arr = JSONArray().apply {
                resp.results.forEach {
                    put(JSONObject().apply {
                        put("title", it.title)
                        put("url", it.url)
                        put("snippet", it.snippet)
                        put("source", it.source)
                    })
                }
            }.toString()
            return ToolExecutionResult(
                name,
                true,
                true,
                "${resp.results.size} resultados reais via ${resp.providerUsed.labelPtBr}.",
                arr,
            )
        }
    }

    private fun openUrlTool() = object : JarvisTool {
        override val name = "open_url"
        override val description = "Baixa e extrai texto legível de uma URL HTTP/HTTPS."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("url", "string", true, "URL completa"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val page = internetSearchManager.openUrl(args.optString("url"))
            return if (page.success) {
                val json = JSONObject().apply {
                    put("url", page.url)
                    put("title", page.title ?: "")
                    put("statusCode", page.statusCode ?: 0)
                    put("truncated", page.truncated)
                    put("textContent", page.textContent)
                }.toString()
                ToolExecutionResult(name, true, true, "Página lida (${page.textContent.length} chars).", json)
            } else {
                ToolExecutionResult(name, false, false, page.errorMessage ?: "Falha ao abrir URL.", "", errorCode = "OPEN_URL_FAILED")
            }
        }
    }

    private fun memorySearchTool() = object : JarvisTool {
        override val name = "memory_search"
        override val description = "Pesquisa memórias persistentes por palavras-chave via FTS4."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("query", "string", true, "Consulta FTS4"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val results = memoryManager.searchOnce(args.optString("query"))
                .filter { it.scope != MemoryScope.PRIVATE }
            val arr = JSONArray().apply {
                results.forEach {
                    put(JSONObject().apply {
                        put("id", it.id)
                        put("globalId", it.globalId)
                        put("category", it.category.name)
                        put("title", it.title)
                        put("content", it.content)
                        put("scope", it.scope.name)
                    })
                }
            }.toString()
            return ToolExecutionResult(name, true, true, "${results.size} memórias encontradas.", arr)
        }
    }

    private fun memoryCreateTool() = object : JarvisTool {
        override val name = "memory_create"
        override val description = "Cria uma memória persistente no Room com deduplicação."
        override val riskLevel = PermissionRiskLevel.LEVEL_1_CONTROLLED_CREATE
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("title", "string", true, "Título curto"),
                ToolParamSpec("content", "string", true, "Conteúdo"),
                ToolParamSpec("category", "string", false, "PREFERENCES|KNOWLEDGE|PROJECTS|DECISIONS|PERSISTENT_INSTRUCTIONS|SUMMARIES"),
                ToolParamSpec("scope", "string", false, "LOCAL_ONLY|SHARED|PRIVATE"),
                ToolParamSpec("tags", "string", false, "Tags separadas por vírgula"),
                ToolParamSpec("importance", "integer", false, "Importância 1..5"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val cat = MemoryCategory.entries.firstOrNull { it.name == args.optString("category") }
                ?: MemoryCategory.KNOWLEDGE
            val scope = MemoryScope.entries.firstOrNull { it.name == args.optString("scope") }
                ?: MemoryScope.LOCAL_ONLY
            val id = memoryManager.createMemory(
                category = cat,
                title = args.optString("title"),
                content = args.optString("content"),
                scope = scope,
                tags = args.optString("tags"),
                importance = args.optInt("importance", 3),
                source = "agent_tool",
            )
            val saved = memoryManager.getById(id)
            return ToolExecutionResult(
                toolName = name,
                success = saved != null,
                verified = saved != null,
                summary = "Memória salva (#$id).",
                outputData = saved?.globalId ?: id.toString(),
            )
        }
    }

    private fun memoryUpdateTool() = object : JarvisTool {
        override val name = "memory_update"
        override val description = "Atualiza uma memória existente preservando versão no histórico (requer aprovação)."
        override val riskLevel = PermissionRiskLevel.LEVEL_2_MODIFY
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("id", "integer", true, "ID numérico da memória"),
                ToolParamSpec("title", "string", true, "Novo título"),
                ToolParamSpec("content", "string", true, "Novo conteúdo"),
                ToolParamSpec("category", "string", false, "Categoria"),
                ToolParamSpec("scope", "string", false, "Escopo"),
                ToolParamSpec("tags", "string", false, "Tags"),
                ToolParamSpec("importance", "integer", false, "Importância"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val id = args.optLong("id", -1L)
            val existing = memoryManager.getById(id)
                ?: return ToolExecutionResult(name, false, false, "Memória #$id não encontrada.", "", errorCode = "NOT_FOUND")
            val cat = MemoryCategory.entries.firstOrNull { it.name == args.optString("category") } ?: existing.category
            val scope = MemoryScope.entries.firstOrNull { it.name == args.optString("scope") } ?: existing.scope
            memoryManager.updateMemory(
                id = id,
                category = cat,
                title = args.optString("title"),
                content = args.optString("content"),
                scope = scope,
                tags = args.optString("tags", existing.tags),
                importance = args.optInt("importance", existing.importance),
            )
            val updated = memoryManager.getById(id)
            return ToolExecutionResult(
                toolName = name,
                success = updated != null && updated.version > existing.version,
                verified = updated != null && updated.version > existing.version,
                summary = "Memória #$id atualizada para versão ${updated?.version}.",
                outputData = updated?.globalId.orEmpty(),
            )
        }
    }

    private fun taskCreateTool() = object : JarvisTool {
        override val name = "task_create"
        override val description = "Cria uma tarefa persistente no Room com etapas iniciais."
        override val riskLevel = PermissionRiskLevel.LEVEL_1_CONTROLLED_CREATE
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("title", "string", true, "Título da tarefa"),
                ToolParamSpec("objective", "string", true, "Objetivo"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val task = taskManager.createTask(
                title = args.optString("title"),
                objective = args.optString("objective"),
            )
            return ToolExecutionResult(name, true, true, "Tarefa criada: ${task.id}", task.id)
        }
    }

    private fun taskStatusTool() = object : JarvisTool {
        override val name = "task_status"
        override val description = "Consulta ou lista tarefas e estados atuais."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("taskId", "string", false, "ID da tarefa"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val taskId = args.optString("taskId")
            return if (taskId.isNotBlank()) {
                val t = taskManager.getTaskOnce(taskId)
                    ?: return ToolExecutionResult(name, false, false, "Tarefa '$taskId' não encontrada.", "", errorCode = "NOT_FOUND")
                val json = JSONObject().apply {
                    put("id", t.task.id)
                    put("title", t.task.title)
                    put("status", t.task.status.name)
                    put("notes", t.task.notes)
                    put("steps", t.steps.size)
                }.toString()
                ToolExecutionResult(name, true, true, "Tarefa '${t.task.title}': ${t.task.status.labelPtBr}.", json)
            } else {
                val all = taskManager.getAllTasksOnce().take(15)
                val arr = JSONArray().apply {
                    all.forEach {
                        put(JSONObject().apply {
                            put("id", it.task.id)
                            put("title", it.task.title)
                            put("status", it.task.status.name)
                        })
                    }
                }.toString()
                ToolExecutionResult(name, true, true, "${all.size} tarefas listadas.", arr)
            }
        }
    }
}
