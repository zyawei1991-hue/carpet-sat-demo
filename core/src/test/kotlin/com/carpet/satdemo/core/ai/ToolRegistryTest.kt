package com.carpet.satdemo.core.ai

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/** 白名单/权限/工具数据形状的纯逻辑钉子（B 方案第二批，owner 12-19 四项拍板） */
class ToolRegistryTest {

    @Test
    fun `白名单就是审批过的四个且set_album_pick不在其中`() {
        assertEquals(
            listOf("find_car", "report_vehicle_status", "memory_recall", "send_preset"),
            ToolRegistry.WHITELIST.map { it.id },
        )
        assertEquals(null, ToolRegistry.byId("set_album_pick"))
        assertEquals(2, ToolRegistry.MAX_ROUNDS)
    }

    @Test
    fun `send_preset要NetworkOut其余三个只要ReadLocal`() {
        val byId = ToolRegistry.WHITELIST.associateBy { it.id }
        assertEquals(PermissionTier.NetworkOut, byId.getValue("send_preset").needs)
        assertEquals(PermissionTier.ReadLocal, byId.getValue("find_car").needs)
        assertEquals(PermissionTier.ReadLocal, byId.getValue("report_vehicle_status").needs)
        assertEquals(PermissionTier.ReadLocal, byId.getValue("memory_recall").needs)
        // 默认授予档 ReadLocal 下：send_preset 不够，其余三个够 —— 拍板②「默认拒」的判据源头
        assertFalse(PermissionTier.allows(PermissionTier.ReadLocal, PermissionTier.NetworkOut))
        assertTrue(PermissionTier.allows(PermissionTier.ReadLocal, PermissionTier.ReadLocal))
    }

    @Test
    fun `memory_recall说明写的是字段匹配不是语义检索`() {
        val spec = ToolRegistry.byId("memory_recall")!!
        assertTrue(spec.description.contains("字段匹配"))
        assertTrue(spec.parameters.contains("query"))
    }
}
