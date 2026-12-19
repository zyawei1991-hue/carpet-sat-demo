package com.carpet.satdemo.core.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenFwVersionTest {

    @Test
    fun parsesPlainTag() {
        val v = ScreenFwVersion.parse("v1.4.2")!!
        assertEquals(ScreenFwVersion(1, 4, 2), v)
        assertEquals("1.4.2", v.display())
    }

    @Test
    fun parsesWithoutVPrefix() {
        assertEquals(ScreenFwVersion(1, 4, 2), ScreenFwVersion.parse("1.4.2"))
    }

    @Test
    fun parsesDescribeWithCommits() {
        val v = ScreenFwVersion.parse("v1.4.2-3-gabc1234")!!
        assertEquals(3, v.commits)
        assertEquals("abc1234", v.sha)
        assertEquals("1.4.2+3", v.display())
    }

    @Test
    fun parsesDirtyForms() {
        val d1 = ScreenFwVersion.parse("v1.4.2-3-gabc1234-dirty")!!
        assertTrue(d1.dirty)
        assertEquals(3, d1.commits)
        val d2 = ScreenFwVersion.parse("v1.4.2-dirty")!!
        assertTrue(d2.dirty)
        assertEquals(0, d2.commits)
    }

    @Test
    fun rejectsJunk() {
        assertNull(ScreenFwVersion.parse("latest"))
        assertNull(ScreenFwVersion.parse("v1.4"))
        assertNull(ScreenFwVersion.parse("1.4.2-xyz"))
        assertNull(ScreenFwVersion.parse("v1.4.2-3-gabc1234-extra"))
        assertNull(ScreenFwVersion.parse(""))
    }

    @Test
    fun comparesVersionNumbers() {
        assertTrue(ScreenFwVersion.parse("v1.4.2")!! > ScreenFwVersion.parse("v1.4.1")!!)
        assertTrue(ScreenFwVersion.parse("v2.0.0")!! > ScreenFwVersion.parse("v1.99.99")!!)
        // tag 之后的提交也算更新：1.4.2+3 > 1.4.2
        assertTrue(ScreenFwVersion.parse("v1.4.2-3-gabc1234")!! > ScreenFwVersion.parse("v1.4.2")!!)
    }

    @Test
    fun dirtyDoesNotCountAsNewer() {
        val clean = ScreenFwVersion.parse("v1.4.2")!!
        val dirty = ScreenFwVersion.parse("v1.4.2-dirty")!!
        // 同版本同提交数：dirty 不参与排序 —— 脏工作区不是"更新的版本"
        assertEquals(0, clean.compareTo(dirty))
        assertNotEquals(clean, dirty) // 但展示上是两回事
    }

    @Test
    fun otaGateHelloNotBelowLatest() {
        // OTA 后验证门：hello.fw ≥ latest 才算成功
        val latest = ScreenFwVersion.parse("v1.4.3")!!
        assertTrue(ScreenFwVersion.parse("v1.4.3")!! >= latest)
        assertTrue(ScreenFwVersion.parse("v1.4.3-1-g0000abc")!! >= latest)
        assertTrue(ScreenFwVersion.parse("v1.4.2")!! < latest) // 低 = 回滚
    }

    @Test
    fun legacy999BaselineOnlyForMajor999() {
        // 999.x 老基线：占位版本，两端版本闸会误判"设备更新"，必须靠 force 绕过
        assertTrue(ScreenFwVersion.parse("999.0.0")!!.isLegacyForceBaseline)
        assertTrue(ScreenFwVersion.parse("v999.1.2")!!.isLegacyForceBaseline)
        assertTrue(ScreenFwVersion.parse("999.0.0-3-gabc1234")!!.isLegacyForceBaseline)
        // 正常版本链路恒 false —— v0.1.0/v0.1.1/v0.1.2 直升 v0.1.2 不得误伤
        assertTrue(!ScreenFwVersion.parse("v0.1.0")!!.isLegacyForceBaseline)
        assertTrue(!ScreenFwVersion.parse("v0.1.1")!!.isLegacyForceBaseline)
        assertTrue(!ScreenFwVersion.parse("v0.1.2")!!.isLegacyForceBaseline)
        assertTrue(!ScreenFwVersion.parse("v1.4.2")!!.isLegacyForceBaseline)
        // 解析不了不冒充基线
        assertTrue(!ScreenFwVersion.isLegacyForceBaseline("junk"))
        assertTrue(!ScreenFwVersion.isLegacyForceBaseline(null))
    }
}
