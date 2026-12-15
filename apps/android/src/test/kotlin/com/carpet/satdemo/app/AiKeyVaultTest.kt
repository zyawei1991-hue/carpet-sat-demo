package com.carpet.satdemo.app

import android.app.Application
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 工单 `reczz28ksPtWittM`：模型密钥不再明文躺 SharedPreferences。
 *
 * 称的是**调用方那四条行为**（迁移、擦明文、存不住就不落、重装需重填）——
 * AndroidKeyStore 自己那一层不在这里称：JVM 里没有真 keystore provider，
 * 那一段只能真机称（判据③覆盖安装、判据①卸载重装都在现场）。
 *
 * 一律不调 `askAi`，也不给全三项（`setAiEndpoint` 三项齐就立刻发一次自检请求，白烧积分）：
 * 这里传 model="" 让端点保持"没配齐"，vault 该写照样写。
 */
@RunWith(AndroidJUnit4::class)
class AiKeyVaultTest {

    private fun ctx() = ApplicationProvider.getApplicationContext<Application>()

    private fun demoPrefs(): SharedPreferences = ctx().getSharedPreferences("demo", 0)

    /** prefs 里所有值的拼接：搜明文串用这个，比逐键猜可靠 */
    private fun SharedPreferences.allText(): String = all.entries.joinToString("|") { "${it.key}=${it.value}" }

    @Test
    fun `老机器上那把明文 key 一次性进 vault 并从 demo 里抹掉`() {
        val vault = InMemorySecretVault()
        AppRuntime(ctx(), secretVault = vault, aiProviderOverride = FakeAiProvider())          // 第一次起来把 ai_seed 写好，后续不再被烧包的端点顶掉
        val prefs = demoPrefs()
        prefs.edit().putString("ai_key", "sk-legacy-plain-9f2").commit()

        AppRuntime(ctx(), secretVault = vault, aiProviderOverride = FakeAiProvider())          // 模拟老机器升级后第一次启动

        assertEquals(
            "明文没被读进 vault（迁移没做完）",
            "sk-legacy-plain-9f2",
            vault.get("ai_key"),
        )
        assertFalse(
            "demo.xml 里还躺着明文那把：${prefs.all.keys}",
            prefs.all.containsKey("ai_key"),
        )
        assertFalse(
            "整张 prefs 的任何值里仍能搜到那串明文",
            prefs.allText().contains("sk-legacy-plain-9f2"),
        )
    }

    @Test
    fun `端点初值从 vault 读，不再从 prefs 读`() {
        val vault = InMemorySecretVault()
        val first = AppRuntime(ctx(), secretVault = vault, aiProviderOverride = FakeAiProvider())
        first.setAiEndpoint("https://example.test/v1", "sk-persist-4a1", "")

        val again = AppRuntime(ctx(), secretVault = vault, aiProviderOverride = FakeAiProvider())   // 覆盖安装口径：同包同签名，钥匙与密文都还在

        assertEquals(
            "新实例没把 vault 里那把读回来（覆盖安装后现场得重配 key）",
            "sk-persist-4a1",
            again.fallbackEndpoint.value.apiKey,
        )
        assertEquals("烧包的地址仍走 prefs", "https://example.test/v1", again.fallbackEndpoint.value.baseUrl)
    }

    @Test
    fun `Keystore 存不住时只在内存里留着，一个字节都不落盘`() {
        val vault = InMemorySecretVault(available = false)
        val app = AppRuntime(ctx(), secretVault = vault, aiProviderOverride = FakeAiProvider())

        app.setAiEndpoint("https://example.test/v1", "sk-volatile-77c", "")

        assertEquals(
            "存不住也要让本次运行能用：内存里那把端点得是真值",
            "sk-volatile-77c",
            app.fallbackEndpoint.value.apiKey,
        )
        assertTrue("存不住却没标记出来（界面上会假装保存成功）", app.aiKeyVolatile)
        val prefs = demoPrefs()
        assertFalse(
            "Keystore 不可用却把明文写回了 prefs（正是本工单要消掉的那一面）",
            prefs.allText().contains("sk-volatile-77c"),
        )
        assertFalse(prefs.all.containsKey("ai_key"))
    }

    @Test
    fun `密钥那串字符不进运行日志`() {
        val vault = InMemorySecretVault()
        val app = AppRuntime(ctx(), secretVault = vault, aiProviderOverride = FakeAiProvider())

        app.setAiEndpoint("https://example.test/v1", "sk-not-in-log-1d9", "")

        val logs = app.status.value.log.joinToString(" ; ")
        assertFalse("运行日志里出现了密钥串：$logs", logs.contains("sk-not-in-log-1d9"))
        assertTrue("日志该说清端点没配齐（而不是安静失败）：$logs", logs.contains("模型端点"))
    }

