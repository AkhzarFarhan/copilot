package com.copilot.amaze.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.engine.Hub
import com.copilot.amaze.ui.screens.SettingsScreen
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.Dialogs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/** Touch on the Drive screen, the keypad's size and the two-pane Settings, on the real views. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1024dp-h600dp-land-mdpi")
class DriveViewTest {
    private class Log : DriveView.Actions {
        val calls = ArrayList<String>()
        override fun oledNext() { calls += "oled" }
        override fun playDemo() { calls += "demo" }
        override fun allowUsb() { calls += "usb" }
        override fun dashStyleChanged(style: String) { calls += "style $style" }
        override fun dismissReport() { calls += "report" }
        override fun statusTapped(demoChip: Boolean) { calls += if (demoChip) "stop demo" else "status" }
        override fun openTripSummary() { calls += "summary" }
    }

    private lateinit var a: Activity
    private lateinit var v: DriveView
    private val log = Log()
    private val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)

    @Before
    fun setUp() {
        a = Robolectric.buildActivity(Activity::class.java).setup().get()
        Ui.init(a)
        Ui.setFont(a, null)
        v = DriveView(a, log)
        v.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, W, H)
    }

    @After
    fun tearDown() = Hub.resetForTest()

    private fun show(s: Snapshot) { v.bind(s); draw() }

    private fun draw() { bmp.eraseColor(0); v.draw(Canvas(bmp)) }

    private fun copy(): Bitmap = bmp.copy(Bitmap.Config.ARGB_8888, false)

    private fun touch(x: Float, y: Float, toX: Float = x, toY: Float = y, ms: Long = 120) {
        val t = SystemClock.uptimeMillis()
        fun send(action: Int, at: Long, px: Float, py: Float) = MotionEvent.obtain(t, at, action, px, py, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        send(MotionEvent.ACTION_DOWN, t, x, y)
        if (toX != x || toY != y) send(MotionEvent.ACTION_MOVE, t + ms / 2, (x + toX) / 2, (y + toY) / 2)
        send(MotionEvent.ACTION_UP, t + ms, toX, toY)
        draw()
    }

    private fun swipeLeft() = touch(700f, 250f, 300f, 260f)

    @Test
    fun noSwipeWhileMoving() {
        show(MOVING)
        assertTrue(MOVING.isDriving)
        swipeLeft()
        assertEquals("telemetry", v.style)
        assertTrue(log.calls.isEmpty())
    }

    @Test
    fun swipeGoesThroughTheFavouritesOnlyAndBack() {
        show(STANDING)
        v.favourites = setOf("telemetry", "sport", "eco")
        swipeLeft()
        swipeLeft()
        swipeLeft()
        touch(300f, 250f, 700f, 260f)
        assertEquals(listOf("style sport", "style eco", "style telemetry", "style eco"), log.calls)
    }

    @Test
    fun swipeGoesThroughAllStylesWhenNoneIsChosen() {
        show(STANDING)
        repeat(DriveView.STYLES.size) { swipeLeft() }
        assertEquals(DriveView.STYLES.drop(1) + DriveView.STYLES[0], log.calls.map { it.removePrefix("style ") })
    }

    @Test
    fun aRestingHandOrAScrollIsNoSwipe() {
        show(STANDING)
        touch(700f, 250f, 300f, 260f, ms = 1_500)
        touch(700f, 100f, 500f, 450f)
        touch(700f, 250f, 620f, 250f)
        assertTrue(log.calls.isEmpty())
    }

    @Test
    fun theBarWorksInEveryStyle() {
        show(STANDING)
        for (s in DriveView.STYLES) {
            log.calls.clear()
            v.style = s
            draw()
            touch(80f, H - 40f)
            touch(W - 200f, H - 40f)
            // The very edge of the screen belongs to the button too
            touch(W - 60f, H - 2f)
            assertEquals(s, listOf("status", "summary", "oled"), log.calls)
        }
    }

    @Test
    fun aTapOnAMeterShowsItsLastMinuteForEightSeconds() {
        show(STANDING)
        val before = copy()
        touch(150f, 165f)
        val open = copy()
        assertTrue("nothing opened", !open.sameAs(before))
        // The next tap only closes it, wherever it lands
        touch(W - 200f, H - 40f)
        assertTrue("still open", bmp.sameAs(before))
        assertTrue(log.calls.isEmpty())
        touch(150f, 165f)
        assertTrue(bmp.sameAs(open))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(8_100))
        draw()
        assertTrue("did not close by itself", bmp.sameAs(before))
    }

    @Test
    fun aNewAlertClosesTheChart() {
        show(STANDING)
        touch(150f, 165f)
        assertNotEquals("the chart dims the screen", 0, bmp.getPixel(2, 2))
        assertEquals(1, HOT.app.banner!!.prio)
        show(HOT)
        assertEquals(0, bmp.getPixel(2, 2))
        // Opened again during the same alert, it stays
        touch(150f, 165f)
        show(HOT)
        assertNotEquals(0, bmp.getPixel(2, 2))
    }

    /** Every style draws every state; the last pixel row and column show that the full height is used. */
    @Test
    fun everyStyleDrawsEveryMoment() {
        for (s in listOf(MOVING, STANDING, HOT, DemoReplay.empty(), DemoReplay.lastDrive())) for (st in DriveView.STYLES) {
            v.style = st
            show(s)
        }
        for (st in DriveView.STYLES) {
            v.style = st
            show(MOVING)
            val pixels = IntArray(W)
            // Content starts at 14 dp and the bar ends at 14 dp from the bottom: no empty row at the top
            var used = 0
            for (y in intArrayOf(16, H - 20)) { bmp.getPixels(pixels, 0, W, 0, y, W, 1); if (pixels.toSet().size > 1) used++ }
            if (st != "calm") assertEquals(st, 2, used)
        }
    }

    /** On a 600 dp high screen the keypad shows all of itself: no scrolling to reach OK, keys of 64 dp or more. */
    @Test
    fun keypadFitsAndItsKeysAreBig() {
        var got: Double? = null
        Dialogs.keypad(a, "Litres added", null, 0.5, 60.0, "L", quick = listOf(10.0, 20.0, 30.0)) { got = it }
        val root = ShadowDialog.getLatestDialog().window!!.decorView
        val w = ShadowDialog.getLatestDialog().window!!.attributes.width
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        assertTrue("${root.measuredHeight} px high", root.measuredHeight <= 560)
        assertTrue(all(root) { it is ScrollView }.isEmpty())
        val buttons = all(root) { it is ActionButton && it.visibility == View.VISIBLE }.map { it as ActionButton }
        assertEquals(12 + 3 + 2, buttons.size)
        for (b in buttons) assertTrue("${b.contentDescription} ${b.width}×${b.height}", b.width >= 64 && b.height >= 64)
        fun press(name: String) = buttons.first { it.contentDescription == name }.onTap!!()
        press("7"); press("0")
        press("OK")
        assertEquals("70 L is over the limit", null, got)
        press("Delete last digit"); press("."); press("5"); press("OK")
        assertEquals(7.5, got!!, 0.0)
    }

    @Test
    fun everySettingsSectionOpensWithOneTapAndHasContent() {
        val ctl = Robolectric.buildActivity(MainActivity::class.java)
        Hub.engine(RuntimeEnvironment.getApplication()).prefs.setOnboarded(true)
        val m = ctl.setup().get()
        m.open(4)
        val s = all(m.window.decorView) { it is SettingsScreen }.single() as SettingsScreen
        val seen = HashSet<View>()
        for (i in SettingsScreen.SECTIONS.indices) {
            s.open(i)
            val pane = (all(s) { it is ScrollView }.single() as ScrollView).getChildAt(0) as ViewGroup
            assertTrue(SettingsScreen.SECTIONS[i], pane.childCount > 0)
            assertTrue(seen.add(pane))
        }
        assertNotEquals(0, seen.size)
        ctl.pause().stop().destroy()
    }

    private fun all(v: View, test: (View) -> Boolean): List<View> =
        (if (test(v)) listOf(v) else emptyList()) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it), test) } else emptyList()

    private companion object {
        const val W = 928
        const val H = 600
        val replay by lazy { DemoReplay(RuntimeEnvironment.getApplication()) }
        val MOVING by lazy { replay.at(31.0) }
        val STANDING by lazy { replay.at(268.0) }
        val HOT by lazy { replay.at(299.0) }
    }
}
