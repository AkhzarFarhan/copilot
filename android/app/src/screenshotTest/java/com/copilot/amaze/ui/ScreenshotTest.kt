package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.copilot.amaze.core.AlertPolicy
import com.copilot.amaze.core.AppSide
import com.copilot.amaze.core.BannerSlot
import com.copilot.amaze.core.CarState
import com.copilot.amaze.core.Counters
import com.copilot.amaze.core.Dtc
import com.copilot.amaze.core.FocusSelector
import com.copilot.amaze.core.GpsInfo
import com.copilot.amaze.core.LinkState
import com.copilot.amaze.core.Obd
import com.copilot.amaze.core.Parser
import com.copilot.amaze.core.ParserSink
import com.copilot.amaze.core.RoadAhead
import com.copilot.amaze.core.RoadMemory
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.Telemetry
import com.copilot.amaze.core.TripBook
import com.copilot.amaze.core.TripRow
import com.copilot.amaze.core.Voice
import com.copilot.amaze.core.long
import com.copilot.amaze.core.num
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.engine.Hub
import com.copilot.amaze.overlay.PillView
import com.copilot.amaze.ui.screens.SettingsScreen
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real activity and views to PNG files (build/screenshots) at the
 * head unit's size and a phone's landscape size, using data replayed from the
 * demo drive. Run with: ./gradlew :app:testDebugUnitTest -Pscreenshots --tests '*ScreenshotTest*'
 */
@Config(qualifiers = "w1024dp-h600dp-land-mdpi")
class ScreenshotTestHeadUnitDrive : ScreenshotBase("hu") {
    @Test
    fun drive() = render {
        moments()
        for (look in listOf("light", "slate", "amber")) {
            look(look)
            for (style in DriveView.STYLES) {
                engine.prefs.setDashStyle(style)
                shot("style_${look}_$style", CRUISE, 0)
            }
            engine.prefs.setDashStyle("telemetry")
            shot("alarm_${look}_telemetry", HOT, 0)
            zoom("zoom_${look}", 0.86f, 0.24f)
        }
    }
}

@Config(qualifiers = "w1024dp-h600dp-land-mdpi")
class ScreenshotTestHeadUnitScreens : ScreenshotBase("hu") {
    @Test
    fun screens() = render {
        screens()
        look("amber")
        shot("amber_trip", LATER, 1)
        shot("amber_health", LATER, 2)
        settings("amber_settings", SettingsScreen.DISPLAY)
        look("slate")
        shot("slate_trip", LATER, 1)
        shot("slate_health", LATER, 2)
        settings("slate_settings", SettingsScreen.DISPLAY)
        shot("slate_diag", LATER, 5)
        engine.prefs.putString("font", "b612")
        Ui.setFont(a, "b612")
        shot("slate_b612", CRUISE, 0)
        Ui.setFont(a, null)
    }
}

@Config(qualifiers = "w914dp-h411dp-land-420dpi")
class ScreenshotTestPhone : ScreenshotBase("phone") {
    @Test
    fun all() = render {
        for (style in DriveView.STYLES) {
            engine.prefs.setDashStyle(style)
            shot("style_light_$style", CRUISE, 0)
        }
        engine.prefs.setDashStyle("telemetry")
        shot("alarm_light_telemetry", HOT, 0)
        screens()
    }
}

/** Some 9 and 10 inch head units have 1280×720. */
@Config(qualifiers = "w1280dp-h720dp-land-mdpi")
class ScreenshotTestHeadUnit720 : ScreenshotBase("hu720") {
    @Test
    fun drive() = render {
        for (style in DriveView.STYLES) {
            engine.prefs.setDashStyle(style)
            shot("style_light_$style", CRUISE, 0)
        }
        engine.prefs.setDashStyle("telemetry")
        moments()
        shot("trip", LATER, 1)
        settings("settings", SettingsScreen.DISPLAY)
    }
}

/** Seconds into the demo drive. */
private const val CRUISE = 31.0
private const val HOT = 299.0
private const val LATER = 270.0

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
abstract class ScreenshotBase(private val tag: String) {
    private val dir = File(System.getProperty("screenshotDir") ?: "build/screenshots").apply { mkdirs() }

    fun render(body: Shots.() -> Unit) {
        assumeTrue(System.getProperty("screenshots") == "1")
        val app = RuntimeEnvironment.getApplication()
        Hub.resetForTest()
        val engine = Hub.engine(app)
        engine.prefs.setOnboarded(true)
        engine.prefs.setTheme("light")
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        Shots(tag, dir, engine, ctl.get(), DemoReplay(app)).body()
        engine.testSnapshot = null
        ctl.pause().stop().destroy()
    }
}

