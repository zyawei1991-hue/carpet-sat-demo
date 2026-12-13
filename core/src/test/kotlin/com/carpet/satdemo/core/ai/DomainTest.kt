package com.carpet.satdemo.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 域批 0 的唯一新代码：**域是人格道的纯函数投影，不建表、不写盘、不加新枚举**
 * （`docs/TWIN-DOMAIN-IA-2026-12-13.md` §2 那张映射表 + §8-1）。
 * 这份单测钉的就是那张表的每一行，映射一改就得在这里改，改错了现场对不上账。
 */
class DomainTest {

    @Test
    fun `车域只收车载守护那一档`() {
        assertEquals(Domain.CAR, Domain.of(TurnScene.vehicle))
    }

    @Test
    fun `家域收亲子、讲故事、英语陪练`() {
        assertEquals(Domain.HOME, Domain.of(TurnScene.family))
        assertEquals(Domain.HOME, Domain.of(TurnScene.story))
        assertEquals(Domain.HOME, Domain.of(TurnScene.english))
    }

    @Test
    fun `生活域收通用助手与归不进任何页的那一轮`() {
        assertEquals(Domain.LIFE, Domain.of(TurnScene.assistant))
        // 圆屏报"时钟/图片/选场景"页时换算出来是 null（screenSceneOf），域按 AUTO 兜底落生活
        assertEquals(Domain.LIFE, Domain.of(null))
    }

    @Test
    fun `五档人格道全覆盖，不出现没归属的域`() {
        TurnScene.entries.forEach { scene ->
            val d = Domain.of(scene)
            assertTrue(listOf(Domain.CAR, Domain.HOME, Domain.LIFE).contains(d), "$scene -> $d")
        }
        // 三条域界线互不重叠：同一轮不许同时算进两域（批 0 是一轮一域）
        assertEquals(3, Domain.entries.size)
    }

    @Test
    fun `界面上的域名字两字以内`() {
        Domain.entries.forEach { assertTrue(it.label.length <= 2, it.label) }
        assertEquals(listOf("车", "家", "生活"), Domain.entries.map { it.label })
    }

    @Test
    fun `儿童域判定：亲子与讲故事算孩子在听，英语陪练与生活域不算`() {
        // 三条回归红线之一「儿童域不上行」的入口
        assertTrue(Domain.isKidsFacing(TurnScene.family))
        assertTrue(Domain.isKidsFacing(TurnScene.story))
        assertFalse(Domain.isKidsFacing(TurnScene.english))
        assertFalse(Domain.isKidsFacing(TurnScene.vehicle))
        assertFalse(Domain.isKidsFacing(TurnScene.assistant))
        assertFalse(Domain.isKidsFacing(null))
    }
}
