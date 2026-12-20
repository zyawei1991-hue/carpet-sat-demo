package com.carpet.satdemo.app

import com.starmax.bluetoothsdk.StarmaxSend
import com.starmax.bluetoothsdk.data.MessageType
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 星迈 SDK 编解码闭环的**纯 JVM 判据**（GATT 那层 Robolectric 摸不到，单独靠真表联调）。
 *
 * 这一层测的是"真表通道的字节从哪来"：告警上腕的 title/content 必须由官方 aar 的
 * [StarmaxSend.sendMessage] 编成 Protobuf 帧，我们不自己拼字节。这里验证编码器确实
 * 把消息内容和类型写进帧、且帧确定可复现——这几条一旦不成立，真表上就是乱文/不显示。
 */
class StarmaxSdkCodecTest {

    @Test
    fun `sendMessage 帧非空且带合法长度`() {
        val frame = StarmaxSend().sendMessage(MessageType.Other, "临期｜左前胎压偏低", "左前胎压 2.3 bar，比标定低 0.2")
        assertTrue(frame.isNotEmpty(), "sendMessage 不能编出空帧")
        assertTrue(frame.size >= 8, "Protobuf 帧这么短说不过去：${frame.size}B")
    }

    @Test
    fun `帧确定性 —— 同样输入逐字节一致`() {
        val a = StarmaxSend().sendMessage(MessageType.Other, "到点｜保养", "该做保养了")
        val b = StarmaxSend().sendMessage(MessageType.Other, "到点｜保养", "该做保养了")
        assertArrayEquals(a, b, "同一条告警两次编码必须逐字节一致，真表复现才对得上")
    }

    @Test
    fun `内容进帧 —— 标题或正文变了帧就变`() {
        val base = StarmaxSend().sendMessage(MessageType.Other, "临期｜胎压", "2.3 bar")
        val diffTitle = StarmaxSend().sendMessage(MessageType.Other, "到点｜胎压", "2.3 bar")
        val diffContent = StarmaxSend().sendMessage(MessageType.Other, "临期｜胎压", "2.2 bar")
        assertTrue(!base.contentEquals(diffTitle), "标题变了帧必须变")
        assertTrue(!base.contentEquals(diffContent), "正文变了帧必须变")
    }

    @Test
    fun `消息类型进帧 —— Other 与 Feishu 编出的帧不同`() {
        val other = StarmaxSend().sendMessage(MessageType.Other, "告警", "内容")
        val feishu = StarmaxSend().sendMessage(MessageType.Feishu, "告警", "内容")
        assertTrue(!other.contentEquals(feishu), "messageType 必须写进帧，否则手表按错类型显示")
    }

    @Test
    fun `配对帧非空`() {
        val frame = StarmaxSend().pair()
        assertTrue(frame.isNotEmpty(), "配对帧不能为空")
    }
}
