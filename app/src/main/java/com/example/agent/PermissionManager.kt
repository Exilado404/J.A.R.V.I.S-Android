package com.example.agent

import com.example.data.local.dao.PendingApprovalDao
import com.example.data.local.entity.ApprovalStatus
import com.example.data.local.entity.PendingApprovalEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.util.UUID

enum class PermissionRiskLevel(val level: Int, val labelPtBr: String) {
    LEVEL_0_READ(0, "Nível 0 — Leitura local segura"),
    LEVEL_1_CONTROLLED_CREATE(1, "Nível 1 — Criação controlada"),
    LEVEL_2_MODIFY(2, "Nível 2 — Modificação (requer aprovação)"),
    LEVEL_3_DESTRUCTIVE_OR_EXEC(3, "Nível 3 — Exclusão / Execução (confirmação obrigatória)"),
    LEVEL_4_ADMIN(4, "Nível 4 — Administrativo (bloqueado por padrão)"),
}

enum class PermissionDecision {
    ALLOWED,
    REQUIRES_USER_CONFIRMATION,
    DENIED_BY_POLICY,
}

data class PermissionPolicySnapshot(
    val autonomousExecutorActive: Boolean,
    val terminalEnabled: Boolean,
    val safTreeAuthorizedCount: Int,
    val systemSettingsModificationAllowed: Boolean,
)

/**
 * Controla políticas de segurança de forma estritamente independente do modelo de IA.
 * Nenhum prompt ou chamada de ferramenta do LLM pode alterar regras ou autoaprovar ações sensíveis.
 */
class PermissionManager(
    private val pendingApprovalDao: PendingApprovalDao? = null,
    private val safCountProvider: suspend () -> Int = { 0 },
) {
    fun evaluateAction(
        riskLevel: PermissionRiskLevel,
        explicitUserApproval: Boolean = false,
    ): PermissionDecision = when (riskLevel) {
        PermissionRiskLevel.LEVEL_0_READ -> PermissionDecision.ALLOWED
        PermissionRiskLevel.LEVEL_1_CONTROLLED_CREATE ->
            if (explicitUserApproval) PermissionDecision.ALLOWED else PermissionDecision.ALLOWED
        PermissionRiskLevel.LEVEL_2_MODIFY,
        PermissionRiskLevel.LEVEL_3_DESTRUCTIVE_OR_EXEC ->
            if (explicitUserApproval) PermissionDecision.ALLOWED else PermissionDecision.REQUIRES_USER_CONFIRMATION
        PermissionRiskLevel.LEVEL_4_ADMIN -> PermissionDecision.DENIED_BY_POLICY
    }

    fun observePendingApprovals(): Flow<List<PendingApprovalEntity>> =
        pendingApprovalDao?.observePending() ?: flowOf(emptyList())

    suspend fun enqueueApproval(
        taskId: String?,
        conversationId: String?,
        toolName: String,
        riskLevel: PermissionRiskLevel,
        argumentsJson: String,
        summaryPtBr: String,
    ): PendingApprovalEntity {
        val entity = PendingApprovalEntity(
            id = UUID.randomUUID().toString(),
            taskId = taskId,
            conversationId = conversationId,
            toolName = toolName,
            riskLevel = riskLevel.name,
            argumentsJson = argumentsJson,
            summaryPtBr = summaryPtBr,
            status = ApprovalStatus.PENDING,
            createdAt = System.currentTimeMillis(),
            resolvedAt = null,
        )
        pendingApprovalDao?.upsert(entity)
        return entity
    }

    suspend fun getApproval(id: String): PendingApprovalEntity? = pendingApprovalDao?.getById(id)

    suspend fun resolveApproval(id: String, approved: Boolean) {
        pendingApprovalDao?.resolve(
            id = id,
            status = if (approved) ApprovalStatus.APPROVED else ApprovalStatus.DENIED,
            resolvedAt = System.currentTimeMillis(),
        )
    }

    suspend fun collectPolicySnapshot(): PermissionPolicySnapshot =
        PermissionPolicySnapshot(
            autonomousExecutorActive = true,
            terminalEnabled = false,
            safTreeAuthorizedCount = runCatching { safCountProvider() }.getOrDefault(0),
            systemSettingsModificationAllowed = false,
        )

    fun getPolicySnapshot(): PermissionPolicySnapshot =
        PermissionPolicySnapshot(
            autonomousExecutorActive = false,
            terminalEnabled = false,
            safTreeAuthorizedCount = 0,
            systemSettingsModificationAllowed = false,
        )
}
