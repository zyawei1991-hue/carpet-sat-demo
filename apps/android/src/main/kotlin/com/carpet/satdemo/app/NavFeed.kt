package com.carpet.satdemo.app

import com.carpet.satdemo.core.nav.NavPoint
import com.carpet.satdemo.core.nav.NavReading
import com.carpet.satdemo.core.protocol.GeodeticPosition
import com.carpet.satdemo.core.protocol.ScreenMessage

/**
 * 一轮导航的数据源。`AppRuntime.tickNav()` 只认这个接口 ——
 * 演示源 [DemoNavFeed] 和高德真源 [RouteNavFeed] 顶同一个位置，
 * 换来源不换链路：`NavGuide` 归一化、抢拍、`nav_shape` 分帧、屏页渲染逐字段同形。
 *
 * 提成接口而不是让 AppRuntime 里长出一条 if-else 分支，是为了"两个来源走同一条验收"：
 * 真路线一旦只在另一条代码路径上跑，演示跑绿的那些问题（撤帧、抢拍、空几何）就一个都没被验过。
 */
interface NavFeed {
    /** 这一轮挂在哪块锚点上。折线投影和屏侧旋转都以它为中心 */
    val anchor: GeodeticPosition

    /** 这一轮几何的批次号。换一轮就是新 id，屏手里那条旧折线当场作废（nav-frame.md §5） */
    val shapeId: String

    /** 路线全长（米）。卡上"全程"那一行读它，不许 UI 再手写一遍公里数 */
    val totalM: Int

    /** 这一轮预计要走多久（秒）。演示源按写死车速折算，真源用高德给的那份 */
    val totalSec: Long

    /** 到终点了 —— 调用方当场收这一轮，`state.nav` 整键撤掉 */
    val arrived: Boolean

    /** `nav_shape` 的载荷（锚点 ENU）。空表 = 底图一个点都没生成，卡上必须照实说 */
    val shapePoints: List<NavPoint>

    /**
     * 卡面和日志要说的来源。**两个来源不许混成一句话**：
     * 演示就是演示，真路线就写清是算出来的、多长。这是"不假造"在文案上的形状。
     */
    val sourceNote: String

    /** 每拍一次。[dtSec] 是上一拍到这一拍的间隔（当前 1 秒） */
    fun tick(dtSec: Double): NavReading

    /** 这一轮几何的分帧载荷。换 `shapeId` 就是新的一轮，屏手里旧折线当场作废 */
    fun shapeMessages(tsMs: Long): List<ScreenMessage>

    /**
     * 当前定位（WGS-84 原始值，每拍调一次；null = 这一刻没有定位）。
     *
     * 演示源用不上（它的车在写死的网格上按里程走，跟手机在哪儿无关），真源靠它把车贴到折线上。
     * 默认空实现是让"接不接定位"成为源的私事，而不是接口的必填项。
     */
    fun onPosition(pos: GeodeticPosition?) {}
}