class Shots(private val tag: String, private val dir: File, val engine: Engine, val a: MainActivity, private val replay: DemoReplay) {

    fun look(name: String) {
        engine.prefs.setTheme(if (name == "light") "light" else "dark")
        engine.prefs.setNightLook(if (name == "amber") "amber" else "slate")
    }

    /** What Drive shows in the moments that matter, in the chosen style. */
    fun moments() {
        for ((name, t) in listOf("fuelcut" to 62.0, "climb" to 92.0, "descent" to 168.6, "imu_stale" to 187.0, "road_ahead" to 203.0,
            "elm_lost" to 223.0, "idle" to 268.0, "coolant_p1" to HOT)) shot("moment_$name", t, 0)
        for ((name, t) in listOf("climb" to 92.0, "road_ahead" to 203.0, "coolant_p1" to HOT)) {
            for (style in listOf("cockpit", "classic", "calm")) {
                engine.prefs.setDashStyle(style)
                shot("moment_${name}_$style", t, 0)
            }
        }
        engine.prefs.setDashStyle("telemetry")
        shot("moment_waiting", DemoReplay.empty(), 0)
        shot("moment_lastdrive", DemoReplay.lastDrive(), 0)
        shot("moment_demo", replay.at(CRUISE, demo = true), 0)
    }

    fun screens() {
        shot("trip", LATER, 1)
        dialog("trip_report") { row("km/L").performClick() }
        shot("trip_lastdrive", DemoReplay.lastDrive(), 1)
        shot("health", LATER, 2)
        shot("tools", LATER, 3)
        SettingsScreen.SECTIONS.forEachIndexed { i, n -> settings("settings_${n.lowercase()}", i) }
        settings("settings_display", SettingsScreen.DISPLAY)
        scrollTo("Dashboard"); capture("settings_display2")
        scrollTo("Floating pill"); capture("settings_display3")
        settings("settings_sounds", SettingsScreen.SOUNDS)
        scrollTo("Speed volume"); capture("settings_sounds2")
        dialog("voice_lines") { com.copilot.amaze.ui.widgets.Dialogs.voiceLines(a, engine.player.clips, {}) { _, _ -> } }
        settings("settings_car", SettingsScreen.CAR)
        dialog("keypad") { row("Fuel price").performClick() }
        dialog("keypad_quick") { com.copilot.amaze.ui.widgets.Dialogs.keypad(a, "Litres added", null, 0.5, 60.0, "L", quick = listOf(10.0, 20.0, 30.0)) {} }
        dialog("summary") { a.openTripSummary() }
        shot("diag", LATER, 5)
        a.reopenOnboarding(); idle(); capture("setup")
        pills()
    }

    fun shot(name: String, at: Double, screen: Int) {
        val trail = ArrayList<Snapshot>()
        val s = if (screen == 0) replay.at(at) { trail += it } else replay.at(at)
        shot(name, s, screen, trail)
    }

    fun shot(name: String, s: Snapshot, screen: Int, trail: List<Snapshot> = emptyList()) {
        engine.testSnapshot = trail.firstOrNull() ?: s
        a.open(screen)
        engine.testSnapshot = s
        idle()
        // The last minute before this moment, so that the lines and bands have something to show
        drive()?.let { d -> for (x in trail) d.bind(x); d.bind(s) }
        capture(name)
    }

    fun settings(name: String, section: Int) {
        engine.testSnapshot = replay.at(LATER)
        SettingsScreen.section = section
        a.open(4)
        idle()
        capture(name)
    }

