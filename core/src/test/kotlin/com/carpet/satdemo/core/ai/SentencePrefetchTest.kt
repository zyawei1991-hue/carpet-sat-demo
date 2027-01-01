package com.carpet.satdemo.core.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * 语音预流水单测（12-30 owner 拍 B 方案，台账 reczz28kGMyWeL2o）。
 *
 * 钉死四条：
 *  1. 前瞻窗口：当前句播放时后台已把后续 2 句合成好；
 *  2. 失败不阻塞：任一句预合成失败不抛给播放循环、不连累后续句；
 *  3. 节拍不变：同 turn 续 seq / 满轮换号 / pacer 时长与旧串行链路逐帧一致；
 *  4. gap_ms 明显下降：讲故事级长文本对照旧「下一句合成完才发」口径。
 */
class SentencePrefetchTest {

    /** 可手动泵的执行器：让离散事件模拟完全确定，不靠 sleep 蒙 */
    private class ManualExecutor : Executor {
        private val queue = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { queue.addLast(command) }
        fun pumpAll(): Int {
            var n = 0
            while (queue.isNotEmpty()) { queue.removeFirst().run(); n++ }
            return n
        }
        fun clear() { queue.clear() }
    }

    private val story = listOf(
        "小熊今天起得很早，窗外还挂着露珠。",
        "它背上小书包，沿着林间小路慢慢走。",
        "路边的小花抬起了头，向它轻轻点头。",
        "小松鼠从树洞里探出脑袋，招了招手。",
        "他们说好一起去山顶看刚刚升起的太阳。",
        "风从松林里穿过去，带来一阵清甜的香味。",
        "走到半山腰，小熊停下来数了数云朵。",
        "一朵、两朵、三朵，云朵像软软的棉花糖。",
        "太阳终于从山那边露出了圆圆的脸。",
        "小熊笑着说，今天真是最棒的一天。",
    )

    @Test
    fun `前瞻2句_当前句播放时后续已合成好`() {
        val made = mutableListOf<String>()
        val exec = ManualExecutor()
        val prefetch = SentencePrefetch(
            synthesizer = SentenceSynthesizer { text ->
                made += text
                SynthAudio(text.toByteArray(), "edge")
            },
            lookahead = 2,
            executor = exec,
        )
        prefetch.advance(0, story)
        assertEquals(2, prefetch.scheduledCount(), "当前第 0 句时前瞻窗口应派 1、2 两句")
        exec.pumpAll()
        assertEquals(2, made.size)
        assertEquals(story[1], made[0])
        assertEquals(story[2], made[1])

        val first = prefetch.take(1, 0L)
        assertTrue(first.ready)
        assertEquals(story[1], String(first.audio!!.mp3))
        assertEquals("edge", first.audio.source)

        prefetch.advance(1, story)
        assertEquals(3, prefetch.scheduledCount(), "推进到第 1 句后窗口滑到 2、3（2 已派过，补派 3）")
        exec.pumpAll()
        val second = prefetch.take(2, 0L)
        assertTrue(second.ready)
        assertEquals(story[2], String(second.audio!!.mp3))
        prefetch.cancel()
    }

    @Test
    fun `预合成失败不阻塞当前句与后续句`() {
        val attempted = mutableListOf<String>()
        val exec = ManualExecutor()
        val prefetch = SentencePrefetch(
            synthesizer = SentenceSynthesizer { text ->
                attempted += text
                if (text.contains("小松鼠")) error("模拟 Edge 429 后仍失败")
                SynthAudio(text.toByteArray(), "edge")
            },
            lookahead = 2,
            executor = exec,
        )
        prefetch.advance(0, story)
        val failed = prefetch.take(3, 0L) // 第 3 句（下标 3）不在首窗口，手动推进
        assertFalse(failed.ready, "未派发不该阻塞")

        prefetch.advance(2, story) // 窗口 3、4
        exec.pumpAll()
        val bad = prefetch.take(3, 0L)
        assertTrue(bad.ready, "失败的预合成也必须落定，不许挂住播放循环")
        assertNull(bad.audio)
        val good = prefetch.take(4, 0L)
        assertTrue(good.ready)
        assertNotNull(good.audio, "第 3 句失败不能连累第 4 句")
        assertEquals(story[4], String(good.audio!!.mp3))
        assertTrue(attempted.contains(story[3]))
        assertTrue(attempted.contains(story[4]))
        prefetch.cancel()
    }

