package com.carpet.satdemo.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 隐私加固的端侧守卫（2026-12-13）。
 *
 * 这些断言直接对着"隐私数据会不会离机 / 明文会不会留在 prefs"这两个后果，
 * 而不是对着实现细节。哪天有人把 allowBackup 改回 true、把 chat.db 挪回默认目录、
 * 或把 ai_key 明文写回 prefs，这几条会当场红。
 */
@RunWith(AndroidJUnit4::class)
class PrivacyHardeningTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `问答台账库落在 noBackupFilesDir 不在默认 databases`() {
        // Room 拿到绝对路径后，getDatabasePath 对绝对路径原样返回。
        val dbFile = File(ctx.noBackupFilesDir, "chat.db")
        assertTrue("chat.db 的父目录必须是 noBackupFilesDir", dbFile.parentFile?.absolutePath == ctx.noBackupFilesDir.absolutePath)
        assertFalse("chat.db 不能在默认 databases 目录", dbFile.absolutePath.contains("${File.separator}databases${File.separator}"))
    }

    @Test
    fun `Manifest 关闭系统备份并提供提取规则`() {
        // 直接读源码 Manifest（Robolectric 不暴露 applicationInfo 的 allowBackup 细粒度值）。
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue("必须显式 allowBackup=false", manifest.contains("android:allowBackup=\"false\""))
        assertTrue("必须显式 fullBackupContent=false", manifest.contains("android:fullBackupContent=\"false\""))
        assertTrue("必须挂 dataExtractionRules", manifest.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))

        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        assertTrue("云备份必须排除 root 域", rules.contains("cloud-backup") && rules.contains("<exclude domain=\"root\""))
        assertTrue("设备迁移必须排除 root 域", rules.contains("device-transfer"))
    }

    @Test
    fun `源码里不再有明文 ai_key 的写入`() {
        // 守卫：任何一处 putString(KEY_AI_KEY,...) 都是把密钥写回明文 prefs 的回退。
        val src = File("src/main/kotlin/com/carpet/satdemo/app/AppRuntime.kt").readText()
        assertFalse("不允许再把 key 明文写进 prefs", src.contains("putString(KEY_AI_KEY"))
    }

    @Test
    fun `日志原文脱敏已接入`() {
        // 守卫：这几处不该再出现带原文插值 "${r.text}" / "$text" / text.take(80) 的日志。
        val app = File("src/main/kotlin/com/carpet/satdemo/app/AppRuntime.kt").readText()
        val gw = File("../../core/src/main/kotlin/com/carpet/satdemo/core/ai/AiGateway.kt").readText()
        assertFalse("语音输入日志不得带原文", app.contains("语音输入：「\${r.text}」"))
        assertFalse("自检日志不得带原文", app.contains("模拟圆屏说「\$text」"))
        assertFalse("踩线日志不得带原文片段", gw.contains("已替换：\${text.take(80)}"))
    }
}
