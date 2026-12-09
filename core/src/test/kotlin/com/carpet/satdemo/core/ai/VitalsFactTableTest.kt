package com.carpet.satdemo.core.ai

import com.carpet.satdemo.core.vitals.VitalKind
import com.carpet.satdemo.core.vitals.VitalReading
import com.carpet.satdemo.core.vitals.VitalSource
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertContains

/** 事实表那一道闸：戒指体征只能以真源、新鲜的姿态进发给模型的正文。 */
class VitalsFactTableTest {

    private val now = 10_000L
    private fun r(kind: VitalKind, v: Double, src: VitalSource = VitalSource.Device, at: Long = now) =
        VitalReading(kind, v, src, at)

    @Test
    fun `真源体征进事实表`() {
        val ctx = SkillContext(
            scene = "健康助手",
            vitals = listOf(r(VitalKind.HeartRate, 72.0), r(VitalKind.BloodOxygen, 98.0)),
        )
        val s = AiGateway.summarize(ctx, Persona.Assistant, now)
        assertContains(s, "([vital hr=72,spo2=98])")
    }

    @Test
    fun `示意数字进不了事实表`() {
        val ctx = SkillContext(
            scene = "健康助手",
            vitals = listOf(r(VitalKind.HeartRate, 72.0, VitalSource.Stub)),
        )
        val s = AiGateway.summarize(ctx, Persona.Assistant, now)
        assertTrue(!s.contains("vital"), "Stub 不许出现在发给模型的正文：$s")
    }

    @Test
    fun `没体征时那一段整条不出现`() {
        val s = AiGateway.summarize(SkillContext(scene = "健康助手"), Persona.Assistant, now)
        assertTrue(!s.contains("vital"), "空表占一行是错的口径：$s")
    }

    @Test
    fun `过期的体征不进事实表`() {
        val ctx = SkillContext(
            scene = "健康助手",
            vitals = listOf(r(VitalKind.HeartRate, 55.0, at = now - 60 * 60 * 1_000L)), // 一小时前
        )
        val s = AiGateway.summarize(ctx, Persona.Assistant, now)
        assertTrue(!s.contains("vital"), "一小时前的读数不许当作现在的说：$s")
    }
}