    @Test
    fun `真实后台线程_失败不阻塞且取消作废在途`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val prefetch = SentencePrefetch(
            synthesizer = SentenceSynthesizer { text ->
                if (text == story[1]) {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    return@SentenceSynthesizer null // 模拟合成失败
                }
                SynthAudio(text.toByteArray(), "edge")
            },
            lookahead = 2,
        )
        prefetch.advance(0, story.subList(0, 3))
        assertTrue(entered.await(3, TimeUnit.SECONDS), "后台应按时启动前瞻合成")
        release.countDown()
        val failed = prefetch.take(1, 3_000L)
        assertTrue(failed.ready)
        assertNull(failed.audio)
        val other = prefetch.take(2, 3_000L)
        assertTrue(other.ready)
        assertNotNull(other.audio)
        prefetch.cancel()
    }

    /**
     * 讲故事级长文本离散事件对照：旧串行链路 vs 预流水，统一用 [>carpet] 的 gap_ms 口径
     * （上一句按节拍播完，到下一句首帧抵达屏之间，屏等了多久）。
     *
     * 虚拟时钟：合成 SYNTH_MS=1500（owner 实测句间约 1.5s）、每句播放 PLAY_MS=4500
     * （≥ 前瞻 2 句的合成耗时 2*1500，符合屏侧 2MB/64s 缓冲吃得下的前提）。
     */
    @Test
    fun `长文本模拟链路_gap_ms明显下降且seq换轮节拍逐帧不变`() {
        val synthMs = 1_500L
        val playMs = 4_500L

        // ---------- 旧链路：下一句合成完才发 ----------
        val oldClock = longArrayOf(0L)
        val oldBook = TurnAudioLedger("story-1")
        val oldFrames = mutableListOf<Pair<String, Int>>() // turnId to seq
        var oldGapMs = 0L
        story.forEachIndexed { i, text ->
            if (i > 0) oldGapMs += synthMs // 上一句播完到这一句首帧：干等一次合成
            oldClock[0] += synthMs
            val pcm = fakePcm(text)
            val effId = oldBook.beginSentence(pcm.size)
            val cmds = AudioChunks.commands(effId, pcm, oldClock[0], oldBook.seqStart, oldBook.bytesBefore + pcm.size)
            cmds.forEach { oldFrames += effId to it.seq.toInt() }
            if (oldBook.rolledOver) oldClock[0] += AudioChunks.ROLLOVER_GAP_MS
            oldBook.account(cmds.size, pcm.size)
            oldClock[0] += AudioChunks.millisOf(pcm.size).coerceAtMost(playMs)
        }

        // ---------- 新链路：当前句 pacer 期间后台前瞻 2 句 ----------
        val newClock = longArrayOf(0L)
        val newBook = TurnAudioLedger("story-1")
        val newFrames = mutableListOf<Pair<String, Int>>()
        val synth = { text: String ->
            newClock[0] += synthMs
            SynthAudio(text.toByteArray(), "edge")
        }
        val exec = ManualExecutor()
        val prefetch = SentencePrefetch(
            synthesizer = SentenceSynthesizer(synth),
            lookahead = 2,
            executor = exec,
        )
        var newGapMs = 0L
        story.forEachIndexed { i, text ->
            val audio = if (i == 0) {
                synth(text) // 首句决定首响延迟，行为不变
            } else {
                val t = prefetch.take(i, 0L)
                assertTrue(t.ready, "第 $i 句应在上一句播放期间已备好")
                if (!t.ready) newGapMs += synthMs
                t.audio ?: synth(text)
            }
            val pcm = fakePcm(String(audio.mp3))
            val effId = newBook.beginSentence(pcm.size)
            val cmds = AudioChunks.commands(effId, pcm, newClock[0], newBook.seqStart, newBook.bytesBefore + pcm.size)
            cmds.forEach { newFrames += effId to it.seq.toInt() }
            // 推完这句、pacer 开始前派前瞻窗口；后台合成耗的虚拟时间与 pacer 重叠
            prefetch.advance(i, story)
            val pacerMs = AudioChunks.millisOf(pcm.size).coerceAtMost(playMs)
            val prefetchStart = newClock[0]
            val pumped = exec.pumpAll() * synthMs
            assertTrue(pumped <= pacerMs, "前瞻合成必须落在当前句播放窗口内，不许积穿屏缓冲")
            if (newBook.rolledOver) newClock[0] += AudioChunks.ROLLOVER_GAP_MS
            newBook.account(cmds.size, pcm.size)
            newClock[0] += pacerMs - pumped // pacer 按真实播放时长走，重叠部分不重复计时
            assertTrue(newClock[0] >= prefetchStart)
        }
        prefetch.cancel()

        assertEquals(story.size, oldFrames.size.coerceAtMost(story.size))
        assertEquals(oldFrames, newFrames, "续 seq / 满轮换号 / 帧数逐帧一致，节拍口径不变")
        assertEquals(oldBook.turnId, newBook.turnId)
        assertEquals(oldBook.nextSeq, newBook.nextSeq)
        assertEquals(oldBook.turnBytes, newBook.turnBytes)
        assertEquals((story.size - 1) * synthMs, oldGapMs, "旧口径每句边界干等一次合成")
        assertEquals(0L, newGapMs, "预流水应把句边界合成空窗消到 0")
        assertTrue(oldGapMs - newGapMs >= 13_000L)
    }

    /**
     * 固定长度的假 PCM：让 ledger 的字节账在两条链路上完全相同。
     * 每句约 5.7 秒播放（≥ 前瞻 2 句 × 1.5 秒合成），10 句累计越过 SAFE_TURN_BYTES 触发一次满轮换号。
     */
    private fun fakePcm(text: String): ByteArray {
        val bytes = 180_000 + text.length * 200
        return ByteArray(bytes) { ((it * 37) and 0xff).toByte() }
    }
}
