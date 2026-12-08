package cn.edu.qut.campus.data.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 用 Android Keystore 中的 AES/GCM 密钥加密本地敏感信息（目前只有教务密码）。
 *
 * 设计要点：
 * - 密钥硬件/系统级托管，不落盘，root 直接读 SharedPreferences XML 也拿不到明文；
 * - KeyStore 懒加载失败时不再永久缓存 null，允许后续重试初始化；
 * - 加密遇到已损坏/失效的旧密钥时，自动删除旧别名并重新生成一次重试；
 * - 换机或恢复备份后密钥失效，[decrypt] 返回 null，调用方必须引导用户重新登录，
 *   而不是把损坏的密文当密码去登录；
 * - 任何异常都返回 null，绝不抛给调用方导致崩溃。
 */
object CredentialCipher {

    private const val KEY_ALIAS = "qut_campus_credential_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BITS = 128
    private const val PREFIX = "enc:v1:"

    private val lock = Any()

    @Volatile
    private var cachedKeyStore: KeyStore? = null

    private fun getKeyStore(): KeyStore? {
        cachedKeyStore?.let { return it }
        return synchronized(lock) {
            cachedKeyStore?.let { return@synchronized it }
            val loaded = runCatching {
                KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            }.getOrNull()
            if (loaded != null) {
                cachedKeyStore = loaded
            }
            loaded
        }
    }

    private fun generateNewKey(): SecretKey? {
        return runCatching {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
                init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
            }.generateKey()
        }.getOrNull()
    }

    private fun secretKey(createIfMissing: Boolean): SecretKey? = synchronized(lock) {
        val store = getKeyStore() ?: return null
        val existing = runCatching {
            store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        }.getOrNull()?.secretKey
        if (existing != null) return existing
        if (!createIfMissing) return null
        generateNewKey()
    }

    private fun regenerateKey(): SecretKey? = synchronized(lock) {
        val store = getKeyStore() ?: return null
        runCatching {
            if (store.containsAlias(KEY_ALIAS)) {
                store.deleteEntry(KEY_ALIAS)
            }
        }
        generateNewKey()
    }

    private fun encryptWithKey(plain: String, key: SecretKey): String? {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        if (iv == null || iv.size != IV_LENGTH) return null
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.encodeToString(iv + body, Base64.NO_WRAP)
    }

    /** 加密；密钥损坏/失效时删除旧别名并重新生成重试一次，仍失败返回 null */
    fun encrypt(plain: String): String? {
        if (plain.isEmpty()) return null
        val key = secretKey(createIfMissing = true) ?: return null
        return try {
            encryptWithKey(plain, key)
        } catch (e: Exception) {
            if (e is InvalidKeyException || e is UnrecoverableKeyException || e is ProviderException) {
                val freshKey = regenerateKey() ?: return null
                runCatching { encryptWithKey(plain, freshKey) }.getOrNull()
            } else {
                null
            }
        }
    }

    /** 解密；无密文返回空串，密钥失效/数据损坏返回 null */
    fun decrypt(stored: String): String? {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(PREFIX)) return null
        return runCatching {
            val payload = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (payload.size <= IV_LENGTH) return null
            val key = secretKey(createIfMissing = false) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_LENGTH_BITS, payload, 0, IV_LENGTH)
            )
            String(cipher.doFinal(payload, IV_LENGTH, payload.size - IV_LENGTH), Charsets.UTF_8)
        }.getOrNull()
    }
}
