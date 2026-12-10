package com.example.crypto

import android.util.Base64
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.crypto.agreement.X25519Agreement
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom

data class Ed25519KeyPairRaw(
    val privateKeyBytes: ByteArray, // 32 bytes
    val publicKeyBytes: ByteArray,  // 32 bytes
) {
    val privateKeyB64: String get() = JarvisCrypto.encodeBase64(privateKeyBytes)
    val publicKeyB64: String get() = JarvisCrypto.encodeBase64(publicKeyBytes)
}

data class X25519KeyPairRaw(
    val privateKeyBytes: ByteArray, // 32 bytes
    val publicKeyBytes: ByteArray,  // 32 bytes
) {
    val privateKeyB64: String get() = JarvisCrypto.encodeBase64(privateKeyBytes)
    val publicKeyB64: String get() = JarvisCrypto.encodeBase64(publicKeyBytes)
}

data class XChaChaCipherResult(
    val nonce24: ByteArray,
    val ciphertextAndTag: ByteArray,
)

/**
 * Núcleo criptográfico E2EE do J.A.R.V.I.S. (Ed25519, X25519, HKDF-SHA256, XChaCha20-Poly1305, SHA-256).
 * Implementado conforme docs/CRYPTO_SPEC.md com BouncyCastle 1.87.
 */
object JarvisCrypto {
    private val secureRandom = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also { secureRandom.nextBytes(it) }

    fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    fun sha256Hex(data: ByteArray): String =
        sha256(data).joinToString("") { "%02x".format(it) }

    fun encodeBase64(bytes: ByteArray): String =
        java.util.Base64.getEncoder().encodeToString(bytes)

    fun decodeBase64(b64: String): ByteArray =
        java.util.Base64.getDecoder().decode(b64.trim())

    fun generateEd25519KeyPair(): Ed25519KeyPairRaw {
        val gen = Ed25519KeyPairGenerator()
        gen.init(Ed25519KeyGenerationParameters(secureRandom))
        val pair = gen.generateKeyPair()
        val priv = pair.private as Ed25519PrivateKeyParameters
        val pub = pair.public as Ed25519PublicKeyParameters
        return Ed25519KeyPairRaw(priv.encoded, pub.encoded)
    }

    fun signEd25519(privateKey32: ByteArray, message: ByteArray): ByteArray {
        val params = Ed25519PrivateKeyParameters(privateKey32, 0)
        val signer = Ed25519Signer()
        signer.init(true, params)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun verifyEd25519(publicKey32: ByteArray, message: ByteArray, signature64: ByteArray): Boolean {
        if (publicKey32.size != 32 || signature64.size != 64) return false
        return runCatching {
            val params = Ed25519PublicKeyParameters(publicKey32, 0)
            val verifier = Ed25519Signer()
            verifier.init(false, params)
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature64)
        }.getOrDefault(false)
    }

    fun generateX25519KeyPair(): X25519KeyPairRaw {
        val gen = X25519KeyPairGenerator()
        gen.init(X25519KeyGenerationParameters(secureRandom))
        val pair = gen.generateKeyPair()
        val priv = pair.private as X25519PrivateKeyParameters
        val pub = pair.public as X25519PublicKeyParameters
        return X25519KeyPairRaw(priv.encoded, pub.encoded)
    }

