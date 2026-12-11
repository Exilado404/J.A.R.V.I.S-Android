package com.example.sync

import com.example.BuildConfig
import com.example.crypto.JarvisCrypto
import com.example.crypto.LocalDeviceIdentity
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class WorkerHealthStatus(
    val ok: Boolean,
    val service: String,
    val apiVersion: Int,
    val vaultCount: Int,
    val currentEpoch: Int?,
    val message: String,
)

data class RemoteEncryptedEventDto(
    val eventId: String,
    val entityId: String,
    val op: String,
    val keyEpoch: Int,
    val clientSeq: Long,
    val serverSeq: Long,
    val originDeviceId: String,
    val ciphertextB64: String,
    val nonceB64: String,
    val ciphertextSha256: String,
    val createdAt: Long,
)

data class RemoteKeyEnvelopeDto(
    val envelopeId: String,
    val vaultId: String,
    val keyEpoch: Int,
    val senderDeviceId: String,
    val recipientDeviceId: String,
    val ephemeralX25519PubB64: String,
    val nonceB64: String,
    val ciphertextB64: String,
)

data class RemoteDeviceDto(
    val deviceId: String,
    val deviceName: String,
    val role: String,
    val status: String,
    val ed25519PubB64: String,
    val x25519PubB64: String,
    val keyVersion: Int,
    val confirmedEpoch: Int,
)

class CloudflareSyncClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
    private val allowDebugLocalhost: Boolean = BuildConfig.DEBUG,
) {
    fun validateServerUrl(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("URL do Cloudflare Worker não configurada."))
        }
        val parsed = trimmed.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("URL do Cloudflare Worker inválida."))
        val isLocalDebugHost = parsed.host == "localhost" || parsed.host == "127.0.0.1" || parsed.host == "10.0.2.2"
        if (parsed.scheme != "https" && !(allowDebugLocalhost && parsed.scheme == "http" && isLocalDebugHost)) {
            return Result.failure(
                IllegalArgumentException("Conexão bloqueada: HTTPS é obrigatório fora de localhost em modo debug."),
            )
        }
        return Result.success(trimmed)
    }

    fun checkHealth(rawUrl: String): Result<WorkerHealthStatus> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        return try {
            val req = Request.Builder().url("$baseUrl/v1/health").get().build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return Result.failure(IllegalStateException("Health check falhou: HTTP ${resp.code}"))
                }
                val json = JSONObject(body)
                val ok = json.optBoolean("ok", false)
                val service = json.optString("service", "")
                val apiVersion = json.optInt("apiVersion", -1)
                if (!ok || service != "jarvis" || apiVersion != 1) {
                    return Result.failure(
                        IllegalStateException(
                            "Endpoint respondeu, mas não é um backend J.A.R.V.I.S. v1 compatível (service='$service', apiVersion=$apiVersion).",
                        ),
                    )
                }
                Result.success(
                    WorkerHealthStatus(
                        ok = true,
                        service = service,
                        apiVersion = apiVersion,
                        vaultCount = json.optInt("vaultCount", 0),
                        currentEpoch = if (json.has("currentKeyEpoch") && !json.isNull("currentKeyEpoch")) json.optInt("currentKeyEpoch") else null,
                        message = "Conectado ao backend J.A.R.V.I.S. v1.",
                    ),
                )
            }
        } catch (_: UnknownHostException) {
            Result.failure(IllegalStateException("Sem conexão ou DNS indisponível para $baseUrl."))
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun bootstrapVault(
        rawUrl: String,
        adminToken: String,
        vaultId: String,
        identity: LocalDeviceIdentity,
    ): Result<JSONObject> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val payload = JSONObject().apply {
            put("vaultId", vaultId)
            put("deviceId", identity.deviceId)
            put("deviceName", identity.deviceName)
            put("ed25519PubB64", JarvisCrypto.encodeBase64(identity.ed25519PublicKey32))
            put("x25519PubB64", JarvisCrypto.encodeBase64(identity.x25519PublicKey32))
        }
        return executePlainPost("$baseUrl/v1/pair/bootstrap", payload.toString(), mapOf("X-Admin-Token" to adminToken))
    }

    fun confirmPairMember(
        rawUrl: String,
        identity: LocalDeviceIdentity,
        vaultId: String,
        memberDeviceId: String,
        memberName: String,
        memberEdPubB64: String,
        memberXPubB64: String,
    ): Result<JSONObject> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val body = JSONObject().apply {
            put("vaultId", vaultId)
            put("deviceId", memberDeviceId)
            put("deviceName", memberName)
            put("ed25519PubB64", memberEdPubB64)
            put("x25519PubB64", memberXPubB64)
            put("role", "MEMBER")
        }.toString()
        return executeSignedRequest(baseUrl, "POST", "/v1/pair/confirm", body, identity)
    }

    fun postVaultEnvelopes(
        rawUrl: String,
        identity: LocalDeviceIdentity,
        envelopes: List<RemoteKeyEnvelopeDto>,
    ): Result<JSONObject> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val arr = JSONArray().apply {
            envelopes.forEach { e ->
                put(
                    JSONObject().apply {
                        put("envelopeId", e.envelopeId)
                        put("vaultId", e.vaultId)
                        put("keyEpoch", e.keyEpoch)
                        put("senderDeviceId", e.senderDeviceId)
                        put("recipientDeviceId", e.recipientDeviceId)
                        put("ephemeralX25519PubB64", e.ephemeralX25519PubB64)
                        put("nonceB64", e.nonceB64)
                        put("ciphertextB64", e.ciphertextB64)
                    },
                )
            }
        }
        val body = JSONObject().put("envelopes", arr).toString()
        return executeSignedRequest(baseUrl, "POST", "/v1/vault/envelopes", body, identity)
    }

    fun fetchPendingEnvelopes(
        rawUrl: String,
        identity: LocalDeviceIdentity,
        vaultId: String,
    ): Result<List<RemoteKeyEnvelopeDto>> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val encodedVault = URLEncoder.encode(vaultId, "UTF-8")
        val path = "/v1/vault/envelopes/pending?vaultId=$encodedVault"
        val res = executeSignedRequest(baseUrl, "GET", path, "", identity).getOrElse { return Result.failure(it) }
        val arr = res.optJSONArray("envelopes") ?: return Result.success(emptyList())
        val out = mutableListOf<RemoteKeyEnvelopeDto>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                RemoteKeyEnvelopeDto(
                    envelopeId = o.getString("envelopeId"),
                    vaultId = o.getString("vaultId"),
                    keyEpoch = o.getInt("keyEpoch"),
                    senderDeviceId = o.getString("senderDeviceId"),
                    recipientDeviceId = o.getString("recipientDeviceId"),
                    ephemeralX25519PubB64 = o.getString("ephemeralX25519PubB64"),
                    nonceB64 = o.getString("nonceB64"),
                    ciphertextB64 = o.getString("ciphertextB64"),
                ),
            )
        }
        return Result.success(out)
    }

    fun ackEpochKey(
        rawUrl: String,
        identity: LocalDeviceIdentity,
        vaultId: String,
        keyEpoch: Int,
    ): Result<JSONObject> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val body = JSONObject().apply {
            put("vaultId", vaultId)
            put("keyEpoch", keyEpoch)
        }.toString()
        return executeSignedRequest(baseUrl, "POST", "/v1/vault/ack", body, identity)
    }

    fun listDevices(
        rawUrl: String,
        identity: LocalDeviceIdentity,
        vaultId: String,
    ): Result<List<RemoteDeviceDto>> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val encodedVault = URLEncoder.encode(vaultId, "UTF-8")
        val res = executeSignedRequest(baseUrl, "GET", "/v1/devices?vaultId=$encodedVault", "", identity)
            .getOrElse { return Result.failure(it) }
        val arr = res.optJSONArray("devices") ?: return Result.success(emptyList())
        val list = mutableListOf<RemoteDeviceDto>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                RemoteDeviceDto(
                    deviceId = o.getString("deviceId"),
                    deviceName = o.getString("deviceName"),
                    role = o.getString("role"),
                    status = o.getString("status"),
                    ed25519PubB64 = o.getString("ed25519PubB64"),
                    x25519PubB64 = o.getString("x25519PubB64"),
                    keyVersion = o.optInt("keyVersion", 1),
                    confirmedEpoch = o.optInt("confirmedEpoch", 0),
                ),
            )
        }
        return Result.success(list)
    }

    fun revokeDevice(
        rawUrl: String,
        identity: LocalDeviceIdentity,
        vaultId: String,
        targetDeviceId: String,
    ): Result<Int> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val body = JSONObject().apply {
            put("vaultId", vaultId)
            put("targetDeviceId", targetDeviceId)
        }.toString()
        val res = executeSignedRequest(baseUrl, "POST", "/v1/devices/revoke", body, identity)
            .getOrElse { return Result.failure(it) }
        return Result.success(res.getInt("newKeyEpoch"))
    }

    fun pushEvents(
        rawUrl: String,
        identity: LocalDeviceIdentity,
        vaultId: String,
        events: List<JSONObject>,
    ): Result<JSONObject> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val arr = JSONArray()
        events.forEach { arr.put(it) }
        val body = JSONObject().apply {
            put("vaultId", vaultId)
            put("events", arr)
        }.toString()
        return executeSignedRequest(baseUrl, "POST", "/v1/sync/push", body, identity)
    }

    fun pullEvents(
        rawUrl: String,
        identity: LocalDeviceIdentity,
        vaultId: String,
        afterSeq: Long,
        limit: Int = 100,
    ): Result<List<RemoteEncryptedEventDto>> {
        val baseUrl = validateServerUrl(rawUrl).getOrElse { return Result.failure(it) }
        val encodedVault = URLEncoder.encode(vaultId, "UTF-8")
        val path = "/v1/sync/pull?vaultId=$encodedVault&afterSeq=$afterSeq&limit=$limit"
        val res = executeSignedRequest(baseUrl, "GET", path, "", identity)
            .getOrElse { return Result.failure(it) }
        val arr = res.optJSONArray("events") ?: return Result.success(emptyList())
        val out = mutableListOf<RemoteEncryptedEventDto>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                RemoteEncryptedEventDto(
                    eventId = o.getString("eventId"),
                    entityId = o.getString("entityId"),
                    op = o.getString("op"),
                    keyEpoch = o.getInt("keyEpoch"),
                    clientSeq = o.getLong("clientSeq"),
                    serverSeq = o.getLong("serverSeq"),
                    originDeviceId = o.getString("deviceId"),
                    ciphertextB64 = o.getString("ciphertextB64"),
                    nonceB64 = o.getString("nonceB64"),
                    ciphertextSha256 = o.getString("ciphertextSha256"),
                    createdAt = o.optLong("createdAt", 0L),
                ),
            )
        }
        return Result.success(out)
    }

    private fun executePlainPost(url: String, body: String, extraHeaders: Map<String, String>): Result<JSONObject> =
        try {
            val builder = Request.Builder()
                .url(url)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
            extraHeaders.forEach { (k, v) ->
                if (v.isNotBlank()) builder.header(k, v)
            }
            client.newCall(builder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                    Result.failure(IllegalStateException("HTTP ${resp.code}: ${errMsg.ifBlank { raw }}"))
                } else {
                    Result.success(JSONObject(raw.ifBlank { "{}" }))
                }
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }

    private fun executeSignedRequest(
        baseUrl: String,
        method: String,
        pathAndQuery: String,
        body: String,
        identity: LocalDeviceIdentity,
    ): Result<JSONObject> = try {
        val timestamp = System.currentTimeMillis().toString()
        val nonce = JarvisCrypto.randomBytes(16).joinToString("") { "%02x".format(it) }
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val signingInput = JarvisCrypto.buildHttpSigningInput(method, pathAndQuery, timestamp, nonce, bodyBytes)
        val sigBytes = JarvisCrypto.signEd25519(
            identity.ed25519PrivateKey32,
            signingInput.toByteArray(Charsets.UTF_8),
        )
        val sigB64 = JarvisCrypto.encodeBase64(sigBytes)

        val builder = Request.Builder()
            .url(baseUrl + pathAndQuery)
            .header("X-Jarvis-Device-Id", identity.deviceId)
            .header("X-Jarvis-Timestamp", timestamp)
            .header("X-Jarvis-Nonce", nonce)
            .header("X-Jarvis-Signature", sigB64)

        if (method.uppercase() == "GET") {
            builder.get()
        } else {
            builder.method(method.uppercase(), body.toRequestBody(JSON_MEDIA_TYPE))
        }

        client.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val errMsg = runCatching { JSONObject(raw).optString("error") }.getOrNull().orEmpty()
                Result.failure(IllegalStateException("HTTP ${resp.code}: ${errMsg.ifBlank { raw }}"))
            } else {
                Result.success(JSONObject(raw.ifBlank { "{}" }))
            }
        }
    } catch (_: UnknownHostException) {
        Result.failure(IllegalStateException("Dispositivo offline ou falha de DNS para $baseUrl."))
    } catch (t: Throwable) {
        Result.failure(t)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
