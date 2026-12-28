package com.copilot.amaze.ui

import android.location.Location
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.engine.Hub
import com.copilot.amaze.overlay.PillOverlay
import com.copilot.amaze.overlay.PillView
import com.copilot.amaze.overlay.StripView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl
import java.time.Duration

/** The floating pill and its quick strip, touched like on the head unit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "w1024dp-h600dp-land-mdpi")
class PillTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var engine: Engine
    private lateinit var pill: PillOverlay
    private val main get() = shadowOf(Looper.getMainLooper())

    @Before fun setUp() {
        assumeTrue(System.getProperty("screenshots") == "1")
        Hub.resetForTest()
        Engine.testUpdateUrl = "http://127.0.0.1:1/none"
        ShadowSettings.setCanDrawOverlays(true)
        engine = Hub.engine(app)
        Ui.init(app)
        engine.linkListener.onOpened()
        engine.testSnapshot = DemoReplay(app).at(130.0)
        pill = PillOverlay(app, engine).also { it.start() }
        main.idle()
    }

    @After fun tearDown() {
        if (::pill.isInitialized) pill.stop()
        Engine.testUpdateUrl = null
        Hub.resetForTest()
    }

    private val windows: List<View> get() =
        Shadow.extract<ShadowWindowManagerImpl>(app.getSystemService(android.content.Context.WINDOW_SERVICE)).views
    private val pillView get() = windows.filterIsInstance<PillView>().singleOrNull()
    private val strip get() = windows.filterIsInstance<StripView>().singleOrNull()
    private val View.place get() = layoutParams as WindowManager.LayoutParams

    private fun size(v: View) {
        v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun touch(v: View, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), action, x, y, 0)
        v.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun tap(v: View, x: Float = v.width / 2f, y: Float = v.height / 2f) {
        touch(v, MotionEvent.ACTION_DOWN, x, y)
        touch(v, MotionEvent.ACTION_UP, x, y)
    }

    private fun openStrip(): StripView {
        val v = pillView!!
        size(v)
        tap(v)
        return strip!!.also { size(it) }
    }

    private fun press(a: StripView.Action) {
        val s = openStrip()
        tap(s, s.width / 4f * (a.ordinal + 0.5f))
    }

    @Test fun aTapOpensTheStripAtOnceAndItClosesByItself() {
        assertNotNull(pillView)
        assertNull(strip)
        val s = openStrip()                                      // no time has passed since the finger went up
        for (w in listOf(pillView!!, s)) {
            val flags = w.place.flags
            assertTrue("can't take the focus from Maps", flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            assertEquals("only as large as what it shows", WindowManager.LayoutParams.WRAP_CONTENT, w.place.width)
            assertEquals(WindowManager.LayoutParams.WRAP_CONTENT, w.place.height)
        }
        assertTrue("each button is at least 64 dp", s.width / 4 >= 64 && s.height >= 64)
        assertTrue("under the pill", s.place.y >= pillView!!.place.y + pillView!!.height)
        main.idleFor(Duration.ofMillis(3_900))
        assertNotNull(strip)
        main.idleFor(Duration.ofMillis(200))
        assertNull("closed after 4 s", strip)
        assertNotNull(pillView)
        openStrip()
        tap(pillView!!)
        assertNull("a second tap closes it", strip)
    }

    @Test fun openAppAndSummary() {
        press(StripView.Action.OPEN)
        val open = shadowOf(app).nextStartedActivity
        assertEquals(MainActivity::class.java.name, open.component!!.className)
        assertFalse(open.getBooleanExtra(MainActivity.EXTRA_SUMMARY, false))
        assertNull(strip)
        press(StripView.Action.SUMMARY)
        assertTrue(shadowOf(app).nextStartedActivity.getBooleanExtra(MainActivity.EXTRA_SUMMARY, false))
    }

    @Test fun muteAndUnmute() {
        assertEquals(0, engine.muteLeftMs)
        press(StripView.Action.MUTE)
        assertTrue(engine.muteLeftMs in 299_000..Engine.MUTE_MS)
        press(StripView.Action.MUTE)
        assertEquals(0, engine.muteLeftMs)
    }

    @Test fun plusBreakerRemembersWhereTheStripWasOpened() {
        press(StripView.Action.BREAKER)                          // no GPS: nothing is saved
        val worker = shadowOf((Engine::class.java.getDeclaredField("thread").apply { isAccessible = true }.get(engine) as HandlerThread).looper)
        fun at(lat: Double) {
            engine.onLocation(Location("gps").apply {
                latitude = lat; longitude = 77.5946; accuracy = 5f; speed = 5f; bearing = 0f
                time = 1_798_365_600_000L; elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            })
            worker.idle()
        }
        at(12.9716)
        assertTrue(engine.roadNearest().isEmpty())
        val s = openStrip()
        at(12.9726)                                              // 110 m further on
        tap(s, s.width / 4f * 1.5f)
        worker.idle()
        at(12.9726)
        main.idle()
        ShadowSystemClockStep.pass(6_000)
        at(12.9726)
        ShadowSystemClockStep.pass(300)
        worker.idle()
        val p = engine.roadNearest().single()
        assertEquals("BREAKER", p.type)
        assertEquals("where the strip opened, not where the button was pressed", 110.0, p.distanceM, 2.0)
    }

    @Test fun aWiderPillKeepsItsSide() {
        val v = pillView!!
        size(v)
        val edge = v.place.x + v.width
        assertEquals(1024 - 16, edge)
        engine.testSnapshot = DemoReplay(app).at(203.0)          // breaker ahead
        main.idleFor(Duration.ofMillis(600))
        size(v)
        assertEquals("grows away from the edge of the screen", edge, v.place.x + v.width)
        assertEquals("still 64 dp high, plus its shadow", 68, v.height)
    }
}

private object ShadowSystemClockStep {
    fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
}
