package com.carpet.satdemo.core.ai

import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * 周边搜索（12-05 场景表 #6）+ 英语陪练人格（#11）的钉子。
 *
 * **这里一条网络都不发**：带真 key + 带定位的组合会在 handle 里打真 HTTP，
 * 所以每条用例都刻意只满足"触发路径"所需的前置（没权限/没定位/没 key），
 * HTTP 与解析的行为分开在 [PoiNearby.parse]（纯函数）里称。
 */
class PoiSkillTest {

    // —— 问句 → 搜索词 ——

    @org.junit.jupiter.api.Test
    fun `类别词映射成高德搜索词`() {
        assertEquals("汽修", PoiNearby.keywordOf("附近哪修车"))
        assertEquals("汽修", PoiNearby.keywordOf("帮我找一家修理厂"))
        assertEquals("充电站", PoiNearby.keywordOf("附近哪有充电桩"))
        assertEquals("充电站", PoiNearby.keywordOf("附近能充电吗"))
        assertEquals("停车场", PoiNearby.keywordOf("附近停车场"))
        assertEquals("加油站", PoiNearby.keywordOf("附近能加油吗"))
        assertEquals("洗车", PoiNearby.keywordOf("最近的洗车店在哪"))
    }

    @org.junit.jupiter.api.Test
    fun `没有类别词就剥掉口头语拿剩下的当搜索词`() {
        assertEquals("星巴克", PoiNearby.keywordOf("附近有星巴克吗"))
        assertEquals("肯德基", PoiNearby.keywordOf("帮我找最近的肯德基"))
    }

    @org.junit.jupiter.api.Test
    fun `抽不出可搜的词就返回空 反问而不是空词打接口`() {
        assertNull(PoiNearby.keywordOf(null))
        assertNull(PoiNearby.keywordOf(""))
        assertNull(PoiNearby.keywordOf("附近怎么样"))
        assertNull(PoiNearby.keywordOf("附近？"))
    }

    // —— 解析（用 12-05 真实探针的响应形状，字段只留用得上的） ——

    private val V3_OK = """
        {"status":"1","info":"OK","infocode":"10000","count":"175",
         "pois":[
           {"name":"蔚来能源超级充电站(杭州成明停车场)","address":"湖墅南路1号市民公园内(北侧)",
            "distance":"113","location":"120.156280,30.274101","type":"汽车服务;充电站;充电站"},
           {"name":"特来电充电站(杭州成明停车快充)","address":[],"distance":"116","location":"120.156308,30.274033"}
         ]}
    """.trimIndent()

    @org.junit.jupiter.api.Test
    fun `解析真实形状的返回 距离折整 地址缺省为空`() {
        val places = PoiNearby.parse(V3_OK) ?: kotlin.test.fail("infocode=10000 应解析成功")
        assertEquals(2, places.size)
        assertEquals("蔚来能源超级充电站(杭州成明停车场)", places[0].name)
        assertEquals(113, places[0].distanceM)
        assertEquals("湖墅南路1号市民公园内(北侧)", places[0].address)
        // address 是 []（JSON 数组）时拿不到字符串，落成空 —— 不许炸
        assertEquals("", places[1].address)
        assertEquals(30.274101, places[0].gcjLat, 1e-6)
    }

    @org.junit.jupiter.api.Test
    fun `infocode 不是 10000 就是没查成 不是没有结果`() {
        val limited = """{"status":"0","info":"CUQPS_HAS_EXCEEDED_THE_LIMIT","infocode":"10021","pois":[]}"""
        assertNull(PoiNearby.parse(limited))
        assertNull(PoiNearby.parse("不是 JSON"))
    }

    @org.junit.jupiter.api.Test
    fun `查成了但半径内没有 返回空列表`() {
        val empty = """{"status":"1","infocode":"10000","count":"0","pois":[]}"""
        assertEquals(0, PoiNearby.parse(empty)?.size)
    }

    // —— URL 与日志 ——

    @org.junit.jupiter.api.Test
    fun `URL 带关键词坐标和参数 日志行不带 key`() {
        val url = PoiNearby.requestUrl("a-key", "充电站", 120.1551, 30.2741)
        assertContains(url, "key=a-key")
        assertContains(url, "location=120.155100%2C30.274100")
        assertContains(url, "radius=3000")
        assertContains(url, "v3/place/around")
        val log = PoiNearby.logLine("充电站", 120.1551, 30.2741)
        assertTrue(!log.contains("a-key"), "日志行带 key 等于把 key 写进日志")
        assertContains(log, "keywords=充电站")
    }

    // —— 坐标系：WGS-84 → GCJ-02 ——

    @org.junit.jupiter.api.Test
    fun `杭州一点的偏移落在国测局口径的量级内`() {
        // 本仓库定位一律 WGS-84（LocationMonitor 原始 GPS），高德要 GCJ-02，差 50~700 m
        val (gcjLat, gcjLon) = PoiNearby.wgsToGcj(30.2741, 120.1551)
        val offset = PoiNearby.metersBetween(30.2741, 120.1551, gcjLat, gcjLon)
        assertTrue(offset in 50.0..700.0, "偏移 $offset 米不在 50~700 米量级，公式或常数抄错了")
        // 境外不加偏
        val abroad = PoiNearby.wgsToGcj(35.6895, 139.6917)
        assertEquals(35.6895, abroad.first, 1e-9)
    }

