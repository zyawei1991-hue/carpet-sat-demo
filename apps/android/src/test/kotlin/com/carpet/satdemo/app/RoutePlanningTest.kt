package com.carpet.satdemo.app

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.GnssSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 算路这一段的接线（`docs/AMAP-ROUTE-2026-11-30.md` §5、§7 第 4 步）。
 *
 * 联网那一下没法在单测里跑，也不需要 —— 要验的是**接线**：没 key 时不许转圈、
 * 每种失败原样落到卡上那一格、算成即起一轮真路线、偏航重算有上限不连发、
 * 贴不住折线时不许反过来报"到站"。
 * 取数注一个假口子（同数字钥匙的 `transport` 注入法），高德回包用文档样例。
 * 两个样例各管一件事：[okBody] 在北京（称"整条几何被丢掉"和"偏航中不许判到站"），
 * [localBody] 真从车脚下过（称"一次算路只发一记请求"—— 见 [AMapGeo.wgsToGcj] 那段：
 * 喂进去的必须是 GCJ-02 原文，折回 WGS-84 才压得上车）。
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w384dp-h836dp-xhdpi")
class RoutePlanningTest {

    private val dest = GeodeticPosition.of(30.2900, 120.1300)

    /**
     * 两步、向东再向北的一条路线。**经度在前的 GCJ-02 原文**，就是高德会给的样子。
     * 故意放在北京（文档那个样例）：这台模拟车在杭州，所以这一轮的投影一定偏航 ——
     * 几何超出 int16 会被整条丢掉，那正是"底图没发出去"那句话要出现的情形。
     */
    private val okBody = """{"status":"1","infocode":"10000","route":{"paths":[{
        "distance":"485","duration":"120","strategy":"10","restriction":"0","toll_distance":"0",
        "steps":[{"instruction":"沿文一西路行驶385米,右转","road":"文一西路","distance":"385",
                  "action":"右转","assistant_action":"","polyline":"116.481247,39.990704;116.486247,39.990704"},
                 {"instruction":"沿教工路行驶100米","road":"教工路","distance":"100",
                  "action":"无基本导航动作","assistant_action":"到达目的地",
                  "polyline":"116.486247,39.990704;116.486247,39.991604"}]}]}}"""

    private fun app(fetcher: ((String) -> String)? = null, key: String = "test-key") =
        AppRuntime(ApplicationProvider.getApplicationContext(), amapKey = key, routeFetcher = fetcher, aiProviderOverride = FakeAiProvider())

    /**
     * Robolectric 里没有 GPS。算路的起点必须是**真定位**，不许拿杭州默认点冒充，
     * 所以这几个用例先喂一帧固定点（和 `LocationMonitor` 回调进来的是同一个入口）。
     */
    private fun AppRuntime.withHangzhouFix() {
        runtime.onFix(30.2741, 120.1551, GnssSource.phone, 1.2, 0.5)
    }

    /** 高德给的是 GCJ-02 原文，`RouteNavFeed` 拿到才折回 WGS-84 —— 所以"路线正好压在车上"必须用折过去的坐标写 */
    private fun gcjPoint(latWgs: Double, lonWgs: Double): String {
        val p = AMapGeo.wgsToGcj(GeodeticPosition.of(latWgs, lonWgs))
        return "%.6f,%.6f".format(p.longitude.degrees, p.latitude.degrees)
    }

    /**
     * 一条**真的从这台模拟车脚下过**的 3 公里路线（起点即固定点，终点即 [dest]）。
     * [okBody] 那条在北京，第一拍就偏航，称不出"一次算路只发一记请求"——
     * 起导航那一拍 `beginNav` 会当场走一拍（`AppRuntime.kt:270`），偏航成立就是第二记。
     */
    private fun localBody() = """{"status":"1","infocode":"10000","route":{"paths":[{
        "distance":"3000","duration":"480","strategy":"10","restriction":"0","toll_distance":"0",
        "steps":[{"instruction":"沿文一西路行驶1500米,左转","road":"文一西路","distance":"1500",
                  "action":"右转","assistant_action":"",
                  "polyline":"${gcjPoint(30.2741, 120.1551)};${gcjPoint(30.2820, 120.1425)}"},
                 {"instruction":"沿教工路行驶1500米","road":"教工路","distance":"1500",
                  "action":"无基本导航动作","assistant_action":"到达目的地",
                  "polyline":"${gcjPoint(30.2820, 120.1425)};${gcjPoint(30.2900, 120.1300)}"}]}]}}"""