    @Test
    fun `卸载重装后需要重填（不自恢复）`() {
        val vault = InMemorySecretVault()
        val seed = AppRuntime(ctx(), secretVault = vault, aiProviderOverride = FakeAiProvider())
        seed.setAiEndpoint("https://example.test/v1", "sk-wiped-2b8", "")
        assertEquals("前置条件没成立：先要有值才谈得上被抹", "sk-wiped-2b8", vault.get("ai_key"))

        // 卸载 = 私目录与 Keystore 条目一起没：prefs 清空 + vault 清空
        demoPrefs().edit().clear().commit()
        vault.clear("ai_key")

        val fresh = AppRuntime(ctx(), secretVault = vault, aiProviderOverride = FakeAiProvider())
        val afterKey = fresh.fallbackEndpoint.value.apiKey

        // 断言里一律**不打印 key 本身**：这台机器 local.properties 里有真值，
        // JUnit 失败消息会把 expected/actual 原样写进测试报告 —— 那正是本工单要堵的面。
        assertTrue(
            "重装后 vault 还留着上一轮现场填的那把（违反判据①不自恢复）",
            vault.get("ai_key") != "sk-wiped-2b8",
        )
        assertTrue("重装后 prefs 里又出现了现场填的那把明文", !demoPrefs().allText().contains("sk-wiped-2b8"))
        val bakedConfigured = BuildConfig.AI_BASE_URL.isNotBlank() &&
            BuildConfig.AI_API_KEY.isNotBlank() && BuildConfig.AI_MODEL.isNotBlank()
        if (bakedConfigured) {
            // 出包时烧的那一把是从 APK 里读回来的，不是"备份恢复"：这条与判据①无关，
            // 属 §4-B「包内即带凭据」待拍面（docs/KEYSTORE-2026-12-13.md）
            assertTrue("烧包端点重装后竟带回了现场填的那把", afterKey != "sk-wiped-2b8")
        } else {
            assertEquals("没烧端点的包：重装后必须是空的，等现场重填", "", afterKey)
            assertFalse("空端点却被当成已配置（首页会去等一次超时）", fresh.fallbackEndpoint.value.configured)
        }
    }

    @Test
    fun `真 vault 构造不炸：拿不到 Keystore 就报不可用，读写都不抛`() {
        // Robolectric 里大概率没有 AndroidKeyStore provider —— 这条称的是"降级形状"，
        // 不是"真机可用"。真机那两条（覆盖安装读得回、卸载重装需重填）要现场称。
        val real = KeystoreSecretVault(ctx().getSharedPreferences("secrets", 0))
        assertNotNull(real)
        val blob = demoPrefs()   // 只为确认没误用 demo.xml
        val ok = real.put("ai_key", "sk-real-vault-probe")
        if (!real.available) {
            assertFalse("available=false 却说写成功了", ok)
            assertNull("不可用却读得出值", real.get("ai_key"))
            assertFalse("真 vault 把明文写进了 demo.xml", blob.allText().contains("sk-real-vault-probe"))
        } else {
            assertTrue("available=true 时写该成功", ok)
            assertEquals("同实例读回的不是原值（加解密形状不对）", "sk-real-vault-probe", real.get("ai_key"))
        }
        real.clear("ai_key")
        assertNull("clear 之后还读得到", real.get("ai_key"))
    }

    @Test
    fun `密钥不进 demo 表这条由代码形状钉住：主源码不再把明文写回 prefs`() {
        // 防回归：哪天有人图省事把 putString(KEY_AI_KEY, …) 加回来，这条会红。
        // gradle 起测试 JVM 的工作目录在不同任务里可能是仓库根或模块根，两处都找一遍。
        val candidates = listOf(
            java.io.File("src/main/kotlin/com/carpet/satdemo/app/AppRuntime.kt"),
            java.io.File("apps/android/src/main/kotlin/com/carpet/satdemo/app/AppRuntime.kt"),
        )
        val src = candidates.firstOrNull { it.exists() } ?: return  // 找不到由 :app:verifyKeystorePolicy 兜底
        val text = src.readText()
        val offenders = Regex("""putString\(\s*KEY_AI_KEY""").findAll(text).toList()
        assertTrue(
            "AppRuntime 里出现了把密钥明文写回 prefs 的调用（$offenders）；只能走 secrets.put",
            offenders.isEmpty(),
        )
        assertTrue(
            "读端点仍从 prefs 读 ai_key（迁移之外的读法不允许）",
            Regex("""getString\(\s*KEY_AI_KEY\s*,""").findAll(text).count() <= 1,
        )
    }
}
