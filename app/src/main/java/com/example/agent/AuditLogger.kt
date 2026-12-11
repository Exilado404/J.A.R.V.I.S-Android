package com.example.agent

import android.content.Context
import com.example.data.local.dao.OperationLogDao
import com.example.data.local.entity.OperationLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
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
        val sanitizedJson = JSONObject().apply {
            details.forEach { (k, v) ->
                put(k, sanitizeValue(k, v))
            }
        }.toString()

        val entry = OperationLogEntity(
            operationId = opId,
            toolName = toolName,
            riskLevel = riskLevel,
            decision = decision,
            targetSummary = redactInlineSecrets(targetSummary).take(240),
            outcome = redactInlineSecrets(outcome).take(240),
            verified = verified,
            durationMs = durationMs.coerceAtLeast(0L),
            detailsJson = sanitizedJson,
            createdAt = now,
        )
        operationLogDao.insert(entry)
        appendJsonl(entry)
        return opId
    }

    private fun sanitizeValue(key: String, value: Any?): Any {
        if (value == null || value === JSONObject.NULL) return JSONObject.NULL
        if (isSensitiveKey(key)) return REDACTED_MARKER
        return when (value) {
            is JSONObject -> sanitizeJsonObject(value)
            is JSONArray -> sanitizeJsonArray(value)
            is Map<*, *> -> JSONObject().apply {
                value.forEach { (mk, mv) ->
                    val kStr = mk?.toString().orEmpty()
                    put(kStr, sanitizeValue(kStr, mv))
                }
            }
            is Iterable<*> -> JSONArray().apply {
                value.forEach { item -> put(sanitizeValue("", item)) }
            }
            is String -> redactInlineSecrets(value).take(500)
            else -> value
        }
    }

    private fun sanitizeJsonObject(obj: JSONObject): JSONObject {
        val clean = JSONObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            clean.put(k, sanitizeValue(k, obj.opt(k)))
        }
        return clean
    }

    private fun sanitizeJsonArray(arr: JSONArray): JSONArray {
        val clean = JSONArray()
        for (i in 0 until arr.length()) {
            clean.put(sanitizeValue("", arr.opt(i)))
        }
        return clean
    }

    private fun isSensitiveKey(rawKey: String): Boolean {
        val lower = rawKey.lowercase()
        if (lower.isBlank()) return false
        return SENSITIVE_KEY_TOKENS.any { token -> lower.contains(token) }
    }

    private fun redactInlineSecrets(text: String): String {
        return text
            .replace(Regex("(?i)(bearer\\s+)[a-z0-9._\\-+/=]{8,}"), "$1$REDACTED_MARKER")
            .replace(
                Regex("(?i)((?:token|secret|password|passwd|api[_-]?key|vaultkey|private[_-]?key|signature|authorization)\\s*[:=]\\s*['\"]?)([^\\s,'\"}\\]]+)"),
                "$1$REDACTED_MARKER",
            )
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

    companion object {
        private const val REDACTED_MARKER = "[REDIGIDO]"
        private val SENSITIVE_KEY_TOKENS = listOf(
            "token",
            "secret",
            "password",
            "passwd",
            "priv",
            "private",
            "vaultkey",
            "signature",
            "authorization",
            "cookie",
            "credential",
            "api_key",
            "apikey",
            "ciphertext",
        )
    }
}
