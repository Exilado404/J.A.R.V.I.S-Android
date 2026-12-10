package com.example

import com.example.crypto.JarvisCrypto
import com.example.crypto.PairingQrPayload
import com.example.crypto.QrPairingCodec
import com.example.crypto.Rfc8785CanonicalJson
import org.bouncycastle.crypto.InvalidCipherTextException
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CryptoSpecTest {

    @Test
    fun `vector 1 rfc 8785 canonical json sorts keys recursively without whitespace`() {
        val raw = JSONObject("""{"b":2,"a":"olá","nested":{"z":true,"a":1}}""")
        val canonical = Rfc8785CanonicalJson.canonicalize(raw)
        assertEquals("""{"a":"olá","b":2,"nested":{"a":1,"z":true}}""", canonical)
    }

    @Test
    fun `vector 2 http signing string matches cloudflare worker byte for byte`() {
        val body = """{"hello":"jarvis"}""".toByteArray(Charsets.UTF_8)
        val sha = JarvisCrypto.sha256Hex(body)
        assertEquals("83b10c2ba93f01b2f31434f9a1e57e2bd7d99f0f8bb7970add51ad16e88955d4", sha)
        val input = JarvisCrypto.buildHttpSigningInput(
            method = "POST",
            pathAndQuery = "/v1/sync/push",
            timestampMs = "1765350000000",
            nonce = "00112233445566778899aabbccddeeff",
            bodyBytes = body,
        )
        assertEquals(
            "POST\n/v1/sync/push\n1765350000000\n00112233445566778899aabbccddeeff\n83b10c2ba93f01b2f31434f9a1e57e2bd7d99f0f8bb7970add51ad16e88955d4",
            input,
        )
    }

    @Test
    fun `vector 3 xchacha20 poly1305 matches draft-irtf-cfrg-xchacha appendix A31 exactly`() {
        val key = hexToBytes("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val nonce = hexToBytes("404142434445464748494a4b4c4d4e4f5051525354555657")
        val aad = hexToBytes("50515253c0c1c2c3c4c5c6c7")
        val plaintext = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
            .toByteArray(Charsets.UTF_8)

        val result = JarvisCrypto.encryptXChaCha20Poly1305(key, plaintext, aad, explicitNonce24 = nonce)
        val expectedCipherAndTagHex =
            "bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b4522f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff921f9664c97637da9768812f615c68b13b52e" +
                "c0875924c1c7987947deafd8780acf49"

        assertEquals(expectedCipherAndTagHex, bytesToHex(result.ciphertextAndTag))

        val decrypted = JarvisCrypto.decryptXChaCha20Poly1305(key, result.nonce24, result.ciphertextAndTag, aad)
        assertArrayEquals(plaintext, decrypted)

        // Alterar 1 byte de AAD ou ciphertext deve falhar autenticação AEAD
        val badAad = aad.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        assertThrows(InvalidCipherTextException::class.java) {
            JarvisCrypto.decryptXChaCha20Poly1305(key, result.nonce24, result.ciphertextAndTag, badAad)
        }
    }

    @Test
    fun `ed25519 signing x25519 key wrapping sas symmetry and qr matrix generation work end to end`() {
        val ownerEd = JarvisCrypto.generateEd25519KeyPair()
        val msg = "jarvis-auth-message".toByteArray(Charsets.UTF_8)
        val sig = JarvisCrypto.signEd25519(ownerEd.privateKeyBytes, msg)
        assertTrue(JarvisCrypto.verifyEd25519(ownerEd.publicKeyBytes, msg, sig))
        assertFalse(JarvisCrypto.verifyEd25519(ownerEd.publicKeyBytes, "tampered".toByteArray(), sig))

        val memberX = JarvisCrypto.generateX25519KeyPair()
        val memberEd = JarvisCrypto.generateEd25519KeyPair()
        val vaultKey = JarvisCrypto.randomBytes(32)

        val (ephPubB64, wrapped) = JarvisCrypto.wrapVaultKeyForRecipient(
            vaultKey32 = vaultKey,
            vaultId = "vault-xyz",
            keyEpoch = 2,
            senderDeviceId = "owner-1",
            recipientDeviceId = "member-2",
            recipientX25519Pub32 = memberX.publicKeyBytes,
        )
        val unwrapped = JarvisCrypto.unwrapVaultKeyFromSender(
            recipientX25519Priv32 = memberX.privateKeyBytes,
            recipientX25519Pub32 = memberX.publicKeyBytes,
            ephemeralSenderPub32 = JarvisCrypto.decodeBase64(ephPubB64),
            vaultId = "vault-xyz",
            keyEpoch = 2,
            senderDeviceId = "owner-1",
            recipientDeviceId = "member-2",
            nonce24 = wrapped.nonce24,
            ciphertextAndTag = wrapped.ciphertextAndTag,
        )
        assertArrayEquals(vaultKey, unwrapped)

        // SAS deve ser idêntico em ambos os sentidos (A->B e B->A) e QR codificável/decodificável
        val sasAB = JarvisCrypto.computeSasCode(ownerEd.publicKeyB64, memberX.publicKeyB64, memberEd.publicKeyB64, memberX.publicKeyB64)
        val sasBA = JarvisCrypto.computeSasCode(memberEd.publicKeyB64, memberX.publicKeyB64, ownerEd.publicKeyB64, memberX.publicKeyB64)
        assertEquals(6, sasAB.length)
        assertEquals(sasAB, sasBA)

        val qrJson = QrPairingCodec.encodePayload(
            PairingQrPayload(
                deviceId = "dev-1",
                deviceName = "Infinix HOT 50",
                ed25519PubB64 = ownerEd.publicKeyB64,
                x25519PubB64 = memberX.publicKeyB64,
                workerUrl = "https://jarvis.workers.dev",
                vaultId = "vault-xyz",
            ),
        )
        val decoded = QrPairingCodec.decodePayload(qrJson).getOrThrow()
        assertEquals("dev-1", decoded.deviceId)
        val qrMatrix = QrPairingCodec.generateQrMatrix(qrJson, 128)
        assertTrue(qrMatrix.width >= 128 && qrMatrix.modules.any { it })
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    private fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }
}
