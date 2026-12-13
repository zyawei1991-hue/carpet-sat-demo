package com.carpet.satdemo.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.content.SharedPreferences
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.security.KeyStore

/**
 * 本机凭据的存放口子（工单 `reczz28ksPtWittM`）。
 *
 * 判据三条（owner 12-13 按全本地红线拍的口径，台账同值）：
 * ① **卸载重装需重填** —— 对称钥匙在 `AndroidKeyStore` 里，卸载随应用私钥目录一起没，
 *    重装后 prefs 也是空的，模型密钥必须重新填一次。不做任何自恢复（不做云备份、不做导出导入）。
 * ② **不引入云端或系统备份恢复** —— 密文写独立的 `secrets` prefs 文件；备份那三处
 *    （manifest `allowBackup="false"`、`backup_rules.xml` 无 include、`data_extraction_rules.xml`
 *    把 sharedpref 整域排掉）已经覆盖它，`:app:verifyKeystorePolicy` 再钉一遍不许反向开面。
 * ③ **覆盖安装不受影响** —— Keystore 条目绑「包名 + 签名」，同签名升级两者不变，
 *    旧密文照样解得开；现场不必每版重配 key。
 *
 * 一条硬规矩：**拿不到 Keystore 就不落盘**。写不进去时 [put] 返回 false，
 * 调用方（[AppRuntime]）只在内存里留这把 key 供本次运行使用，并往运行日志记一句
 * 「密钥没能存住」——绝不为了"下次还在"退回 SharedPreferences 明文，那正是本工单要消掉的东西。
 */
interface SecretVault {
    /** 这台机器现在能不能安全落盘（Keystore 拿不到就是 false） */
    val available: Boolean

    /** 存一把值。返回 false = 没存住（调用方要界面上说清楚，别假装保存成功） */
    fun put(name: String, value: String): Boolean

    /** 取回明文。没有该项、解不开、Keystore 不可用 → null（宁缺不猜） */
    fun get(name: String): String?

    fun clear(name: String)
}

/**
 * 真机用这一把：AES-256-GCM，钥匙 `AndroidKeyStore` 不可导出，密文进 [blobPrefs]。
 *
 * 每次 [put] 现取随机 IV（GCM 的规矩：同一把钥匙下 IV 不许复用），密文形状是
 * `base64(iv[12] || ciphertext+tag)`；IV 不需要保密，跟密文放一起是标准做法。
 *
 * 构造期不抛异常：Keystore 拿不到（JVM 单测、极少数 ROM 上 provider 缺失）时
 * [available]=false，读写都成 no-op —— 这让 Robolectric 里的 [AppRuntime] 照样起得来。
 */
class KeystoreSecretVault(
    private val blobPrefs: SharedPreferences,
    private val keyAlias: String = MASTER_ALIAS,
) : SecretVault {

    private val keystore: KeyStore? = runCatching {
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    }.getOrNull()

    /** 一次构造里只判一次：available 是个属性而不是每次重新握手 */
    private val masterKey: SecretKey? = keystore?.let {
        runCatching { (it.getKey(keyAlias, null) as? SecretKey) ?: generate() }.getOrNull()
    }

    override val available: Boolean get() = keystore != null && masterKey != null

    override fun put(name: String, value: String): Boolean {
        val key = masterKey ?: return false
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key) }
            val body = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
            val blob = cipher.iv + body
            blobPrefs.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).commit()
        }.getOrDefault(false)
    }

    override fun get(name: String): String? {
        val key = masterKey ?: return null
        val encoded = blobPrefs.getString(name, null) ?: return null
        return runCatching {
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            // IV 长度由 GCM 随机 IV 决定（12 字节）；形状不对就当解不开
            if (blob.size <= IV_LEN) return null
            val spec = GCMParameterSpec(TAG_BITS, blob.copyOfRange(0, IV_LEN))
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, spec)
            String(cipher.doFinal(blob, IV_LEN, blob.size - IV_LEN), Charsets.UTF_8)
        }.getOrNull()
    }

    override fun clear(name: String) {
        runCatching { blobPrefs.edit().remove(name).commit() }
    }

    private fun generate(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            // 不设用户认证：手表/车机场景里没生物识别也可用；红线靠"不外备、不导出"守
            .setUserAuthenticationRequired(false)
            // 不写 setRandomIVRequired：那一项在本仓 compileSdk 的 android.jar 里没有（实称），
            // 而 GCM 的随机 IV 本来由 Cipher.init 生成、每次 put 现取，形状上已不复用
            .build()
        // 按 provider **名字**取（"AndroidKeyStore" 是 String 重载）：android.jar 里没有
        // getInstance(String, KeyStore) 这一档，编译期就过不去
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_ALIAS = "carpet-sat-demo.local-credential"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_LEN = 12
        private const val TAG_BITS = 128
    }
}

/**
 * 单测用的假 vault：只证明**调用方**的三条行为（迁移后明文被擦、读得到就用、存不住就不落盘），
 * 不去证明 AndroidKeyStore 自己——那一段要真机称。
 */
class InMemorySecretVault(
    override var available: Boolean = true,
) : SecretVault {
    private val map = LinkedHashMap<String, String>()

    /** 界面上"存过哪些项"的可称面：key 的名字可以进日志，值不行 */
    val names: Set<String> get() = map.keys.toSet()

    override fun put(name: String, value: String): Boolean {
        if (!available) return false
        map[name] = value
        return true
    }

    override fun get(name: String): String? = if (available) map[name] else null

    override fun clear(name: String) {
        map.remove(name)
    }
}
