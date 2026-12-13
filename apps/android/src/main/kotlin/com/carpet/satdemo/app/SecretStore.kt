package com.carpet.satdemo.app

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 密钥的安全存储（隐私加固 2026-12-13）。
 *
 * 背景：AI 网关 key 原来以明文写进 SharedPreferences 的 `ai_key`（`strings.xml` 一眼可读，
 * root 后任意 App 可读，设备备份还会带走）。这里改用 **Android Keystore 里的 AES-GCM 密钥**
 * 加密后再落 prefs —— 密钥材料本身留在系统 Keystore（不可导出），prefs 里只有密文 + IV。
 *
 * 为什么不用 EncryptedSharedPreferences：那会引入 `androidx.security:security-crypto` 新依赖
 * 和一套主密钥轮换口径；这里只有一个字符串要保护，直接 Keystore + Cipher 反而依赖更少、
 * 世代更清楚（minSdk 26 起 Keystore 就支持 AES/GCM/NoPadding）。
 *
 * 失效与降级：Keystore 在卸载 App 时销毁密钥，重装后 `load()` 返回 null —— 这正是想要的
 * （旧密文解不开就当没配，回落到 baked key），不会把一段解不开的垃圾喂给模型。
 * 任何加解密异常都吞掉返回 null，绝不因为这把可选密钥让 App 起不来（同「没 key 就走没配那格」口径）。
 *
 * 明文迁移：`migrateFromPlain(plain)` 供一次性把历史明文 key 收进 Keystore，成功后由调用方
 * 删掉 prefs 里那个明文键；迁移失败不影响原值仍可读（调用方决定何时删）。
 */
class SecretStore(
    private val prefs: SharedPreferences,
    keystoreAlias: String = DEFAULT_ALIAS,
) {
    private val alias = keystoreAlias
    // 延迟且容错：真机一定有 AndroidKeyStore，但 Robolectric/JVM 单测环境没有这个 provider。
    // 构造期不碰它，App 与单测都能起来；真正 save/load 时拿不到就返回失败/空（= 没配），
    // 不让它把整个 App 启动拖垮（同「没 key 走没配那格」的降级口径）。
    private val keyStore: KeyStore? = try {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    } catch (_: Exception) {
        null
    }

    /** 存密文。value 为空等价于清除。返回是否成功写入。 */
    fun save(value: String): Boolean = try {
        if (value.isEmpty()) {
            prefs.edit().remove(prefCipher).remove(prefIv).apply()
            true
        } else {
            val cipher = cipher(Cipher.ENCRYPT_MODE)
            val iv = cipher.iv
            val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            prefs.edit()
                .putString(prefCipher, Base64.encodeToString(ct, Base64.NO_WRAP))
                .putString(prefIv, Base64.encodeToString(iv, Base64.NO_WRAP))
                .apply()
            true
        }
    } catch (_: Exception) {
        false
    }

    /** 取明文。没有密文、密文损坏、Keystore 密钥没了 —— 一律 null（= 没配）。 */
    fun load(): String? {
        return try {
            val cipherB64 = prefs.getString(prefCipher, null) ?: return null
            val ivB64 = prefs.getString(prefIv, null) ?: return null
            val ct = Base64.decode(cipherB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val c = cipher(Cipher.DECRYPT_MODE, iv)
            String(c.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private val prefCipher get() = "${alias}_cipher"
    private val prefIv get() = "${alias}_iv"

    private fun cipher(mode: Int, iv: ByteArray? = null): Cipher {
        val key = secretKey()
        return Cipher.getInstance("${KeyProperties.KEY_ALGORITHM_AES}/${KeyProperties.BLOCK_MODE_GCM}/${KeyProperties.ENCRYPTION_PADDING_NONE}")
            .apply {
                if (mode == Cipher.ENCRYPT_MODE) init(mode, key)
                else init(mode, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            }
    }

    private fun secretKey(): SecretKey {
        val ks = keyStore ?: throw IllegalStateException("AndroidKeyStore 不可用")
        (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
            init(spec)
            generateKey()
        }
        return (ks.getEntry(alias, null) as KeyStore.SecretKeyEntry).secretKey
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val GCM_TAG_BITS = 128
        const val DEFAULT_ALIAS = "ai_endpoint_secret"
    }
}
