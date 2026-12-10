package com.example.agent

import android.content.Context
import com.example.data.local.dao.OperationLogDao
import com.example.data.local.entity.OperationLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID

class AuditLogger(
    context: Context,
    private val operationLogDao: OperationLogDao,
) {
    private val auditDir = File(context.applicationContext.filesDir, "audit")
    private val auditFile = File(auditDir, "operations.jsonl")
    private val fileMutex = Mutex()

    fun observeRecentOperations(limit: Int = 100): Flow<List<OperationLogEntity>> =
        operationLogDao.observeRecent(limit)

    suspend fun getRecentOperationsOnce(limit: Int = 100): List<OperationLogEntity> =
        operationLogDao.getRecentOnce(limit)

    suspend fun recordOperation(
        toolName: String,
        riskLevel: String,
        decision: String,
        targetSummary: String,
        outcome: String,
        verified: Boolean,
        durationMs: Long,
        details: Map<String, Any?> = emptyMap(),
    ): String {
        val opId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val detailsJson = JSONObject().apply {
            details.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) }
        }.toString()

        val entry = OperationLogEntity(
            operationId = opId,
            toolName = toolName,
            riskLevel = riskLevel,
            decision = decision,
            targetSummary = targetSummary.take(240),
            outcome = outcome.take(240),
            verified = verified,
            durationMs = durationMs.coerceAtLeast(0L),
            detailsJson = detailsJson,
            createdAt = now,
        )
        operationLogDao.insert(entry)
        appendJsonl(entry)
        return opId
    }

    private suspend fun appendJsonl(entry: OperationLogEntity) {
        val jsonLine = JSONObject().apply {
            put("operationId", entry.operationId)
            put("timestamp", entry.createdAt)
            put("toolName", entry.toolName)
            put("riskLevel", entry.riskLevel)
            put("decision", entry.decision)
            put("targetSummary", entry.targetSummary)
            put("outcome", entry.outcome)
            put("verified", entry.verified)
            put("durationMs", entry.durationMs)
            put("detailsJson", entry.detailsJson)
        }.toString()

        withContext(Dispatchers.IO) {
            fileMutex.withLock {
                if (!auditDir.exists()) auditDir.mkdirs()
                auditFile.appendText(jsonLine + "\n")
            }
        }
    }

    suspend fun clearAll() {
        operationLogDao.clearAll()
        withContext(Dispatchers.IO) {
            fileMutex.withLock {
                if (auditFile.exists()) auditFile.writeText("")
            }
        }
    }
}