    /**
     * 等一次算路落回。**取数那半在 `Dispatchers.IO` 上，只有结果才切回 Main**，
     * 而 Robolectric 的主循环是暂停的 —— `idle()` 只跑掉此刻排队的任务，
     * 等不到那条后台线程，于是"没算完"会被读成"算成了/算坏了"以外的第三种样子。
     *
     * 用 `runToEndOfTasks()` 不用 `idle()`：后者会把**延时任务**一并推进去，
     * 而 `beginNav` 起的就是 1 Hz 那一拍 —— 一次 settle 就把导航跑到"到站"，
     * 测试等的是 HTTP，不该顺手把一整轮导航跑完。
     * 按次数收口不按时间：paused 时钟下墙钟不往前走，拿它算截止会自旋到永远。
     */
    private fun AppRuntime.settle() {
        repeat(200) {
            shadowOf(Looper.getMainLooper()).runToEndOfTasks()
            if (routePlan.value !is AppRuntime.RoutePlan.Planning) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).runToEndOfTasks()
    }

    /** 没定位时的口径：照实说算不出来，一次请求都不发 —— 拿假起点算出一条真路线更糟 */
    @Test
    fun `没有定位时不算路 也不编一个起点`() {
        var called = 0
        val a = app(fetcher = { called++; okBody })
        try {
            a.planRoute(dest, "车位")
            a.settle()
            val plan = a.routePlan.value
            assertTrue("实际=$plan", plan is AppRuntime.RoutePlan.Failed)
            assertTrue((plan as AppRuntime.RoutePlan.Failed).line.contains("没有定位"))
            assertEquals(0, called)
            assertEquals(null, a.navFeed.value)
        } finally {
            a.release()
        }
    }

    @Test
    fun `没配 key 时直接说没配 一次请求都不发`() {
        var called = 0
        val a = app(fetcher = { called++; okBody }, key = "")
        try {
            a.planRoute(dest, "车位 30.274, 120.155")
            a.settle()
            val plan = a.routePlan.value
            assertTrue("实际=$plan", plan is AppRuntime.RoutePlan.Failed)
            assertTrue((plan as AppRuntime.RoutePlan.Failed).line.contains("amap.key"))
            assertEquals("没 key 不许把请求发出去", 0, called)
        } finally {
            a.release()
        }
    }

    @Test
    fun `算成即起一轮真路线 来源说的是高德不是演示`() {
        val a = app(fetcher = { okBody })
        try {
            a.withHangzhouFix()
            a.planRoute(dest, "车位 30.274, 120.155")
            a.settle()
            val feed = a.navFeed.value
            assertTrue("算完没有起导航：${a.status.value.log}", feed is RouteNavFeed)
            assertEquals(485, feed?.totalM)
            assertTrue(feed!!.sourceNote, feed.sourceNote.startsWith("高德路线："))
            assertTrue(a.routePlan.value is AppRuntime.RoutePlan.Ready)
        } finally {
            a.release()
        }
    }

    /** 10001 那一句要能看出是 key 的事，不是"网络不好，再试试" */
    @Test
    fun `key 无效那一档原样落到卡上`() {
        val a = app(fetcher = { """{"status":"0","info":"INVALID_USER_KEY","infocode":"10001"}""" })
        try {
            a.withHangzhouFix()
            a.planRoute(dest, "车位")
            a.settle()
            val plan = a.routePlan.value as AppRuntime.RoutePlan.Failed
            assertTrue(plan.line, plan.line.contains("10001"))
            assertEquals(null, a.navFeed.value)
        } finally {
            a.release()
        }
    }

    /**
     * 贴不住折线时不许判「到站」。投影被夹在折线端点上，`totalM - distM` 看着像只剩几米 ——
     * 车实际在线外几十公里，那一轮就被自己判死、屏和语音一起收工。这条钉住"偏航优先于到站"。
     */
    @Test
    fun `贴不住折线时不许判到站`() {
        val a = app(fetcher = { okBody })
        try {
            a.withHangzhouFix()
            a.planRoute(dest, "车位")
            a.settle()
            assertTrue("算完没起导航：${a.status.value.log}", a.navFeed.value is RouteNavFeed)
            repeat(5) { a.tickNav() }
            a.settle()
            assertTrue(
                "车在那条线外面，导航却自己停了：${a.status.value.log}",
                a.navFeed.value is RouteNavFeed,
            )
        } finally {
            a.release()
        }
    }

