package com.carpet.satdemo.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import com.carpet.satdemo.core.maint.WorkOrderCodec
import com.carpet.satdemo.core.vehicle.ReadingKey
import com.carpet.satdemo.core.vehicle.TIRE_KEYS
import com.carpet.satdemo.core.vehicle.ValueSource
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 车况卡的手填读数（工单 `reczz28damGo0XkI`）。
 *
 * 这一段最怕的不是"填不进去"，是**填进去之后说不清它是谁给的**：车主照仪表盘抄的数
 * 和我们编的示意数在界面上必须一眼分得开，否则接真源那天没人敢信这张卡。
 * 所以每一组都同时称两件事：值对不对，**来源档对不对**。
 *
 * 平台侧的口径先记在这儿（`docs/DIGITAL-KEY-EVAL-2026-11-25.md` §1）：里程给的是区间值、
 * 油量只在带油感线的型号上有、胎压接口不存在 —— 手填不是过渡遮羞布，是这三项的长期路径。
 */
@RunWith(AndroidJUnit4::class)
class VehicleManualReadingTest {

    private fun store(): MaintStore = MaintStore(
        MaintStore.dataStoreFor(
            ApplicationProvider.getApplicationContext<Context>().cacheDir.resolve("v-${System.nanoTime()}"),
        ),
    )

    private fun dirStore(dir: File): MaintStore = MaintStore(MaintStore.dataStoreFor(dir))

    @Test
    fun `没填过的时候四项都照实说是桩`() {
        val s = store()
        val b = s.board(null, null, false)
        assertEquals(0, s.manualFilledCount())
        listOf(ReadingKey.OdometerKm, ReadingKey.FuelFraction, ReadingKey.TireFl).forEach { k ->
            assertEquals("$k 没填过就该打桩标", ValueSource.Stub, b.of(k)?.source)
        }
        assertEquals("示意数字 · 还没接上真车", b.badge(listOf(ReadingKey.OdometerKm) + TIRE_KEYS))
    }

    @Test
    fun `填了里程就换成填的那条，时刻是填写那一刻不是读数这一刻`() {
        val s = store()
        val before = System.currentTimeMillis()
        s.setOdometerKm(31_200)
        val after = System.currentTimeMillis()
        val r = s.board(null, null, false).of(ReadingKey.OdometerKm)!!
        assertEquals(31_200.0, r.value, 0.0)
        assertEquals(ValueSource.User, r.source)
        // takenAtMs 不许被 now 顶掉：读数模型那条注释要求的是"什么时候取的"，
        // 填于三个月前的里程挂上今天的时间，界面上就没人看得出来该重填了
        assertTrue("填写时刻没进读数", r.takenAtMs in before..after)
        assertEquals(1, s.manualFilledCount())
    }

    @Test
    fun `只填一只轮不等于整组变真，别三只照旧打桩`() {
        val s = store()
        s.setTireDeci(ReadingKey.TireFl, 21)   // 2.1 bar
        val b = s.board(null, null, false)
        assertEquals(ValueSource.User, b.of(ReadingKey.TireFl)?.source)
        assertEquals(ValueSource.Stub, b.of(ReadingKey.TireRr)?.source)
        // 补气那条的依据掺着桩，标就还在 —— 逐项覆盖不是"填一项洗一组"
        val sg = s.suggest(b).single { it.rule == "tire.low" }
        assertEquals("示意数字 · 还没接上真车", sg.badge)
    }

    @Test
    fun `填过之后建议不再打示意标，但判据那条手册标照旧在`() {
        val s = store()
        val before = s.suggest(s.board(null, null, false)).single { it.rule == "service.due" }
        // 里程没填的时候这条建议是拿桩里程算的，标必须在
        assertEquals("示意数字 · 还没接上真车", before.badge)
        s.setOdometerKm(31_200)
        val after = s.suggest(s.board(null, null, false)).single { it.rule == "service.due" }
        // 读数轴变真了
        assertNull("两条依据都是车主填的，建议自己不该再说自己是示意", after.badge)
        // 判据轴没动：间隔还是手册没到那份
        assertEquals("保养周期还是示意，手册没到", after.judgement.source.badge)
    }

    @Test
    fun `保养单上的里程就是卡上那一个数`() {
        val s = store()
        val all = s.suggest(s.board(480, 500, false))
        val picked = all.take(1)
        assertEquals(
            MaintStore.DEFAULT_ODOMETER_KM,
            WorkOrderCodec.decode(WorkOrderCodec.encode(s.order(picked))).odometerKm,
        )
        s.setOdometerKm(45_678)
        val decoded = WorkOrderCodec.decode(WorkOrderCodec.encode(s.order(picked)))
        assertEquals(45_678, decoded.odometerKm)
    }