    fun x25519SharedSecret(privateKey32: ByteArray, peerPublicKey32: ByteArray): ByteArray {
        val priv = X25519PrivateKeyParameters(privateKey32, 0)
        val pub = X25519PublicKeyParameters(peerPublicKey32, 0)
        val agreement = X25519Agreement()
        agreement.init(priv)
        val secret = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(pub, secret, 0)
        if (secret.all { it == 0.toByte() }) {
            throw SecurityException("Segredo X25519 inválido (ponto de ordem pequena).")
        }
        return secret
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray?, info: ByteArray?, length: Int = 32): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val okm = ByteArray(length)
        hkdf.generateBytes(okm, 0, length)
        return okm
    }

    /**
     * HChaCha20 (draft-irtf-cfrg-xchacha §2.2):
     * Deriva subchave de 32 bytes a partir de chave de 32 bytes + prefixo de 16 bytes do nonce.
     */
    fun hChaCha20(key32: ByteArray, nonce16: ByteArray): ByteArray {
        require(key32.size == 32) { "Chave HChaCha20 deve ter 32 bytes." }
        require(nonce16.size == 16) { "Nonce HChaCha20 deve ter 16 bytes." }

        val state = IntArray(16)
        state[0] = 0x61707865 // "expa"
        state[1] = 0x3320646e // "nd 3"
        state[2] = 0x79622d32 // "2-by"
        state[3] = 0x6b206574 // "te k"

        val keyBuf = ByteBuffer.wrap(key32).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 8) state[4 + i] = keyBuf.int
        val nonceBuf = ByteBuffer.wrap(nonce16).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 4) state[12 + i] = nonceBuf.int

        repeat(10) {
            quarterRound(state, 0, 4, 8, 12)
            quarterRound(state, 1, 5, 9, 13)
            quarterRound(state, 2, 6, 10, 14)
            quarterRound(state, 3, 7, 11, 15)
            quarterRound(state, 0, 5, 10, 15)
            quarterRound(state, 1, 6, 11, 12)
            quarterRound(state, 2, 7, 8, 13)
            quarterRound(state, 3, 4, 9, 14)
        }

        val out = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0..3) out.putInt(state[i])
        for (i in 12..15) out.putInt(state[i])
        return out.array()
    }

    private fun quarterRound(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = Integer.rotateLeft(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = Integer.rotateLeft(s[b] xor s[c], 7)
    }

    fun encryptXChaCha20Poly1305(
        key32: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray = ByteArray(0),
        explicitNonce24: ByteArray? = null,
    ): XChaChaCipherResult {
        val nonce24 = explicitNonce24 ?: randomBytes(24)
        require(nonce24.size == 24) { "Nonce XChaCha20 deve ter 24 bytes." }
        val subkey = hChaCha20(key32, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(12)
        System.arraycopy(nonce24, 16, nonce12, 4, 8)

        val aead = ChaCha20Poly1305()
        aead.init(true, AEADParameters(KeyParameter(subkey), 128, nonce12, aad))
        val out = ByteArray(aead.getOutputSize(plaintext.size))
        val len = aead.processBytes(plaintext, 0, plaintext.size, out, 0)
        val finalLen = aead.doFinal(out, len)
        return XChaChaCipherResult(nonce24, out.copyOf(len + finalLen))
    }

    fun decryptXChaCha20Poly1305(
        key32: ByteArray,
        nonce24: ByteArray,
        ciphertextAndTag: ByteArray,
        aad: ByteArray = ByteArray(0),
    ): ByteArray {
        require(key32.size == 32) { "Chave deve ter 32 bytes." }
        require(nonce24.size == 24) { "Nonce XChaCha20 deve ter 24 bytes." }
        val subkey = hChaCha20(key32, nonce24.copyOfRange(0, 16))
        val nonce12 = ByteArray(12)
        System.arraycopy(nonce24, 16, nonce12, 4, 8)

        val aead = ChaCha20Poly1305()
        aead.init(false, AEADParameters(KeyParameter(subkey), 128, nonce12, aad))
        val out = ByteArray(aead.getOutputSize(ciphertextAndTag.size))
        val len = aead.processBytes(ciphertextAndTag, 0, ciphertextAndTag.size, out, 0)
        val finalLen = aead.doFinal(out, len)
        return out.copyOf(len + finalLen)
    }

    fun deriveEventSubkey(vaultKey32: ByteArray, vaultId: String, keyEpoch: Int, eventId: String): ByteArray {
        return hkdfSha256(
            ikm = vaultKey32,
            salt = "jarvis-vault-event-v1".toByteArray(Charsets.UTF_8),
            info = "$vaultId:$keyEpoch:$eventId".toByteArray(Charsets.UTF_8),
            length = 32,
        )
    }

    fun eventAad(
        vaultId: String,
        keyEpoch: Int,
        eventId: String,
        entityId: String,
        seq: Long,
        op: String,
    ): ByteArray = "jarvis-event-v1|$vaultId|$keyEpoch|$eventId|$entityId|$seq|$op"
        .toByteArray(Charsets.UTF_8)

    fun wrapKeyAad(
        vaultId: String,
        keyEpoch: Int,
        senderDeviceId: String,
        recipientDeviceId: String,
    ): ByteArray = "jarvis-wrap-v1|$vaultId|$keyEpoch|$senderDeviceId|$recipientDeviceId"
        .toByteArray(Charsets.UTF_8)

    fun wrapVaultKeyForRecipient(
        vaultKey32: ByteArray,
        vaultId: String,
        keyEpoch: Int,
        senderDeviceId: String,
        recipientDeviceId: String,
        recipientX25519Pub32: ByteArray,
    ): Pair<String, XChaChaCipherResult> {
        val eph = generateX25519KeyPair()
        val shared = x25519SharedSecret(eph.privateKeyBytes, recipientX25519Pub32)
        val salt = sha256(eph.publicKeyBytes + recipientX25519Pub32)
        val info = "jarvis-vault-wrap-v1:$vaultId:$keyEpoch:$recipientDeviceId".toByteArray(Charsets.UTF_8)
        val wrapKey = hkdfSha256(shared, salt, info, 32)
        val aad = wrapKeyAad(vaultId, keyEpoch, senderDeviceId, recipientDeviceId)
        val cipher = encryptXChaCha20Poly1305(wrapKey, vaultKey32, aad)
        return eph.publicKeyB64 to cipher
    }

    fun unwrapVaultKeyFromSender(
        recipientX25519Priv32: ByteArray,
        recipientX25519Pub32: ByteArray,
        ephemeralSenderPub32: ByteArray,
        vaultId: String,
        keyEpoch: Int,
        senderDeviceId: String,
        recipientDeviceId: String,
        nonce24: ByteArray,
        ciphertextAndTag: ByteArray,
    ): ByteArray {
        val shared = x25519SharedSecret(recipientX25519Priv32, ephemeralSenderPub32)
        val salt = sha256(ephemeralSenderPub32 + recipientX25519Pub32)
        val info = "jarvis-vault-wrap-v1:$vaultId:$keyEpoch:$recipientDeviceId".toByteArray(Charsets.UTF_8)
        val wrapKey = hkdfSha256(shared, salt, info, 32)
        val aad = wrapKeyAad(vaultId, keyEpoch, senderDeviceId, recipientDeviceId)
        return decryptXChaCha20Poly1305(wrapKey, nonce24, ciphertextAndTag, aad)
    }

    fun buildHttpSigningInput(
        method: String,
        pathAndQuery: String,
        timestampMs: String,
        nonce: String,
        bodyBytes: ByteArray,
    ): String {
        val bodyHash = sha256Hex(bodyBytes)
        return "${method.uppercase()}\n$pathAndQuery\n$timestampMs\n$nonce\n$bodyHash"
    }

    fun computeSasCode(
        ed25519PubAB64: String,
        x25519PubAB64: String,
        ed25519PubBB64: String,
        x25519PubBB64: String,
    ): String {
        val tupleA = "$ed25519PubAB64:$x25519PubAB64"
        val tupleB = "$ed25519PubBB64:$x25519PubBB64"
        val sorted = listOf(tupleA, tupleB).sorted()
        val digest = sha256("${sorted[0]}|${sorted[1]}".toByteArray(Charsets.UTF_8))
        val value = ((digest[0].toInt() and 0xFF) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        val unsigned = value.toLong() and 0xFFFF_FFFFL
        return "%06d".format(unsigned % 1_000_000L)
    }
}
