package com.example.agent

import com.example.crypto.JarvisCrypto
import com.example.crypto.Rfc8785CanonicalJson
import com.example.data.local.dao.PendingApprovalDao
import com.example.data.local.entity.ApprovalStatus
import com.example.data.local.entity.PendingApprovalEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.json.JSONObject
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

sealed interface ApprovalClaimOutcome {
    data class Claimed(val entity: PendingApprovalEntity) : ApprovalClaimOutcome
    data class Rejected(val reason: String) : ApprovalClaimOutcome
}

/**
 * Controla políticas de segurança de forma estritamente independente do modelo de IA.
 * Aprovações pendentes usam claim atômico CAS (single-use), hash canônico dos argumentos (argsHash) e TTL.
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
        ttlMs: Long = DEFAULT_APPROVAL_TTL_MS,
    ): PendingApprovalEntity {
        val now = System.currentTimeMillis()
        pendingApprovalDao?.expireStalePending(now)
        val argsHash = computeArgsHash(toolName, argumentsJson)
        val entity = PendingApprovalEntity(
            id = UUID.randomUUID().toString(),
            taskId = taskId,
            conversationId = conversationId,
            toolName = toolName,
            riskLevel = riskLevel.name,
            argumentsJson = argumentsJson,
            argsHash = argsHash,
            summaryPtBr = summaryPtBr,
            status = ApprovalStatus.PENDING,
            createdAt = now,
            expiresAt = now + ttlMs.coerceAtLeast(1_000L),
            resolvedAt = null,
            executionSummary = "",
        )
        pendingApprovalDao?.upsert(entity)
        return entity
    }

    suspend fun getApproval(id: String): PendingApprovalEntity? = pendingApprovalDao?.getById(id)

    suspend fun claimApprovalForExecution(id: String): ApprovalClaimOutcome {
        val dao = pendingApprovalDao
            ?: return ApprovalClaimOutcome.Rejected("DAO de aprovações indisponível.")
        val now = System.currentTimeMillis()
        dao.expireStalePending(now)
        val current = dao.getById(id)
            ?: return ApprovalClaimOutcome.Rejected("Solicitação de aprovação não encontrada.")

        if (current.status != ApprovalStatus.PENDING) {
            return ApprovalClaimOutcome.Rejected("Solicitação já processada (estado: ${current.status.labelPtBr}).")
        }
        if (current.expiresAt in 1..now) {
            return ApprovalClaimOutcome.Rejected("Solicitação expirada antes da confirmação.")
        }

        val claimedRows = dao.claimPendingForExecution(id, now)
        if (claimedRows != 1) {
            val latest = dao.getById(id)
            val reason = when (latest?.status) {
                ApprovalStatus.EXPIRED -> "Solicitação expirada."
                ApprovalStatus.APPROVED, ApprovalStatus.EXECUTING -> "Aprovação já consumida."
                ApprovalStatus.DENIED -> "Solicitação já foi negada."
                else -> "Não foi possível reivindicar aprovação para execução."
            }
            return ApprovalClaimOutcome.Rejected(reason)
        }

        val claimed = dao.getById(id)
            ?: return ApprovalClaimOutcome.Rejected("Solicitação desapareceu após reivindicação.")
        if (claimed.argsHash.isNotBlank()) {
            val recomputed = computeArgsHash(claimed.toolName, claimed.argumentsJson)
            if (recomputed != claimed.argsHash) {
                dao.finishExecuting(
                    id = id,
                    finalStatus = ApprovalStatus.DENIED,
                    resolvedAt = System.currentTimeMillis(),
                    executionSummary = "Bloqueada: divergência de integridade argsHash.",
                )
                return ApprovalClaimOutcome.Rejected("Integridade dos argumentos violada (argsHash divergente).")
            }
        }
        return ApprovalClaimOutcome.Claimed(claimed)
    }

    suspend fun finishClaimedApproval(id: String, succeeded: Boolean, summary: String) {
        pendingApprovalDao?.finishExecuting(
            id = id,
            finalStatus = if (succeeded) ApprovalStatus.APPROVED else ApprovalStatus.DENIED,
            resolvedAt = System.currentTimeMillis(),
            executionSummary = summary.take(300),
        )
    }

    suspend fun denyApproval(id: String, reason: String = "Negada pelo usuário"): Boolean {
        val dao = pendingApprovalDao ?: return false
        val now = System.currentTimeMillis()
        dao.expireStalePending(now)
        return dao.denyPending(id, now, reason) == 1
    }

    suspend fun resolveApproval(id: String, approved: Boolean) {
        if (approved) {
            pendingApprovalDao?.resolve(
                id = id,
                status = ApprovalStatus.APPROVED,
                resolvedAt = System.currentTimeMillis(),
            )
        } else {
            denyApproval(id)
        }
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

    companion object {
        const val DEFAULT_APPROVAL_TTL_MS = 10 * 60 * 1000L

        fun computeArgsHash(toolName: String, argumentsJson: String): String {
            val canonicalArgs = runCatching {
                Rfc8785CanonicalJson.canonicalize(JSONObject(argumentsJson))
            }.getOrElse { argumentsJson.trim() }
            val input = "$toolName\n$canonicalArgs".toByteArray(Charsets.UTF_8)
            return JarvisCrypto.sha256Hex(input)
        }
    }
}
