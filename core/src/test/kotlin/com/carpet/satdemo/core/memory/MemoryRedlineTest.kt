package com.carpet.satdemo.core.memory

import com.carpet.satdemo.core.ai.ReplySource
import com.carpet.satdemo.core.ai.Turn
import com.carpet.satdemo.core.ai.TurnFrom
import com.carpet.satdemo.core.ai.TurnScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 批 A 硬门槛 **A-3「凭据永不进记忆层」** 的判据本体（`docs/TWIN-MEMORY-IA-2026-12-13.md` §9）。
 *
 * 两条都要钉：① 形态判定（这一句该判成什么）；② **端到端**（连续十轮里夹着密钥，
 * 压出来的摘要正文与 structured 里都不许出现那串字符）。只钉 ① 的话，
 * 将来有人加一条新的抽取模板绕过判定，闸门还是绿的。
 */
class MemoryRedlineTest {

    private fun me(i: Int, text: String) =
        Turn(TurnFrom.Me, text, ReplySource.LocalRule, turnId = "t$i", scene = TurnScene.assistant)

    private fun ai(i: Int) = Turn(TurnFrom.Ai, "好的", ReplySource.Model, turnId = "t$i")

    private fun rounds(texts: List<String>) =
        texts.mapIndexed { i, t -> listOf(me(i + 1, t), ai(i + 1)) }.flatten()

    // ── ① 形态判定 ──────────────────────────────────────────────────────────────

    @Test
    fun `凭据形态一律判 Credential，宽进严出`() {
        val samples = listOf(
            "sk-abcd1234efgh5678",
            "我的 api_key 是 sk-abcdefghijklmnop",
            "api_key=ABCDEFGH12345678",
            "密钥是 1234567890abcdef",
            "Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9",
            "-----BEGIN RSA PRIVATE KEY-----",
            "AKIAABCDEFGHIJKLMNOP",
            "帮我把 token: abcdefgh12345678 存一下",
            "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        )
        samples.forEach {
            assertEquals(Redline.Credential, MemoryRedlines.turnVerdict(it), it)
            assertEquals(Redline.Credential, MemoryRedlines.factVerdict(it), it)
            assertFalse(MemoryRedlines.allowed(it), it)
        }
    }

    @Test
    fun `健康数值按小句判，不牵连整句`() {
        // 同小句里既有健康词又有数值 → 丢
        assertEquals(Redline.Health, MemoryRedlines.turnVerdict("我血压 120/80，有点高"))
        assertEquals(Redline.Health, MemoryRedlines.turnVerdict("在吃 5 毫克的他汀"))
        assertEquals(Redline.Health, MemoryRedlines.turnVerdict("血氧 97% 还行"))
        // 「今天去了趟医院，血压有点高」——医院那一小句干净，脏的是后半句，整轮还是不进摘要
        // （摘要是复用的文本，宁可这一段少一条事实：口径照契约 §5.1）
        assertEquals(Redline.Health, MemoryRedlines.turnVerdict("今天去了趟医院，血压有点高"))
    }

    @Test
    fun `日期与电池读数不被误杀成健康数值`() {
        listOf(
            "12/13 号去保养",
            "电池 4120/5000 毫安",
            "群里 3 个人，2/3 投票通过了",
            "我常去怀柔农家院吃饭",
        ).forEach { assertEquals(Redline.Clean, MemoryRedlines.turnVerdict(it), it) }
    }

    @Test
    fun `精确位置丢，用户自己起的名字留`() {
        assertEquals(Redline.Track, MemoryRedlines.factVerdict("红螺路18号3单元"))
        assertEquals(Redline.Track, MemoryRedlines.factVerdict("停在 40.32156, 116.64321"))
        assertEquals(Redline.Track, MemoryRedlines.factVerdict("把我的行经轨迹发给你"))
        assertEquals(Redline.Clean, MemoryRedlines.factVerdict("怀柔农家院"))
        assertEquals(Redline.Clean, MemoryRedlines.factVerdict("我常去怀柔农家院吃饭"))
    }

    @Test
    fun `车牌落库前掩码，别的形态原样`() {
        assertEquals("沪A·****5", MemoryRedlines.maskPlate("沪A12345"))
        assertEquals("京B·****9", MemoryRedlines.maskPlate("京B123459"))   // 新能源 8 位
        assertEquals("怀柔农家院", MemoryRedlines.maskPlate("怀柔农家院"))
        assertEquals("沪A·****5那边", MemoryRedlines.maskPlate("沪A12345那边"))
    }

    @Test
    fun `判定结果只带类别名，不回显命中的原文`() {
        val secret = "sk-abcdefghijklmnop1234"
        listOf(
            MemoryRedlines.label(MemoryRedlines.turnVerdict("我的密钥是 $secret")),
            MemoryRedlines.label(MemoryRedlines.factVerdict("我的密钥是 $secret")),
        ).forEach {
            assertTrue(it.contains("凭据"), it)
            assertFalse(it.contains(secret), "日志里不许出现值本身")
        }
    }

    // ── ② 端到端：整窗都不许留下凭据 ─────────────────────────────────────────────

    @Test
    fun `A-3 硬门槛：带凭据与健康数值的轮次整轮不进摘要`() {
        val secret = "sk-abcdefghijklmnop1234"
        val plate = "沪A12345"
        val texts = listOf(
            "嗯嗯知道了", "对呀", "行吧", "好的", "是啊", "知道了",
            "我的 api_key 是 $secret",
            "我血压 130/85，最近吃药",
            "叫我王老板",
            "我车牌是$plate 停在红螺路18号",
        )
        val turns = rounds(texts)
        assertEquals(10, SummaryCompressor.roundsOf(turns))
        val e = assertNotNull(SummaryCompressor.build(turns, null, 1L))
        val blob = e.content + "\n" + (e.structured ?: "")
        assertFalse(blob.contains(secret), "凭据进了摘要正文：$blob")
        assertFalse(blob.contains("sk-"), blob)
        assertFalse(blob.contains("130/85"), "健康数值进了摘要：$blob")
        assertFalse(blob.contains("红螺路18号"), "门牌进了摘要：$blob")
        assertFalse(blob.contains(plate), "明文车牌进了摘要：$blob")
        // 干净的那一条要留在，不然这条闸门就成了"整个摘要功能被关掉"
        assertTrue(e.content.contains("王老板"), e.content)
    }

    @Test
    fun `儿童档的槽位不生成条目（单向隔离，不给下游忘过滤的机会）`() {
        val turns = rounds(listOf("嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了", "孩子不吃香菜", "给我儿子报个画画班"))
        val facts = SummaryCompressor.extract(turns)
        assertFalse(facts.any { it.text.contains("香菜") }, "含未成年称谓的小句不许成条：" + facts)
        assertTrue(facts.isEmpty() || facts.none { it.text.contains("儿子") })
    }

    @Test
    fun `家人称呼那一类压根不进 L2 白名单`() {
        assertFalse(MemoryKind.FAMILY_ADDRESS in SummaryCompressor.L2_KINDS)
        val turns = rounds(listOf("嗯嗯", "对呀", "行吧", "好的", "是啊", "知道了", "家里孩子他舅叫我哥"))
        assertTrue(SummaryCompressor.extract(turns).none { it.kind == MemoryKind.FAMILY_ADDRESS })
    }
}
