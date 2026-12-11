package com.example.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.UUID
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

enum class SecretStorageHealth(val labelPtBr: String) {
    OK("Operacional (AndroidKeyStore)"),
    KEYSTORE_UNAVAILABLE("AndroidKeyStore indisponível neste dispositivo"),
    IDENTITY_CORRUPTED_OR_KEY_INVALIDATED("Identidade E2EE protegida não pôde ser desbloqueada"),
}

class SecretStorageException(
    val health: SecretStorageHealth,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Protege as chaves locais Ed25519, X25519 e VaultKeys por época cifrando-as com uma chave mestra
 * AES-256-GCM armazenada no AndroidKeyStore (sem exportação e sem fallback efêmero silencioso em produção).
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
        if (1 + ivLen >= blob.size) throw IllegalArgumentException("Tamanho de IV inválido no envelope Keystore.")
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

    @Volatile
    private var lastHealth: SecretStorageHealth = SecretStorageHealth.OK

    @Volatile
    private var lastErrorMessage: String? = null

    private fun requireMasterCipher(): MasterKeyCipher {
        if (cipherProvider != null) {
            return try {
                cipherProvider.invoke()
            } catch (t: Throwable) {
                lastHealth = SecretStorageHealth.KEYSTORE_UNAVAILABLE
                lastErrorMessage = t.message
                throw SecretStorageException(
                    SecretStorageHealth.KEYSTORE_UNAVAILABLE,
                    "Provedor de cifragem indisponível: ${t.message ?: t::class.java.simpleName}",
                    t,
                )
            }
        }

        return try {
            val ks = AndroidKeystoreMasterCipher()
            // Verifica se o Keystore consegue inicializar/criptografar sem cair para chave efêmera em memória
            val probe = ks.encrypt(byteArrayOf(0x4A, 0x56))
            ks.decrypt(probe)
            ks
        } catch (t: Throwable) {
            lastHealth = SecretStorageHealth.KEYSTORE_UNAVAILABLE
            lastErrorMessage = t.message
            throw SecretStorageException(
                SecretStorageHealth.KEYSTORE_UNAVAILABLE,
                "AndroidKeyStore indisponível ou bloqueado; identidade E2EE não pode ser protegida com segurança.",
                t,
            )
        }
    }

    fun hasPersistedIdentity(): Boolean {
        return listOf(KEY_DEVICE_ID, KEY_ED_PRIV_ENC, KEY_ED_PUB, KEY_X_PRIV_ENC, KEY_X_PUB)
            .any { prefs.contains(it) }
    }

    fun getStorageHealth(): SecretStorageHealth = lastHealth

    fun getLastErrorMessage(): String? = lastErrorMessage

    @Synchronized
    fun getOrCreateLocalIdentity(deviceName: String): LocalDeviceIdentity {
        val cipher = requireMasterCipher()
        val existingId = prefs.getString(KEY_DEVICE_ID, null)
        val edPrivEnc = prefs.getString(KEY_ED_PRIV_ENC, null)
        val edPubB64 = prefs.getString(KEY_ED_PUB, null)
        val xPrivEnc = prefs.getString(KEY_X_PRIV_ENC, null)
        val xPubB64 = prefs.getString(KEY_X_PUB, null)
        val savedName = prefs.getString(KEY_DEVICE_NAME, null)

        val anyFieldPresent = listOf(existingId, edPrivEnc, edPubB64, xPrivEnc, xPubB64).any { it != null }
        if (anyFieldPresent) {
            if (existingId == null || edPrivEnc == null || edPubB64 == null || xPrivEnc == null || xPubB64 == null) {
                lastHealth = SecretStorageHealth.IDENTITY_CORRUPTED_OR_KEY_INVALIDATED
                lastErrorMessage = "Dados parciais ou corrompidos de identidade local encontrados."
                throw SecretStorageException(
                    SecretStorageHealth.IDENTITY_CORRUPTED_OR_KEY_INVALIDATED,
                    "Identidade E2EE existente está incompleta ou corrompida. Confirme a recuperação explícita para gerar novas chaves.",
                )
            }
            return try {
                val edPriv = cipher.decrypt(JarvisCrypto.decodeBase64(edPrivEnc))
                val xPriv = cipher.decrypt(JarvisCrypto.decodeBase64(xPrivEnc))
                lastHealth = SecretStorageHealth.OK
                lastErrorMessage = null
                LocalDeviceIdentity(
                    deviceId = existingId,
                    deviceName = savedName ?: deviceName,
                    ed25519PrivateKey32 = edPriv,
                    ed25519PublicKey32 = JarvisCrypto.decodeBase64(edPubB64),
                    x25519PrivateKey32 = xPriv,
                    x25519PublicKey32 = JarvisCrypto.decodeBase64(xPubB64),
                )
            } catch (t: Throwable) {
                lastHealth = SecretStorageHealth.IDENTITY_CORRUPTED_OR_KEY_INVALIDATED
                lastErrorMessage = t.message
                throw SecretStorageException(
                    SecretStorageHealth.IDENTITY_CORRUPTED_OR_KEY_INVALIDATED,
                    "Falha ao decifrar a identidade E2EE persistida com AndroidKeyStore (${t.message ?: t::class.java.simpleName}). " +
                        "A identidade não foi substituída automaticamente para evitar perda silenciosa de chaves.",
                    t,
                )
            }
        }
        return createAndPersistIdentity(cipher, deviceName)
    }

    @Synchronized
    fun clearAndRecreateIdentity(deviceName: String): LocalDeviceIdentity {
        val cipher = requireMasterCipher()
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it == KEY_DEVICE_ID || it == KEY_DEVICE_NAME || it == KEY_ED_PRIV_ENC || it == KEY_ED_PUB || it == KEY_X_PRIV_ENC || it == KEY_X_PUB || it == KEY_CURRENT_EPOCH || it.startsWith(KEY_VAULT_EPOCH_PREFIX) }
            .forEach { editor.remove(it) }
        check(editor.commit()) { "Falha ao limpar identidade E2EE persistida." }
        return createAndPersistIdentity(cipher, deviceName)
    }

    private fun createAndPersistIdentity(cipher: MasterKeyCipher, deviceName: String): LocalDeviceIdentity {
        val deviceId = UUID.randomUUID().toString()
        val ed = JarvisCrypto.generateEd25519KeyPair()
        val x = JarvisCrypto.generateX25519KeyPair()
        val committed = prefs.edit()
            .putString(KEY_DEVICE_ID, deviceId)
            .putString(KEY_DEVICE_NAME, deviceName)
            .putString(KEY_ED_PRIV_ENC, JarvisCrypto.encodeBase64(cipher.encrypt(ed.privateKeyBytes)))
            .putString(KEY_ED_PUB, ed.publicKeyB64)
            .putString(KEY_X_PRIV_ENC, JarvisCrypto.encodeBase64(cipher.encrypt(x.privateKeyBytes)))
            .putString(KEY_X_PUB, x.publicKeyB64)
            .commit()
        if (!committed) {
            throw SecretStorageException(
                SecretStorageHealth.KEYSTORE_UNAVAILABLE,
                "Não foi possível persistir a nova identidade E2EE com segurança.",
            )
        }
        lastHealth = SecretStorageHealth.OK
        lastErrorMessage = null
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
        val cipher = requireMasterCipher()
        val encrypted = JarvisCrypto.encodeBase64(cipher.encrypt(vaultKey32))
        val committed = prefs.edit()
            .putString("${KEY_VAULT_EPOCH_PREFIX}$epoch", encrypted)
            .putInt(KEY_CURRENT_EPOCH, maxOf(epoch, getCurrentEpoch()))
            .commit()
        if (!committed) {
            throw SecretStorageException(
                SecretStorageHealth.KEYSTORE_UNAVAILABLE,
                "Falha ao persistir chave da época $epoch.",
            )
        }
    }

    fun getVaultKey(epoch: Int): ByteArray? {
        val enc = prefs.getString("${KEY_VAULT_EPOCH_PREFIX}$epoch", null) ?: return null
        val cipher = requireMasterCipher()
        return runCatching { cipher.decrypt(JarvisCrypto.decodeBase64(enc)) }.getOrNull()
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