    /**
     * 偏航自动重算的上限。**这条盯的是配额**：车沿着一条算错的线开时，1 Hz 的拍里偏航每拍都成立，
     * 没有节流就是一秒一次 HTTP —— 现场看不出区别，只有第二天的账单看得出。
     */
    @Test
    fun `偏航重算有上限 不会一秒一次刷配额`() {
        var calls = 0
        val a = app(fetcher = { calls++; localBody() })
        try {
            a.withHangzhouFix()
            a.planRoute(dest, "车位")
            a.settle()
            assertEquals("路线压在车上、一次算路只该发一记请求：${a.status.value.log}", 1, calls)
            // 把车挪到那条线外约 2.9 公里：之后每一拍都偏航。重算必须发生，但绝不满拍发生
            a.runtime.onFix(30.3100, 120.1800, GnssSource.phone, 1.2, 0.5)
            repeat(6) { a.tickNav(); a.settle() }
            assertTrue("一次都没重算，说明偏航那条路没接上：calls=$calls", calls >= 2)
            assertTrue("重算次数没被夹住：calls=$calls", calls <= 1 + AppRuntime.MAX_REPLAN)
            val log = a.status.value.log.joinToString("|")
            assertTrue("没说出不再重算这件事：$log", log.contains("不再自动重算"))
        } finally {
            a.release()
        }
    }

    /**
     * 12-11「金茂大厦被导到大西北」的接线回归：搜关键词只出候选、不自动算路；
     * 候选按本市优先排（高德把西安排第一，也要把杭州顶上来）；点哪条才拿哪条去算路。
     * 两条路线的 body 不同（北京 vs 杭州），靠 destLabel 认出用的是候选那条。
     */
    @Test
    fun `搜地点只出候选 选中后才按本市那条算路`() {
        val tipsBody = buildString {
            val far = """{"name":"金茂大厦","district":"陕西省西安市雁塔区","adcode":"610113","address":"科技路","location":"${gcjPoint(34.2300, 108.9400)}"}"""
            val near = """{"name":"金茂大厦","district":"浙江省杭州市滨江区","adcode":"330108","address":"江南大道","location":"${gcjPoint(30.2080, 120.2120)}"}"""
            append("""{"status":"1","count":"2","info":"OK","infocode":"10000","tips":[$far,$near]}""")
        }
        var routedDest = ""
        val a = app(fetcher = { url ->
            if (url.contains("inputtips")) tipsBody
            else { routedDest = url; okBody }
        })
        try {
            a.withHangzhouFix()
            a.searchDestinations("金茂大厦")
            // 候选那半在 IO 上，复用 settle 等到不是 Planning
            repeat(200) {
                shadowOf(Looper.getMainLooper()).runToEndOfTasks()
                if (a.routePlan.value !is AppRuntime.RoutePlan.Planning) return@repeat
                Thread.sleep(10)
            }
            val cands = a.destCandidates.value
            assertEquals("候选应有两条", 2, cands.size)
            assertEquals("没把本市那条顶到第一", "浙江省杭州市滨江区", cands[0].district)
            assertEquals("搜完不该自己算路", "", routedDest)
            assertTrue("搜完导航不该直接起", a.navFeed.value == null)
            assertTrue("候选格该有一句说明", a.destCandidatesNote.value?.contains("最近") == true)

            a.selectDestination(cands[0])
            a.settle()
            assertTrue("点了候选没算路：${a.status.value.log}", a.navFeed.value is RouteNavFeed)
            assertTrue("算路终点不是杭州那条：${a.status.value.log}",
                a.navEndpoints.value?.destFrom?.contains("杭州市滨江区") == true)
            assertTrue("候选列表点完应收起", a.destCandidates.value.isEmpty())
        } finally {
            a.release()
        }
    }

    /**
     * 拍板③（owner 12-03 拍了「导航跳页选 ③」）：真路线起导航那一拍，App 顺带把屏翻到导航页；
     * 演示折线那一档**不许抢页** —— 人正在看别的页时，一条写死的折线没资格把屏拽走。
     * 这条称的是"发没发那一帧"（`dialog.action=nav`），屏到底切没切归现场验收单 S8 那条称。
     */
    @Test
    fun `真路线带跳页，演示折线不抢页`() {
        val a = app(fetcher = { okBody })
        try {
            a.withHangzhouFix()
            a.planRoute(dest, "车位")
            a.settle()
            val jumps = { a.status.value.log.count { it.contains("dialog.action") } }
            assertEquals("算成真路线却没让屏跳页：${a.status.value.log}", 1, jumps())

            a.stopNav()
            a.startDemoNav()
            assertEquals("演示折线也去抢屏的页了：${a.status.value.log}", 1, jumps())

            // 上一轮还在跑时再点一次：不许静默返回（owner 那句"点了没反应"），要说清怎么换
            a.startDemoNav()
            assertTrue(
                "重复起导航时什么都没提示：snack=${a.snack.value}",
                a.snack.value?.contains("已经有一段在跑") == true,
            )
        } finally {
            a.release()
        }
    }
}
