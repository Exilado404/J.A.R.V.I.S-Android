package com.example.tools

import com.example.agent.AuditLogger
import com.example.agent.PermissionDecision
import com.example.agent.PermissionManager
import com.example.data.repository.SettingsRepository
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

class ToolRegistry(
    tools: List<JarvisTool>,
    private val permissionManager: PermissionManager,
    private val auditLogger: AuditLogger,
    private val settingsRepository: SettingsRepository,
) {
    private val toolMap: Map<String, JarvisTool> = tools.associateBy { it.name }

    fun listTools(): List<JarvisTool> = toolMap.values.toList()

    fun getTool(name: String): JarvisTool? = toolMap[name]

    fun describeForSystemPrompt(): String = toolMap.values.joinToString("\n") { tool ->
        "- ${tool.name}(${tool.schema.describeCompact()}) [${tool.riskLevel.name}]: ${tool.description}"
    }

    suspend fun invokeTool(
        toolName: String,
        arguments: JSONObject,
        taskId: String? = null,
        conversationId: String? = null,
        explicitUserApproval: Boolean = false,
    ): ToolExecutionResult {
        val startMs = System.currentTimeMillis()
        val tool = toolMap[toolName]
        if (tool == null) {
            auditLogger.recordOperation(
                toolName = toolName,
                riskLevel = "UNKNOWN",
                decision = "REJECTED",
                targetSummary = toolName,
                outcome = "TOOL_NOT_FOUND",
                verified = false,
                durationMs = System.currentTimeMillis() - startMs,
            )
            return ToolExecutionResult(
                toolName = toolName,
                success = false,
                verified = false,
                summary = "Ferramenta desconhecida: '$toolName'.",
                outputData = "",
                errorCode = "TOOL_NOT_FOUND",
            )
        }

        val validationErrors = tool.schema.validate(arguments)
        if (validationErrors.isNotEmpty()) {
            val msg = validationErrors.joinToString(" ")
            auditLogger.recordOperation(
                toolName = tool.name,
                riskLevel = tool.riskLevel.name,
                decision = "VALIDATION_FAILED",
                targetSummary = arguments.toString().take(120),
                outcome = msg,
                verified = false,
                durationMs = System.currentTimeMillis() - startMs,
            )
            return ToolExecutionResult(
                toolName = tool.name,
                success = false,
                verified = false,
                summary = msg,
                outputData = "",
                errorCode = "SCHEMA_VALIDATION_ERROR",
            )
        }

        val decision = permissionManager.evaluateAction(tool.riskLevel, explicitUserApproval)
        when (decision) {
            PermissionDecision.DENIED_BY_POLICY -> {
                auditLogger.recordOperation(
                    toolName = tool.name,
                    riskLevel = tool.riskLevel.name,
                    decision = "DENIED_BY_POLICY",
                    targetSummary = arguments.toString().take(120),
                    outcome = "Ação administrativa bloqueada por política.",
                    verified = true,
                    durationMs = System.currentTimeMillis() - startMs,
                )
                return ToolExecutionResult(
                    toolName = tool.name,
                    success = false,
                    verified = false,
                    summary = "Ação negada pela política de segurança (${tool.riskLevel.labelPtBr}).",
                    outputData = "",
                    errorCode = "DENIED_BY_POLICY",
                )
            }
            PermissionDecision.REQUIRES_USER_CONFIRMATION -> {
                val approval = permissionManager.enqueueApproval(
                    taskId = taskId,
                    conversationId = conversationId,
                    toolName = tool.name,
                    riskLevel = tool.riskLevel,
                    argumentsJson = arguments.toString(),
                    summaryPtBr = "Ferramenta '${tool.name}' (${tool.riskLevel.labelPtBr}): ${arguments.toString().take(180)}",
                )
                auditLogger.recordOperation(
                    toolName = tool.name,
                    riskLevel = tool.riskLevel.name,
                    decision = "REQUIRES_USER_CONFIRMATION",
                    targetSummary = approval.id,
                    outcome = "Aguardando aprovação explícita do usuário.",
                    verified = false,
                    durationMs = System.currentTimeMillis() - startMs,
                )
                return ToolExecutionResult(
                    toolName = tool.name,
                    success = false,
                    verified = false,
                    summary = "Aprovação do usuário obrigatória antes de executar '${tool.name}'.",
                    outputData = "",
                    requiresApprovalId = approval.id,
                    errorCode = "APPROVAL_REQUIRED",
                )
            }
            PermissionDecision.ALLOWED -> Unit
        }

        val timeoutMs = settingsRepository.getSettings().toolTimeoutMs.coerceIn(3000L, 120000L)
        return try {
            val result = withTimeout(timeoutMs) {
                tool.execute(arguments)
            }
            auditLogger.recordOperation(
                toolName = tool.name,
                riskLevel = tool.riskLevel.name,
                decision = if (explicitUserApproval) "ALLOWED_USER_APPROVED" else "ALLOWED",
                targetSummary = arguments.toString().take(120),
                outcome = result.summary,
                verified = result.verified,
                durationMs = System.currentTimeMillis() - startMs,
            )
            result
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException && t !is kotlinx.coroutines.TimeoutCancellationException) {
                throw t
            }
            val msg = "Falha ou timeout ao executar '${tool.name}': ${t.message ?: t::class.java.simpleName}"
            auditLogger.recordOperation(
                toolName = tool.name,
                riskLevel = tool.riskLevel.name,
                decision = "EXECUTION_ERROR",
                targetSummary = arguments.toString().take(120),
                outcome = msg,
                verified = false,
                durationMs = System.currentTimeMillis() - startMs,
            )
            ToolExecutionResult(
                toolName = tool.name,
                success = false,
                verified = false,
                summary = msg,
                outputData = "",
                errorCode = "TOOL_EXECUTION_ERROR",
            )
        }
    }
}
