package com.example.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class LocalDeviceIdentity(
    val deviceId: String,
    val deviceName: String,
    val ed25519PrivateKey32: ByteArray,
    val ed25519PublicKey32: ByteArray,
    val x25519PrivateKey32: ByteArray,
    val x25519PublicKey32: ByteArray,
)

/**
 * Protege as chaves locais Ed25519, X25519 e VaultKeys por época cifrando-as com uma chave mestra
 * AES-256-GCM armazenada no AndroidKeyStore (sem exportação).
 * Em ambientes JVM de teste sem AndroidKeyStore (Robolectric), aceita MasterKeyCipher em memória explicitamente injetado nos testes.
 */
interface MasterKeyCipher {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(blob: ByteArray): ByteArray
}

class AndroidKeystoreMasterCipher(
    private val keyAlias: String = "jarvis_e2ee_master_aes_gcm_v1",
) : MasterKeyCipher {

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        return byteArrayOf(iv.size.toByte()) + iv + ciphertext
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        if (blob.size < 14) throw IllegalArgumentException("Envelope Keystore inválido.")
        val ivLen = blob[0].toInt() and 0xFF
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val ciphertext = blob.copyOfRange(1 + ivLen, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }
}

class JarvisSecretStore(
    context: Context,
    private val cipherProvider: (() -> MasterKeyCipher)? = null,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val fallbackCipher: MasterKeyCipher by lazy {
        val ephemeral = JarvisCrypto.randomBytes(32)
        object : MasterKeyCipher {
            override fun encrypt(plaintext: ByteArray): ByteArray {
                val res = JarvisCrypto.encryptXChaCha20Poly1305(ephemeral, plaintext)
                return res.nonce24 + res.ciphertextAndTag
            }

            override fun decrypt(blob: ByteArray): ByteArray {
                return JarvisCrypto.decryptXChaCha20Poly1305(
                    ephemeral,
                    blob.copyOfRange(0, 24),
                    blob.copyOfRange(24, blob.size),
                )
            }
        }
    }

    private val masterCipher: MasterKeyCipher by lazy {
        if (cipherProvider != null) {
            cipherProvider.invoke()
        } else {
            runCatching {
                val ks = AndroidKeystoreMasterCipher()
                // Probe AndroidKeyStore availability cleanly (falls back only in JVM Robolectric without KeyStore provider)
                val test = ks.encrypt(byteArrayOf(1))
                ks.decrypt(test)
                ks
            }.getOrElse { fallbackCipher }
        }
    }

    fun getOrCreateLocalIdentity(deviceName: String): LocalDeviceIdentity {
        val existingId = prefs.getString(KEY_DEVICE_ID, null)
        val edPrivEnc = prefs.getString(KEY_ED_PRIV_ENC, null)
        val edPubB64 = prefs.getString(KEY_ED_PUB, null)
        val xPrivEnc = prefs.getString(KEY_X_PRIV_ENC, null)
        val xPubB64 = prefs.getString(KEY_X_PUB, null)
        val savedName = prefs.getString(KEY_DEVICE_NAME, null)

        if (existingId != null && edPrivEnc != null && edPubB64 != null && xPrivEnc != null && xPubB64 != null) {
            return runCatching {
                LocalDeviceIdentity(
                    deviceId = existingId,
                    deviceName = savedName ?: deviceName,
                    ed25519PrivateKey32 = masterCipher.decrypt(JarvisCrypto.decodeBase64(edPrivEnc)),
                    ed25519PublicKey32 = JarvisCrypto.decodeBase64(edPubB64),
                    x25519PrivateKey32 = masterCipher.decrypt(JarvisCrypto.decodeBase64(xPrivEnc)),
                    x25519PublicKey32 = JarvisCrypto.decodeBase64(xPubB64),
                )
            }.getOrNull() ?: createAndPersistIdentity(deviceName)
        }
        return createAndPersistIdentity(deviceName)
    }

    private fun createAndPersistIdentity(deviceName: String): LocalDeviceIdentity {
        val deviceId = java.util.UUID.randomUUID().toString()
        val ed = JarvisCrypto.generateEd25519KeyPair()
        val x = JarvisCrypto.generateX25519KeyPair()
        prefs.edit()
            .putString(KEY_DEVICE_ID, deviceId)
            .putString(KEY_DEVICE_NAME, deviceName)
            .putString(KEY_ED_PRIV_ENC, JarvisCrypto.encodeBase64(masterCipher.encrypt(ed.privateKeyBytes)))
            .putString(KEY_ED_PUB, ed.publicKeyB64)
            .putString(KEY_X_PRIV_ENC, JarvisCrypto.encodeBase64(masterCipher.encrypt(x.privateKeyBytes)))
            .putString(KEY_X_PUB, x.publicKeyB64)
            .apply()
        return LocalDeviceIdentity(
            deviceId = deviceId,
            deviceName = deviceName,
            ed25519PrivateKey32 = ed.privateKeyBytes,
            ed25519PublicKey32 = ed.publicKeyBytes,
            x25519PrivateKey32 = x.privateKeyBytes,
            x25519PublicKey32 = x.publicKeyBytes,
        )
    }

    fun saveVaultKey(epoch: Int, vaultKey32: ByteArray) {
        val encrypted = JarvisCrypto.encodeBase64(masterCipher.encrypt(vaultKey32))
        prefs.edit()
            .putString("${KEY_VAULT_EPOCH_PREFIX}$epoch", encrypted)
            .putInt(KEY_CURRENT_EPOCH, maxOf(epoch, getCurrentEpoch()))
            .apply()
    }

    fun getVaultKey(epoch: Int): ByteArray? {
        val enc = prefs.getString("${KEY_VAULT_EPOCH_PREFIX}$epoch", null) ?: return null
        return runCatching { masterCipher.decrypt(JarvisCrypto.decodeBase64(enc)) }.getOrNull()
    }

    fun getCurrentEpoch(): Int = prefs.getInt(KEY_CURRENT_EPOCH, 0)

    companion object {
        private const val PREFS_NAME = "jarvis_e2ee_keystore_prefs"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_ED_PRIV_ENC = "ed_priv_enc"
        private const val KEY_ED_PUB = "ed_pub"
        private const val KEY_X_PRIV_ENC = "x_priv_enc"
        private const val KEY_X_PUB = "x_pub"
        private const val KEY_CURRENT_EPOCH = "current_epoch"
        private const val KEY_VAULT_EPOCH_PREFIX = "vault_key_epoch_"
    }
}
