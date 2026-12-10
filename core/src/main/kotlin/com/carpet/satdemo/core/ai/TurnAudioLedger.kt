package com.carpet.satdemo.core.ai

/**
 * 同一轮长答的**音频账本**：seq 接续、字节累计、满轮换号。
 *
 * 协议约束（`protocol/screen-link.md`「音频通道」）：
 *  - 屏按 `turn_id + seq + total` 对账，`seq` 必须连续，缺一块整段丢；
 *  - `total` 超 2 MB（64 秒）固件把整段丢掉；
 *  - `turn_id` 变了 → 屏清缓冲重来。
 *
 * 所以长答（故事 300~600 字、连播十来句）在**单轮**里必然越过 64 秒上限 ——
 * 12-10 现场实报「故事讲两句就停」。解法是把一轮拆成若干个 `"{base}-c{n}"` 子轮：
 * 每个子轮的账面都压在 [AudioChunks.SAFE_TURN_BYTES] 之内，屏幕上是一个接一个的
 * 新轮（旧轮放完才换，子轮间听感是一段话的自然停顿），不是断掉的半句。
 *
 * 单线程使用（发送侧的串行 worker）：所有读写都在同一条线程上，不加锁。
 */
class TurnAudioLedger(val baseId: String) {

    /** 这一句要用的 turn_id：没换过轮就是 [baseId]，换过就是 `"{baseId}-c{n}"` */
    var turnId: String = baseId
        private set

    /** 下一帧的 seq（= 上一句最后一块的 seq + 1） */
    var nextSeq: Int = 0
        private set

    /** 本轮已推入的 PCM 字节数（= 各句 `total` 的累计口径） */
    var turnBytes: Int = 0
        private set

    /** [beginSentence] 刚做了换轮：调用方要在推第一块前等旧轮排空（[AudioChunks.ROLLOVER_GAP_MS]） */
    var rolledOver: Boolean = false
        private set

    private var rolloverSeq = 0

    /** 本句推送前读：这一句第一帧的 seq 起点与它前面的累计字节 */
    val seqStart: Int get() = nextSeq
    val bytesBefore: Int get() = turnBytes

    /**
     * 开始一句：给定这句的真实 PCM 字节数（null = 这句不走屏，比如落点在本机），
     * 判定要不要换轮。**换轮判定必须发生在推帧之前** —— 判定用的是已经推出去的累计，
     * 所以任何一个子轮的最终账面都 ≤ [AudioChunks.SAFE_TURN_BYTES]，不会越过固件硬线。
     * 返回这句应该用的 turn_id。
     */
    fun beginSentence(sentenceBytes: Int?): String {
        rolledOver = false
        if (sentenceBytes != null && turnBytes > 0 && turnBytes + sentenceBytes > AudioChunks.SAFE_TURN_BYTES) {
            rolloverSeq += 1
            turnId = "$baseId-c$rolloverSeq"
            nextSeq = 0
            turnBytes = 0
            rolledOver = true
        }
        return turnId
    }

    /** 一句推完记账：[frames] 是这句编出的 audio_chunk 帧数，[bytes] 是这句计入整轮的 PCM 字节数 */
    fun account(frames: Int, bytes: Int) {
        nextSeq += frames
        turnBytes += bytes
    }
}
