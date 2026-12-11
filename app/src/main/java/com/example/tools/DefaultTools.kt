package com.example.tools

import com.example.agent.MemoryManager
import com.example.agent.PermissionRiskLevel
import com.example.agent.TaskManager
import com.example.data.local.entity.MemoryCategory
import com.example.data.local.entity.MemoryScope
import com.example.files.DocumentIndexRepository
import com.example.files.SafFileManager
import com.example.search.InternetSearchManager
import org.json.JSONArray
import org.json.JSONObject

class ToolFactory(
    private val safFileManager: SafFileManager,
    private val internetSearchManager: InternetSearchManager,
    private val memoryManager: MemoryManager,
    private val taskManager: TaskManager,
    private val documentIndexRepository: DocumentIndexRepository? = null,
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
        indexSafDocumentTool(),
        searchDocumentsTool(),
        compareDocumentsTool(),
        summarizeDocumentTool(),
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
                ToolParamSpec("name", "string", true, "Nome do arquivo", maxLength = 255),
                ToolParamSpec("content", "string", true, "Conteúdo do arquivo", maxLength = 200_000),
                ToolParamSpec("mimeType", "string", false, "MIME type"),
                ToolParamSpec("disambiguate", "boolean", false, "Renomear automaticamente se já existir"),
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
                ToolParamSpec("name", "string", true, "Nome da pasta", maxLength = 255),
                ToolParamSpec("disambiguate", "boolean", false, "Renomear automaticamente se já existir"),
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
                ToolParamSpec("content", "string", true, "Novo conteúdo", maxLength = 200_000),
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
                ToolParamSpec("newName", "string", true, "Novo nome", maxLength = 255),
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
                ToolParamSpec("query", "string", true, "Consulta de busca", maxLength = 300),
                ToolParamSpec("maxResults", "integer", false, "Máximo de resultados", minInt = 1, maxInt = 15),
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
        override val description = "Baixa e extrai texto legível de uma URL HTTP/HTTPS pública."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("url", "string", true, "URL completa", maxLength = 2048),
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
        override val description = "Pesquisa memórias persistentes por palavras-chave via FTS4 (exceto PRIVATE)."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("query", "string", true, "Consulta FTS4", maxLength = 250),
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
        override val description = "Cria uma memória persistente local no Room (apenas LOCAL_ONLY ou PRIVATE)."
        override val riskLevel = PermissionRiskLevel.LEVEL_1_CONTROLLED_CREATE
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("title", "string", true, "Título curto", maxLength = 200),
                ToolParamSpec("content", "string", true, "Conteúdo", maxLength = 12_000),
                ToolParamSpec(
                    "category",
                    "string",
                    false,
                    "PREFERENCES|KNOWLEDGE|PROJECTS|DECISIONS|PERSISTENT_INSTRUCTIONS|SUMMARIES",
                    enumValues = MemoryCategory.entries.map { it.name }.toSet(),
                ),
                ToolParamSpec(
                    "scope",
                    "string",
                    false,
                    "LOCAL_ONLY ou PRIVATE (SHARED é bloqueado para criação automática)",
                    enumValues = MemoryScope.entries.map { it.name }.toSet(),
                ),
                ToolParamSpec("tags", "string", false, "Tags separadas por vírgula", maxLength = 300),
                ToolParamSpec("importance", "integer", false, "Importância 1..5", minInt = 1, maxInt = 5),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val rawScope = args.optString("scope").trim()
            if (rawScope == MemoryScope.SHARED.name) {
                return ToolExecutionResult(
                    toolName = name,
                    success = false,
                    verified = false,
                    summary = "Criação automática de memória SHARED pelo modelo é bloqueada por política de privacidade. Use LOCAL_ONLY.",
                    outputData = "",
                    errorCode = "SHARED_SCOPE_BLOCKED",
                )
            }
            val cat = MemoryCategory.entries.firstOrNull { it.name == args.optString("category") }
                ?: MemoryCategory.KNOWLEDGE
            val safeScope = if (rawScope == MemoryScope.PRIVATE.name) MemoryScope.PRIVATE else MemoryScope.LOCAL_ONLY
            val id = memoryManager.createMemory(
                category = cat,
                title = args.optString("title"),
                content = args.optString("content"),
                scope = safeScope,
                tags = args.optString("tags"),
                importance = args.optInt("importance", 3).coerceIn(1, 5),
                source = "agent_tool",
            )
            val saved = memoryManager.getById(id)
            return ToolExecutionResult(
                toolName = name,
                success = saved != null,
                verified = saved != null,
                summary = "Memória salva (#$id, escopo=${safeScope.name}).",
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
                ToolParamSpec("id", "integer", true, "ID numérico da memória", minInt = 1),
                ToolParamSpec("title", "string", true, "Novo título", maxLength = 200),
                ToolParamSpec("content", "string", true, "Novo conteúdo", maxLength = 12_000),
                ToolParamSpec(
                    "category",
                    "string",
                    false,
                    "Categoria",
                    enumValues = MemoryCategory.entries.map { it.name }.toSet(),
                ),
                ToolParamSpec(
                    "scope",
                    "string",
                    false,
                    "Escopo",
                    enumValues = MemoryScope.entries.map { it.name }.toSet(),
                ),
                ToolParamSpec("tags", "string", false, "Tags", maxLength = 300),
                ToolParamSpec("importance", "integer", false, "Importância 1..5", minInt = 1, maxInt = 5),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val id = args.optLong("id", -1L)
            val existing = memoryManager.getById(id)
                ?: return ToolExecutionResult(name, false, false, "Memória #$id não encontrada.", "", errorCode = "NOT_FOUND")
            val requestedScope = MemoryScope.entries.firstOrNull { it.name == args.optString("scope") } ?: existing.scope
            if (existing.scope != MemoryScope.SHARED && requestedScope == MemoryScope.SHARED) {
                return ToolExecutionResult(
                    toolName = name,
                    success = false,
                    verified = false,
                    summary = "Promoção de memória local/privada para SHARED pelo modelo bloqueada por segurança.",
                    outputData = "",
                    errorCode = "SHARED_SCOPE_BLOCKED",
                )
            }
            val cat = MemoryCategory.entries.firstOrNull { it.name == args.optString("category") } ?: existing.category
            memoryManager.updateMemory(
                id = id,
                category = cat,
                title = args.optString("title"),
                content = args.optString("content"),
                scope = requestedScope,
                tags = args.optString("tags", existing.tags),
                importance = args.optInt("importance", existing.importance).coerceIn(1, 5),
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
                ToolParamSpec("title", "string", true, "Título da tarefa", maxLength = 200),
                ToolParamSpec("objective", "string", true, "Objetivo", maxLength = 2000),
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

    private fun indexSafDocumentTool() = object : JarvisTool {
        override val name = "index_saf_document"
        override val description = "Indexa localmente (FTS4 com citações por página/planilha/slide/OCR) um arquivo autorizado via SAF."
        override val riskLevel = PermissionRiskLevel.LEVEL_1_CONTROLLED_CREATE
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("treeUri", "string", false, "URI da árvore SAF autorizada"),
                ToolParamSpec("documentUri", "string", true, "URI do documento SAF a indexar"),
                ToolParamSpec("forceReindex", "boolean", false, "Forçar reindexação mesmo com mesmo SHA-256"),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val repo = documentIndexRepository
                ?: return ToolExecutionResult(name, false, false, "Índice local de documentos não configurado.", "", errorCode = "INDEX_UNAVAILABLE")
            val tree = resolveTreeUri(args.optString("treeUri"))
                ?: return ToolExecutionResult(name, false, false, "Nenhuma pasta SAF autorizada.", "", errorCode = "NO_SAF_TREE")
            val docUri = args.optString("documentUri")
            return repo.indexSafDocument(tree, docUri, args.optBoolean("forceReindex", false)).fold(
                onSuccess = { src ->
                    val json = JSONObject().apply {
                        put("documentUri", src.documentUri)
                        put("displayName", src.displayName)
                        put("formatLabel", src.formatLabel)
                        put("totalChunks", src.totalChunks)
                        put("ocrApplied", src.ocrApplied)
                    }.toString()
                    ToolExecutionResult(name, true, true, "'${src.displayName}' indexado (${src.totalChunks} trechos).", json)
                },
                onFailure = { e ->
                    ToolExecutionResult(name, false, false, e.message ?: "Falha ao indexar documento.", "", errorCode = "INDEX_FAILED")
                },
            )
        }
    }

    private fun searchDocumentsTool() = object : JarvisTool {
        override val name = "search_documents"
        override val description = "Busca trechos indexados em documentos locais via FTS4 retornando nome e citação de origem."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("query", "string", true, "Termos para buscar nos documentos indexados", maxLength = 250),
                ToolParamSpec("documentUri", "string", false, "Filtrar por URI específico (opcional)"),
                ToolParamSpec("limit", "integer", false, "Máximo de trechos", minInt = 1, maxInt = 30),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val repo = documentIndexRepository
                ?: return ToolExecutionResult(name, false, false, "Índice local de documentos não configurado.", "", errorCode = "INDEX_UNAVAILABLE")
            val hits = repo.searchDocuments(
                query = args.optString("query"),
                documentUri = args.optString("documentUri").takeIf { it.isNotBlank() },
                limit = args.optInt("limit", 12),
            )
            val arr = JSONArray().apply {
                hits.forEach { hit ->
                    put(JSONObject().apply {
                        put("documentUri", hit.documentUri)
                        put("documentName", hit.documentName)
                        put("citationLabel", hit.citationLabel)
                        put("chunkIndex", hit.chunkIndex)
                        put("snippet", hit.snippet)
                    })
                }
            }.toString()
            return ToolExecutionResult(name, true, true, "${hits.size} trechos encontrados no índice local.", arr)
        }
    }

    private fun compareDocumentsTool() = object : JarvisTool {
        override val name = "compare_documents"
        override val description = "Compara dois documentos já indexados destacando citações e pontos em comum."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("documentUriA", "string", true, "URI do primeiro documento indexado"),
                ToolParamSpec("documentUriB", "string", true, "URI do segundo documento indexado"),
                ToolParamSpec("topic", "string", false, "Tópico específico para focar a comparação", maxLength = 200),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val repo = documentIndexRepository
                ?: return ToolExecutionResult(name, false, false, "Índice local de documentos não configurado.", "", errorCode = "INDEX_UNAVAILABLE")
            return repo.compareDocuments(
                documentUriA = args.optString("documentUriA"),
                documentUriB = args.optString("documentUriB"),
                topic = args.optString("topic").takeIf { it.isNotBlank() },
            ).fold(
                onSuccess = { report ->
                    ToolExecutionResult(
                        name,
                        true,
                        true,
                        "Comparação concluída entre '${report.documentAName}' e '${report.documentBName}'.",
                        report.summaryText,
                    )
                },
                onFailure = { e ->
                    ToolExecutionResult(name, false, false, e.message ?: "Falha na comparação.", "", errorCode = "COMPARE_FAILED")
                },
            )
        }
    }

    private fun summarizeDocumentTool() = object : JarvisTool {
        override val name = "summarize_document"
        override val description = "Carrega trechos estruturados com citações de um documento indexado para resumo fundamentado."
        override val riskLevel = PermissionRiskLevel.LEVEL_0_READ
        override val schema = ToolSchema(
            listOf(
                ToolParamSpec("documentUri", "string", true, "URI do documento indexado"),
                ToolParamSpec("maxChunks", "integer", false, "Quantidade máxima de trechos", minInt = 1, maxInt = 40),
            ),
        )

        override suspend fun execute(args: JSONObject): ToolExecutionResult {
            val repo = documentIndexRepository
                ?: return ToolExecutionResult(name, false, false, "Índice local de documentos não configurado.", "", errorCode = "INDEX_UNAVAILABLE")
            return repo.summarizeDocumentStructure(
                documentUri = args.optString("documentUri"),
                maxChunks = args.optInt("maxChunks", 12),
            ).fold(
                onSuccess = { (src, chunks) ->
                    val text = buildString {
                        appendLine("Documento: ${src.displayName} (${src.formatLabel}, ${src.totalChunks} trechos)")
                        chunks.forEach { ch ->
                            appendLine("[${ch.citationLabel}] ${ch.content}")
                        }
                    }.trim()
                    ToolExecutionResult(name, true, true, "${chunks.size} trechos carregados para resumo.", text)
                },
                onFailure = { e ->
                    ToolExecutionResult(name, false, false, e.message ?: "Documento não encontrado no índice.", "", errorCode = "SUMMARIZE_FAILED")
                },
            )
        }
    }
}
