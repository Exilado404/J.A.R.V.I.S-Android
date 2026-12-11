package com.example.crypto

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject
import java.util.UUID

data class PairingQrPayload(
    val version: Int = 1,
    val deviceId: String,
    val deviceName: String,
    val ed25519PubB64: String,
    val x25519PubB64: String,
    val workerUrl: String = "",
    val vaultId: String = "",
    val challengeId: String = "",
    val issuedAt: Long = 0L,
    val expiresAt: Long = 0L,
    val signatureB64: String = "",
)

data class QrBitMatrixData(
    val width: Int,
    val height: Int,
    val modules: BooleanArray,
)

object QrPairingCodec {
    const val DEFAULT_PAIRING_TTL_MS = 300_000L // 5 minutos

    private fun unsignedJson(payload: PairingQrPayload): JSONObject = JSONObject().apply {
        put("v", payload.version)
        put("deviceId", payload.deviceId)
        put("deviceName", payload.deviceName)
        put("ed25519PubB64", payload.ed25519PubB64)
        put("x25519PubB64", payload.x25519PubB64)
        if (payload.workerUrl.isNotBlank()) put("workerUrl", payload.workerUrl)
        if (payload.vaultId.isNotBlank()) put("vaultId", payload.vaultId)
        if (payload.challengeId.isNotBlank()) put("challengeId", payload.challengeId)
        if (payload.issuedAt > 0L) put("issuedAt", payload.issuedAt)
        if (payload.expiresAt > 0L) put("expiresAt", payload.expiresAt)
    }

    fun encodePayload(payload: PairingQrPayload): String {
        val obj = unsignedJson(payload)
        if (payload.signatureB64.isNotBlank()) {
            obj.put("signatureB64", payload.signatureB64)
        }
        return Rfc8785CanonicalJson.canonicalize(obj)
    }

    fun encodeSignedPayload(
        payload: PairingQrPayload,
        ed25519PrivateKey32: ByteArray,
        nowMs: Long = System.currentTimeMillis(),
        ttlMs: Long = DEFAULT_PAIRING_TTL_MS,
    ): String {
        val withChallenge = payload.copy(
            challengeId = payload.challengeId.ifBlank { UUID.randomUUID().toString() },
            issuedAt = if (payload.issuedAt > 0L) payload.issuedAt else nowMs,
            expiresAt = if (payload.expiresAt > 0L) payload.expiresAt else nowMs + ttlMs,
            signatureB64 = "",
        )
        val canonicalUnsigned = Rfc8785CanonicalJson.canonicalize(unsignedJson(withChallenge))
        val sig = JarvisCrypto.signEd25519(
            ed25519PrivateKey32,
            canonicalUnsigned.toByteArray(Charsets.UTF_8),
        )
        return encodePayload(withChallenge.copy(signatureB64 = JarvisCrypto.encodeBase64(sig)))
    }

    fun decodePayload(
        raw: String,
        nowMs: Long = System.currentTimeMillis(),
        requireSignature: Boolean = false,
    ): Result<PairingQrPayload> = runCatching {
        val obj = JSONObject(raw.trim())
        val version = obj.optInt("v", 1)
        val deviceId = obj.getString("deviceId").trim()
        val deviceName = obj.optString("deviceName", "Dispositivo").trim()
        val edPub = obj.getString("ed25519PubB64").trim()
        val xPub = obj.getString("x25519PubB64").trim()
        require(deviceId.isNotEmpty() && edPub.isNotEmpty() && xPub.isNotEmpty()) {
            "QR Code de pareamento incompleto."
        }
        val edPubBytes = JarvisCrypto.decodeBase64(edPub)
        val xPubBytes = JarvisCrypto.decodeBase64(xPub)
        require(edPubBytes.size == 32) { "Chave Ed25519 inválida." }
        require(xPubBytes.size == 32) { "Chave X25519 inválida." }

        val challengeId = obj.optString("challengeId", "")
        val issuedAt = obj.optLong("issuedAt", 0L)
        val expiresAt = obj.optLong("expiresAt", 0L)
        val signatureB64 = obj.optString("signatureB64", "")

        if (expiresAt > 0L && nowMs > expiresAt) {
            throw IllegalStateException("QR Code de pareamento expirado. Gere um novo código no dispositivo de origem.")
        }

        val parsed = PairingQrPayload(
            version = version,
            deviceId = deviceId,
            deviceName = deviceName,
            ed25519PubB64 = edPub,
            x25519PubB64 = xPub,
            workerUrl = obj.optString("workerUrl", ""),
            vaultId = obj.optString("vaultId", ""),
            challengeId = challengeId,
            issuedAt = issuedAt,
            expiresAt = expiresAt,
            signatureB64 = signatureB64,
        )

        if (signatureB64.isNotBlank() || requireSignature) {
            require(signatureB64.isNotBlank()) { "QR Code de pareamento sem assinatura Ed25519." }
            val sigBytes = JarvisCrypto.decodeBase64(signatureB64)
            val canonicalUnsigned = Rfc8785CanonicalJson.canonicalize(unsignedJson(parsed))
            val valid = JarvisCrypto.verifyEd25519(
                edPubBytes,
                canonicalUnsigned.toByteArray(Charsets.UTF_8),
                sigBytes,
            )
            require(valid) { "Assinatura Ed25519 do QR Code inválida ou adulterada." }
        }

        parsed
    }

    fun generateQrMatrix(content: String, sizePx: Int = 256): QrBitMatrixData {
        val writer = QRCodeWriter()
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = writer.encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val w = matrix.width
        val h = matrix.height
        val modules = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                modules[y * w + x] = matrix[x, y]
            }
        }
        return QrBitMatrixData(w, h, modules)
    }
}
