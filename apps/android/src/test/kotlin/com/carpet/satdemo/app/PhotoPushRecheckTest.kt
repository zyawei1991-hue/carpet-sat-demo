package com.carpet.satdemo.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

/**
 * 独立复核补的最小测试（新机2 12-14）：验证 1.29.57（#13/c2fa405）"最近 3 张落盘
 * filesDir/recent-photos、进程死后可重发"是否名副其实。
 *
 * 不碰生产代码：persistRecent/restoreRecent/remember 是 private，用反射触发，
 * 测"写盘 → 新实例恢复 → 上限 3 → 坏文件不崩"四件事。recentDir 参数本就为无 Context 单测留的口子。
 */
@RunWith(RobolectricTestRunner::class)
class PhotoPushRecheckTest {

    private fun newPush(dir: File) = PhotoPush(server = { null }, log = {}, recentDir = dir)

    /** 反射调私有 remember(jpeg) —— 真链路是 push() 成功后调它，这里绕过 Android Context 只测落盘 */
    private fun PhotoPush.rememberViaReflect(jpeg: ByteArray) {
        val m = PhotoPush::class.java.getDeclaredMethod("remember", ByteArray::class.java)
        m.isAccessible = true
        m.invoke(this, jpeg)
    }

    @Test
    fun `落盘写盘后新进程实例能恢复三张`() {
        val dir = Files.createTempDirectory("tk8-recent").toFile()
        val p1 = newPush(dir)
        val imgs = listOf(
            byteArrayOf(1, 2, 3),
            byteArrayOf(4, 5, 6),
            byteArrayOf(7, 8, 9),
        )
        imgs.forEach { p1.rememberViaReflect(it) }

        // 磁盘上确有 3 个 recent-N.jpg
        val onDisk = dir.listFiles { f -> f.extension == "jpg" }!!
        assertEquals(3, onDisk.size)
        assertTrue(onDisk.all { it.readBytes().isNotEmpty() })

        // 新建实例 = 模拟进程死后重启，restoreRecent() 在 init 里跑
        val p2 = newPush(dir)
        assertEquals(3, p2.recentCount)
    }

    @Test
    fun `超过三张只留最新三张且落盘同步收敛`() {
        val dir = Files.createTempDirectory("tk8-recent-cap").toFile()
        val p = newPush(dir)
        (1..5).forEach { p.rememberViaReflect(byteArrayOf(it.toByte())) }
        assertEquals(3, p.recentCount)
        assertEquals(3, dir.listFiles { f -> f.extension == "jpg" }!!.size)
        // 新实例也只接回 3 张
        assertEquals(3, newPush(dir).recentCount)
    }

    @Test
    fun `坏文件被跳过不崩且好文件仍恢复`() {
        val dir = Files.createTempDirectory("tk8-recent-bad").toFile()
        File(dir, "recent-0.jpg").writeBytes(byteArrayOf(9, 9, 9))
        File(dir, "recent-1.jpg").writeBytes(byteArrayOf(0)) // 好字节，也算有效文件
        File(dir, "notes.txt").writeText("ignore me")          // 非 jpg，应被过滤
        val p = newPush(dir) // restoreRecent 不能抛
        assertEquals(2, p.recentCount) // 两个 jpg 接回，txt 忽略
    }

    /** 反射读私有 recent 队列的快照（recentCount 只报数量，这里要看逐字节内容） */
    @Suppress("UNCHECKED_CAST")
    private fun PhotoPush.recentSnapshot(): List<ByteArray> {
        val f = PhotoPush::class.java.getDeclaredField("recent")
        f.isAccessible = true
        return (f.get(this) as ArrayDeque<ByteArray>).toList()
    }

    /**
     * 进程重启恢复回归（P0 修复新增用例，12-14）：
     * 进程 A 写入三张 → 磁盘落盘 → 构造一个全新实例模拟进程 B 重启，
     * 不仅数量要是 3，逐字节内容也必须和写入一致（防止"恢复了但拿错图/顺序乱"）。
     * 这条正是修 init 顺序前必挂、修完必绿的那一条。
     */
    @Test
    fun `进程重启恢复-新实例接回的图片逐字节一致且顺序不变`() {
        val dir = Files.createTempDirectory("tk8-restart-regression").toFile()
        val processA = newPush(dir)
        val written = listOf(
            byteArrayOf(0x11, 0x22, 0x33, 0x44),
            byteArrayOf(0x55, 0x66, 0x77, 0x88.toByte()),
            byteArrayOf(0x99.toByte(), 0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte()),
        )
        written.forEach { processA.rememberViaReflect(it) }
        assertEquals(3, dir.listFiles { f -> f.extension == "jpg" }!!.size) // 前置：确实落盘

        // 模拟进程重启：丢弃 A 实例的内存，只靠磁盘，构造新实例应在 init 里恢复
        val processB = newPush(dir)
        val restored = processB.recentSnapshot()
        assertEquals(3, restored.size)
        restored.forEachIndexed { i, jpeg ->
            assertTrue("第 $i 张恢复内容不一致", jpeg.contentEquals(written[i]))
        }
    }
}