    /** Taps the reading at ([x], [y]) of the screen that is showing (fractions of the Drive view). */
    fun zoom(name: String, x: Float, y: Float) {
        val d = drive() ?: return
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 10, action, d.width * x, d.height * y, 0)
            d.dispatchTouchEvent(e)
            e.recycle()
        }
        capture(name)
    }

    private fun dialog(name: String, open: () -> Unit) {
        open()
        idle()
        val d = ShadowDialog.getLatestDialog() ?: return
        val dm = a.resources.displayMetrics
        val bmp = picture(a.window.decorView)
        val c = Canvas(bmp)
        c.drawColor(0x73000000)
        val v = d.window!!.decorView
        val lp = d.window!!.attributes
        val w = if (lp.width > 0) View.MeasureSpec.makeMeasureSpec(lp.width, View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.AT_MOST)
        v.measure(w, View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        c.translate((dm.widthPixels - v.width) / 2f, (dm.heightPixels - v.height) / 2f)
        v.draw(c)
        save(bmp, name)
        d.dismiss()
        idle()
    }

    private fun pills() {
        fun with(s: Snapshot, side: (com.copilot.amaze.core.AppSide) -> com.copilot.amaze.core.AppSide) = s.copy(app = side(s.app))
        val cruise = replay.at(CRUISE)
        for ((name, s) in listOf("cruise" to cruise, "p1" to replay.at(HOT), "nodata" to DemoReplay.empty(), "road" to replay.at(203.0),
            "muted" to with(cruise) { it.copy(muteLeftMs = 250_000) },
            "shiftup" to cruise.copy(t = cruise.t!!.copy(gear = 3, shift = "UP", recGear = 4)),
            "shiftdown" to cruise.copy(t = cruise.t!!.copy(gear = 5, shift = "DOWN", recGear = 4)), "saved" to cruise)) {
            val v = PillView(a)
            if (name == "saved") v.say("Breaker saved", s.now)
            v.bind(s)
            v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            save(bmp, "pill_$name")
        }
        for (muted in listOf(false, true)) {
            val v = com.copilot.amaze.overlay.StripView(a, muted) {}
            v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            save(Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }, if (muted) "strip_muted" else "strip")
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun find(v: View, test: (View) -> Boolean): View? = when {
        test(v) -> v
        v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it), test) }
        else -> null
    }

    private fun drive(): DriveView? = find(a.window.decorView) { it is DriveView } as DriveView?

    /** The first tappable row that holds a text with [part]. */
    private fun row(part: String): View {
        var v: View = find(a.window.decorView) { it is TextView && it.isShown && it.text.contains(part) && clickableParent(it) != null }!!
        v = clickableParent(v)!!
        return v
    }

    private fun clickableParent(v: View): View? {
        var p: View? = v
        while (p != null && !p.hasOnClickListeners()) p = p.parent as? View
        return p
    }

    /** Scrolls the screen so the first text view showing [text] is at the top. */
    private fun scrollTo(text: String) {
        val target = find(a.window.decorView) { it is TextView && it.text.toString() == text && it.isShown } ?: return
        var y = 0
        var v: View = target
        while (v.parent is View && v.parent !is ScrollView) { y += v.top; v = v.parent as View }
        (v.parent as? ScrollView)?.scrollTo(0, y + v.top - 8)
    }

    private fun picture(v: View): Bitmap {
        val dm = v.resources.displayMetrics
        v.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, dm.widthPixels, dm.heightPixels)
        return Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }

    private fun capture(name: String) = save(picture(a.window.decorView), name)

    private fun save(bmp: Bitmap, name: String) =
        FileOutputStream(File(dir, "${tag}_$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** Replays the demo drive through the core logic, like the engine does, up to a moment. */
class DemoReplay(ctx: Context) {
    private val lines = ctx.assets.open("demo_drive.jsonl").bufferedReader().readLines()
    private val road = ctx.assets.open("demo_road.csv").bufferedReader().readText()
    private val dtc = Dtc.parse(ctx.assets.open("dtc_en.json").bufferedReader().readText())

    /** The state [seconds] into the drive; [trail] gets every half second of the minute before. */
    fun at(seconds: Double, demo: Boolean = false, trail: ((Snapshot) -> Unit)? = null): Snapshot {
        val state = CarState()
        val focus = FocusSelector()
        val banner = BannerSlot()
        val history = ArrayList<TripRow>()
        val book = TripBook { history += it }
        val mem = RoadMemory().apply { loadCsv(road) }
        var now = 0L
        var gps: GpsInfo? = null
        var ahead: RoadAhead? = null
        var warnPoint: RoadMemory.Point? = null
        val wall0 = 1_765_600_000_000L
        val sink = object : ParserSink {
            override fun onTelemetry(t: Telemetry) =
                book.onTelemetry(t, now, wall0 + now, "d", state.price(), state.obd(Obd.ECT, now), state.obd(Obd.RPM, now))

            override fun onEvent(e: com.copilot.amaze.core.AlertEvent) {
                book.onEvent(e)
                if (e.id in FocusSelector.OVERHEAT_EVENTS) focus.noteOverheatEvent(now)
                val text = AlertPolicy.text(e, dtc::phrase)
                val d = AlertPolicy.decide(e, Voice.DRIVING, text)
                if (d.banner && text != null) banner.offer(e.prio, text, e.id, now)
            }

            override fun onBootInfo(b: com.copilot.amaze.core.BootInfo, again: Boolean) = book.onBootInfo(b.boots, b.tripRestored, again)
        }
        val parser = Parser(state, sink)
        val end = 1_200 + (seconds * 1000).toLong()
        var nextTick = 0L
        for (line in lines) {
            val t = Regex("\"t\":(\\d+)").find(line)?.groupValues?.get(1)?.toLong() ?: continue
            if (t > end) break
            now = t
            while (nextTick <= now) {
                val te = state.telemetry(nextTick)
                focus.update(nextTick, state.obd(Obd.ECT, nextTick), te?.grade, te?.brakeIdx, te?.spd, state.obd(Obd.RPM, nextTick), false)
                if (trail != null && nextTick > end - 60_000 && nextTick % 600 == 0L) {
                    trail(state.snapshot(nextTick, AppSide(link = LinkState.OPEN, trip = book.view(nextTick, "d", state.price()))))
                }
                nextTick += 200
            }
            if (line.contains("\"k\":\"G\"")) {
                val o = JSONObject(line)
                val lat = o.num("lat")!!
                val lon = o.num("lon")!!
                val brg = o.num("brg")
                gps = GpsInfo(o.num("gspd"), brg, o.num("acc"), 300)
                val w = mem.onFix(lat, lon, brg, o.num("gspd"), now, wall0 + now)
                if (w != null) {
                    warnPoint = w.point
                    ahead = RoadAhead(w.distanceM, w.point.type, w.point.scrape)
                    focus.noteRoadAhead(now)
                    banner.offer(2, "Speed breaker ahead", "ROAD_AHEAD", now)
                } else if (warnPoint != null && brg != null) {
                    val along = mem.alongTo(warnPoint!!, lat, lon, brg)
                    if (along < 0) { warnPoint = null; ahead = null; focus.clearRoadAhead() } else ahead = ahead?.copy(distanceM = along)
                }
                continue
            }
            parser.handle(line, now, wall0 + now)
        }
        val mode = focus.update(now, state.obd(Obd.ECT, now), state.telemetry(now)?.grade, state.telemetry(now)?.brakeIdx,
            state.telemetry(now)?.spd, state.obd(Obd.RPM, now), false)
        history += TripRow(wall0 - 86_400_000, 1_860.0, 14.2, 0.98, 103.0, 300.0, 12.0, 40.0, 92.0, 0, 1, 2)
        history += TripRow(wall0 - 2 * 86_400_000, 2_400.0, 22.8, 1.41, 148.0, 420.0, 18.0, 55.0, 94.0, 1, 0, 1)
        return state.snapshot(now, AppSide(
            demo = demo, link = LinkState.OPEN, linkText = "ESP32 connected", recording = true,
            focus = mode, roadAhead = if (mode == com.copilot.amaze.core.FocusMode.ROAD_AHEAD) ahead else null,
            steepestClimb = focus.steepestClimb, trip = book.view(now, "d", state.price()),
            banner = banner.active(now), gps = gps,
            counters = Counters(linesPerSec = mapOf("O" to 7, "T" to 5, "D" to 1), parseErrors = 0, heartbeats = 42, lastRoundTripMs = 38),
            tripHistory = history.sortedByDescending { it.startWallMs },
            roadCounts = mapOf("BREAKER" to 12, "POTHOLE" to 3, "BUMP" to 5),
            audioReady = true, ttsReady = true
        ))
    }

    companion object {
        fun empty(): Snapshot = CarState().snapshot(10_000, AppSide(link = LinkState.NO_DEVICE, linkText = "ESP32 not plugged in"))

        /** Head unit back on after the engine was switched off: the last drive, no live data. */
        fun lastDrive(): Snapshot {
            val row = TripRow(System.currentTimeMillis() - 40 * 60_000L, 28 * 60.0, 12.4, 0.78, 81.5, 240.0, 18.0, 42.0, 96.0,
                0, 1, 2, harshBrake = 1, idleLitres = 0.05, smooth = 82)
            return CarState().snapshot(10_000, AppSide(link = LinkState.OPEN, linkText = "ESP32 connected",
                lastDrive = row, report = com.copilot.amaze.core.TripGrade.report(row, true, emptyList())))
        }

        @Suppress("unused")
        private fun JSONObject.t() = long("t")
    }
}