    @Test
    fun `填到装不进保养单的上限就钳住，别等生成工单才炸`() {
        val s = store()
        s.setOdometerKm(1_500_000)
        assertEquals(MaintStore.MAX_ODO_KM, s.odometerKm())
        // 钳过之后工单构造不许抛 —— 抛在现场点「生成保养单」那一下最糟
        assertNotNull(WorkOrderCodec.decode(WorkOrderCodec.encode(s.order(emptyList()))))
        s.setFuelQuarter(9)
        assertEquals(4, s.fuelQuarter())
        s.setTireDeci(ReadingKey.TireFr, 300)
        assertEquals(99, s.tireDeci(ReadingKey.TireFr))
    }

    @Test
    fun `填反了不许编一个结论`() {
        val s = store()
        s.setOdometerKm(1_000)      // 比"上次保养时里程"还小
        val b = s.board(null, null, false)
        assertTrue(
            "里程比上次保养还早，这条该整条消失而不是猜哪个对",
            s.suggest(b).none { it.rule == "service.due" },
        )
    }

    @Test
    fun `填过的项重开一次还在，来源也还是你填的`() {
        val dir = ApplicationProvider.getApplicationContext<Context>().cacheDir.resolve("v-shared-${System.nanoTime()}")
        val a = dirStore(dir)
        a.setOdometerKm(52_300)
        a.setFuelQuarter(2)
        a.setTireDeci(ReadingKey.TireRl, 23)
        val b = dirStore(dir)
        assertEquals(52_300, b.odometerKm())
        assertEquals(2, b.fuelQuarter())
        assertEquals(23, b.tireDeci(ReadingKey.TireRl))
        val board = b.board(null, null, false)
        assertEquals(ValueSource.User, board.of(ReadingKey.FuelFraction)?.source)
        assertEquals(0.5, board.of(ReadingKey.FuelFraction)?.value ?: 0.0, 0.0001)
        assertEquals(ValueSource.Stub, board.of(ReadingKey.TireRr)?.source)
    }

    @Test
    fun `都改回示意是真的清干净，落盘里也不留`() {
        val dir = ApplicationProvider.getApplicationContext<Context>().cacheDir.resolve("v-clear-${System.nanoTime()}")
        val a = dirStore(dir)
        a.setOdometerKm(60_000)
        a.setFuelQuarter(1)
        TIRE_KEYS.forEach { a.setTireDeci(it, 20) }
        assertEquals(6, a.manualFilledCount())
        a.clearManualReadings()
        assertEquals(0, a.manualFilledCount())
        val board = a.board(null, null, false)
        listOf(ReadingKey.OdometerKm, ReadingKey.FuelFraction).plus(TIRE_KEYS).forEach {
            assertEquals("$it 清完该退回桩", ValueSource.Stub, board.of(it)?.source)
        }
        // 重建一次才算数：内存清了而文件里还留着，下次开机它自己回来
        assertEquals(0, dirStore(dir).manualFilledCount())
    }

    @Test
    fun `续航没有手填这条路`() {
        val dir = ApplicationProvider.getApplicationContext<Context>().cacheDir.resolve("v-range-${System.nanoTime()}")
        val s = dirStore(dir)
        s.setOdometerKm(70_000)
        s.setFuelQuarter(3)
        TIRE_KEYS.forEach { s.setTireDeci(it, 25) }
        assertEquals("五项手填全用上也只有 6 项（里程+油量+四轮）", 6, s.manualFilledCount())
        assertEquals(
            "剩余续航不开放手填：只有车厂接口那条是真的",
            ValueSource.Stub,
            s.board(null, null, false).of(ReadingKey.RangeKm)?.source,
        )
        // 代码形状也钉住：MaintStore 里不许出现往续航上写值的口
        val src = File("src/main/kotlin/com/carpet/satdemo/app/MaintStore.kt")
        if (src.isFile) {
            assertTrue(
                "MaintStore 出现了写续航的口，那条数就不是测出来的了",
                "fun setRange" !in src.readText(),
            )
        }
    }

    /** 这条不是功能断言，是给"别把同步 getter 当 flow 用"那条坑留的钉子 */
    @Test
    fun `每填一次翻一格，界面才有理由重算文案`() {
        val live = store()
        val seen = mutableListOf(live.manualTick.value)
        live.setOdometerKm(12_345)
        seen += live.manualTick.value
        live.setFuelQuarter(1)
        seen += live.manualTick.value
        live.setTireDeci(ReadingKey.TireFl, 24)
        seen += live.manualTick.value
        live.clearManualReadings()
        seen += live.manualTick.value
        // 手填走的是 DataStore 同步快照，Compose 订阅不到；翻 tick 是它唯一的"变了"信号
        assertTrue("手填变更没翻 tick，卡片填完那段文案停在旧值", seen.zipWithNext().all { (a, b) -> b > a })
        assertEquals(4, seen.size - 1)
    }
}