    // —— 网关路由与兜底（零网络） ——

    @org.junit.jupiter.api.Test
    fun `没开读云端时被拦 拦下的话说清去哪开`() = runBlocking {
        val g = AiGateway(provider = LocalRuleProvider()) // 默认 ReadLocal
        val r = g.ask("附近哪修车", SkillContext())
        assertEquals("poi.nearby", r.skill)
        assertEquals(ReplySource.Denied, r.source)
        assertContains(r.text, "读云端")
    }

    @org.junit.jupiter.api.Test
    fun `开到读云端但没定位 说不准不猜`() = runBlocking {
        val g = AiGateway(skills = BuiltinSkills.registry(amapKey = "k"), provider = LocalRuleProvider(),
            initialGranted = PermissionTier.ReadCloud)
        val r = g.ask("附近哪有充电桩", SkillContext())
        assertEquals("poi.nearby", r.skill)
        assertContains(r.text, "没有定位")
    }

    @org.junit.jupiter.api.Test
    fun `有定位没key 明说这台包查不了`() = runBlocking {
        val g = AiGateway(provider = LocalRuleProvider(), initialGranted = PermissionTier.ReadCloud)
        val r = g.ask("附近哪修车", SkillContext(gnssLat = 30.2741, gnssLon = 120.1551))
        assertEquals("poi.nearby", r.skill)
        assertContains(r.text, "没配")
    }

    @org.junit.jupiter.api.Test
    fun `寻车的老问法不被周边搜索抢走`() {
        // 「停车位置」四字比 poi 的「停车」长，match 最长关键词赢 —— 寻车归 device.find
        assertEquals("device.find", BuiltinSkills.registry(amapKey = "k").match("停车位置")?.id)
        assertEquals("poi.nearby", BuiltinSkills.registry(amapKey = "k").match("附近哪停车")?.id)
    }

    @org.junit.jupiter.api.Test
    fun `问句原话进技能上下文由网关盖上去`() = runBlocking {
        // keywordOf 读的是 ctx.question（网关 copy 进去的），不是宿主提前填的：
        // 若盖词没发生，这句会落到「附近要找什么」的反问，而不是"查不了附近的汽修"
        val g = AiGateway(provider = LocalRuleProvider(), initialGranted = PermissionTier.ReadCloud)
        val r = g.ask("附近哪修车", SkillContext(gnssLat = 30.2741, gnssLon = 120.1551))
        assertEquals(ReplySource.LocalRule, r.source)
        assertContains(r.text, "查不了附近的汽修")
    }

    // —— 距离的读法 ——

    @org.junit.jupiter.api.Test
    fun `距离按米和公里两种口径说`() {
        assertContains(PoiNearby.placeLine(PoiNearby.Place("A", "某路1号", 113, 30.0, 120.0)), "113米")
        assertContains(PoiNearby.placeLine(PoiNearby.Place("B", "", 4300, 30.0, 120.0)), "4.3公里")
        // 没有距离字段就只报名字地址，不编一个数
        assertContains(PoiNearby.placeLine(PoiNearby.Place("C", "某路2号", null, 30.0, 120.0)), "C")
        assertTrue(!PoiNearby.placeLine(PoiNearby.Place("C", "某路2号", null, 30.0, 120.0)).contains("米"))
    }

    // —— 英语陪练人格（#11） ——

    @org.junit.jupiter.api.Test
    fun `english 场景落到陪练人格 不喂卫星`() {
        assertEquals(Persona.EnglishTutor, Persona.of(TurnScene.english))
        assertTrue(!Persona.EnglishTutor.satelliteFacts)
        // 其他场景一个都不变
        assertEquals(Persona.StoryTeller, Persona.of(TurnScene.story))
        assertEquals(Persona.Guardian, Persona.of(TurnScene.vehicle))
        assertEquals(Persona.Family, Persona.of(TurnScene.family))
        assertEquals(Persona.Assistant, Persona.of(TurnScene.assistant))
        assertEquals(Persona.Guardian, Persona.of(null))
    }

    @org.junit.jupiter.api.Test
    fun `陪练系统提示词是短暖不诊断 温度放开`() {
        val sys = OpenAiCompatProvider.systemOf(Persona.EnglishTutor)
        assertContains(sys, "不批改语法")
        assertContains(sys, "一两句")
        assertEquals(0.6, OpenAiCompatProvider.tempOf(Persona.EnglishTutor))
    }

    @org.junit.jupiter.api.Test
    fun `端点不在时陪练明说要接模型 不拿没数据糊弄`() = runBlocking {
        val g = AiGateway(provider = LocalRuleProvider())
        val r = g.ask("hello", SkillContext(), scene = TurnScene.english)
        assertContains(r.text, "英语陪练")
        assertContains(r.text, "模型")
        assertEquals(ReplySource.LocalFallback, r.source)
    }
}
