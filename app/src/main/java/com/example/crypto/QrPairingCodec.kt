package com.example.crypto

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject

data class PairingQrPayload(
    val version: Int = 1,
    val deviceId: String,
    val deviceName: String,
    val ed25519PubB64: String,
    val x25519PubB64: String,
    val workerUrl: String = "",
    val vaultId: String = "",
)

data class QrBitMatrixData(
    val width: Int,
    val height: Int,
    val modules: BooleanArray,
)

object QrPairingCodec {
    fun encodePayload(payload: PairingQrPayload): String {
        val obj = JSONObject().apply {
            put("v", payload.version)
            put("deviceId", payload.deviceId)
            put("deviceName", payload.deviceName)
            put("ed25519PubB64", payload.ed25519PubB64)
            put("x25519PubB64", payload.x25519PubB64)
            if (payload.workerUrl.isNotBlank()) put("workerUrl", payload.workerUrl)
            if (payload.vaultId.isNotBlank()) put("vaultId", payload.vaultId)
        }
        return Rfc8785CanonicalJson.canonicalize(obj)
    }

    fun decodePayload(raw: String): Result<PairingQrPayload> = runCatching {
        val obj = JSONObject(raw.trim())
        val version = obj.optInt("v", 1)
        val deviceId = obj.getString("deviceId").trim()
        val deviceName = obj.optString("deviceName", "Dispositivo").trim()
        val edPub = obj.getString("ed25519PubB64").trim()
        val xPub = obj.getString("x25519PubB64").trim()
        require(deviceId.isNotEmpty() && edPub.isNotEmpty() && xPub.isNotEmpty()) {
            "QR Code de pareamento incompleto."
        }
        require(JarvisCrypto.decodeBase64(edPub).size == 32) { "Chave Ed25519 inválida." }
        require(JarvisCrypto.decodeBase64(xPub).size == 32) { "Chave X25519 inválida." }
        PairingQrPayload(
            version = version,
            deviceId = deviceId,
            deviceName = deviceName,
            ed25519PubB64 = edPub,
            x25519PubB64 = xPub,
            workerUrl = obj.optString("workerUrl", ""),
            vaultId = obj.optString("vaultId", ""),
        )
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
