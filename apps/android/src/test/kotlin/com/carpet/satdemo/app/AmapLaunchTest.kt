package com.carpet.satdemo.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carpet.satdemo.core.protocol.GeodeticPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * 「拉起高德导航」这一下在**没有高德的机器上**怎么表现（owner 12-03：把 App 里那套导航换成拉起高德）。
 *
 * 这台称不了"高德打开之后画成什么样"，能称的是我们这侧的三件事：Intent 发的是原生那条 scheme、
 * 坐标是 GCJ-02、没目的地时不许悄悄发一条空 Intent 而要说清楚缺什么。
 */
@RunWith(AndroidJUnit4::class)
class AmapLaunchTest {

    private val wgs = GeodeticPosition.of(31.166096, 121.395203)

    @Test
    fun launchSendsTheNativeSchemeWithGcjCoordinates() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val outcome = AmapNav.launch(app, wgs, "车位 test")
        assertTrue(outcome.toString(), outcome is AmapNav.Outcome.Opened)
        val intent = shadowOf(app).nextStartedActivity
        assertTrue(intent.toString(), intent.dataString!!.startsWith("androidamap://navi"))
        val gcj = AMapGeo.wgsToGcj(wgs)
        val lat = Regex("lat=([\\d.]+)").find(intent.dataString!!)!!.groupValues[1].toDouble()
        assertEquals(gcj.latitude.degrees, lat, 1e-6)
        assertTrue("跨页启动要 NEW_TASK", intent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun openWithoutAnyTargetSaysWhatIsMissingInsteadOfFiringAnIntent() {
        val app = AppRuntime(ApplicationProvider.getApplicationContext(), embeddedDigitalKey = null, aiProviderOverride = FakeAiProvider())
        try {
            assertNull(app.amapNav.value)
            app.openAmapNav("")
            val line = app.amapNav.value.orEmpty()
            assertTrue(line, line.contains("还不知道去哪儿"))
            assertTrue(
                "没目的地就不该把 Intent 发出去",
                shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity == null,
            )
        } finally {
            app.release()
        }
    }
}
