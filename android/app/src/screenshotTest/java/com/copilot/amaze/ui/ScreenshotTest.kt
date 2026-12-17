package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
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
import com.copilot.amaze.engine.Hub
import com.copilot.amaze.overlay.PillView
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
import java.io.File
import java.io.FileOutputStream

/**
 * Renders the real activity and views to PNG files (build/screenshots) at the
 * head unit's size and a phone's landscape size, using data replayed from the
 * demo drive. Run with: ./gradlew :app:testDebugUnitTest -Pscreenshots --tests '*ScreenshotTest*'
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreenshotTest {

    private val dir = File(System.getProperty("screenshotDir") ?: "build/screenshots").apply { mkdirs() }

    @Test
    @Config(qualifiers = "w1024dp-h600dp-land-mdpi")
    fun headUnit() = renderAll("hu")

    @Test
    @Config(qualifiers = "w914dp-h411dp-land-420dpi")
    fun phone() = renderAll("phone")

    @Test
    @Config(qualifiers = "w1280dp-h720dp-land-mdpi")
    fun headUnit720() = renderAll("hu720", driveOnly = true)

    private fun renderAll(tag: String, driveOnly: Boolean = false) {
        assumeTrue(System.getProperty("screenshots") == "1")
        val app = RuntimeEnvironment.getApplication()
        Hub.resetForTest()
        val engine = Hub.engine(app)
        engine.prefs.setOnboarded(true)
        engine.prefs.setTheme("light")
        val ctl = Robolectric.buildActivity(MainActivity::class.java).setup()
        val a = ctl.get()
        val replay = DemoReplay(app)

        fun shot(name: String, s: Snapshot, screen: Int) {
            engine.testSnapshot = s
            a.open(screen)
            idle()
            capture(a.window.decorView, "${tag}_$name")
        }

        shot("01_drive_cruise", replay.at(31.0), 0)
        shot("02_drive_fuelcut", replay.at(62.0), 0)
        shot("03_drive_climb", replay.at(92.0), 0)
        shot("04_drive_descent", replay.at(168.6), 0)
        shot("05_drive_road_ahead", replay.at(203.0), 0)
        shot("06_drive_imu_stale", replay.at(187.0), 0)
        shot("07_drive_elm_lost", replay.at(223.0), 0)
        shot("08_drive_idle", replay.at(268.0), 0)
        shot("09_drive_coolant_p1", replay.at(299.0), 0)
        shot("10_drive_waiting", DemoReplay.empty(), 0)
        if (!driveOnly) {
            val later = replay.at(270.0)
            shot("11_trip", later, 1)
            shot("12_health", later, 2)
            shot("13_tools", later, 3)
            shot("14_settings", later, 4)
            scrollTo(a.window.decorView, "Display"); idle(); capture(a.window.decorView, "${tag}_14b_settings_display")
            shot("15_diag", later, 5)
            a.reopenOnboarding(); idle(); capture(a.window.decorView, "${tag}_16_setup")
            engine.prefs.setTheme("dark")
            shot("17_drive_night", replay.at(31.0), 0)
            shot("18_health_night", later, 2)
            shot("19_drive_coolant_night", replay.at(299.0), 0)
            shot("20_drive_telemetry_night_lastdrive", DemoReplay.lastDrive(), 0)
            engine.prefs.setTheme("light")
            shot("21_trip_lastdrive", DemoReplay.lastDrive(), 1)
            engine.prefs.setDashStyle("cockpit")
            shot("22_drive_cockpit", replay.at(31.0), 0)
            engine.prefs.setDashStyle("telemetry")
            pills(app, replay)
        }
        engine.testSnapshot = null
        ctl.pause().stop().destroy()
    }

    private fun pills(ctx: Context, replay: DemoReplay) {
        for ((name, s) in listOf("cruise" to replay.at(31.0), "p1" to replay.at(299.0), "nodata" to DemoReplay.empty())) {
            val v = PillView(ctx)
            v.bind(s)
            v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            capture(v, "pill_$name")
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Scrolls the screen so the first text view showing [text] is at the top. */
    private fun scrollTo(root: View, text: String) {
        fun find(v: View): View? = when {
            v is android.widget.TextView && v.text.toString() == text && v.isShown -> v
            v is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        val target = find(root) ?: return
        var y = 0
        var v: View = target
        while (v.parent is View && v.parent !is android.widget.ScrollView) { y += v.top; v = v.parent as View }
        (v.parent as? android.widget.ScrollView)?.scrollTo(0, y + v.top - 8)
    }

    private fun capture(v: View, name: String) {
        val dm = v.resources.displayMetrics
        val w = if (v.width > 0 && v.parent != null && v.rootView !== v) v.width else if (v is PillView) v.measuredWidth else dm.widthPixels
        val h = if (v is PillView) v.measuredHeight else dm.heightPixels
        if (v !is PillView) {
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

/** Replays the demo drive through the core logic, like the engine does, up to a moment. */
class DemoReplay(ctx: Context) {
    private val lines = ctx.assets.open("demo_drive.jsonl").bufferedReader().readLines()
    private val road = ctx.assets.open("demo_road.csv").bufferedReader().readText()
    private val dtc = Dtc.parse(ctx.assets.open("dtc_en.json").bufferedReader().readText())

    fun at(seconds: Double): Snapshot {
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
            demo = false, link = LinkState.OPEN, linkText = "ESP32 connected", recording = true,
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
