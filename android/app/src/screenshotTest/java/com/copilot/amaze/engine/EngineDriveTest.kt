package com.copilot.amaze.engine

import android.content.ComponentName
import android.content.IntentFilter
import android.location.Location
import android.os.HandlerThread
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import com.copilot.amaze.audio.AlertPlayer
import com.copilot.amaze.audio.SpeechStarter
import com.copilot.amaze.core.SelfCheck
import com.copilot.amaze.core.TimeSource
import com.copilot.amaze.core.TripRow
import com.copilot.amaze.core.num
import com.copilot.amaze.core.long
import org.json.JSONObject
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
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTextToSpeech
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * The whole engine on the head unit's Android version: lines go in where the USB driver hands them
 * over, and what counts is what it saves, shows and says. The clock of this head unit always starts
 * in 1970, like one whose battery was disconnected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], instrumentedPackages = ["com.copilot.amaze"])        // so the app sees this test's clock everywhere
class EngineDriveTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val drive = File("src/main/assets/demo_drive.jsonl").readLines().filter { it.startsWith("{") }
    private val real0 = 1_798_365_600_000L - 1_000_000

    @Before fun setUp() {
        assumeTrue(System.getProperty("screenshots") == "1")
        Hub.resetForTest()
        Engine.testUpdateUrl = "http://127.0.0.1:1/none"
        ShadowSystemClock.advanceBy(Duration.ofSeconds(100))
    }

    @After fun tearDown() {
        Engine.testUpdateUrl = null
        Hub.resetForTest()
    }

    private fun looper(owner: Any, field: String) =
        shadowOf((owner.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(owner) as HandlerThread).looper)

    private fun Engine.settle() {
        repeat(2) {
            looper(this, "thread").idle()
            looper(player, "thread").idle()
        }
    }

    private fun Engine.pass(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(left, 1_000)
            ShadowSystemClock.advanceBy(Duration.ofMillis(step))
            left -= step
            settle()
        }
    }

    /** Waits for the threads that this test's clock doesn't drive: the disk and the network. */
    private fun eventually(what: String, seen: () -> Any? = { null }, check: () -> Boolean) {
        repeat(100) { if (check()) return; Thread.sleep(50) }
        throw AssertionError("never happened: $what; last seen: ${seen()}")
    }

    /** The trips on the disk once the last save is done, newest first. */
    private fun saved(dir: File, what: String, check: (List<TripRow>) -> Boolean): List<TripRow> {
        eventually(what, { Store(dir).trips() }) { check(Store(dir).trips()) }
        return Store(dir).trips()
    }

    private val lat = ArrayList<String>()

    /** The key at ACC, one drive, and the key off. GPS wakes up [gpsAfterMs] into it. */
    private fun Engine.drive(boots: Int, gpsAfterMs: Long? = 0, change: (JSONObject) -> JSONObject? = { it }) {
        linkListener.onOpened()
        val start = SystemClock.elapsedRealtime()
        for (line in drive) {
            val o = JSONObject(line)
            val t = o.long("t") ?: continue
            val wait = start + t - SystemClock.elapsedRealtime()
            if (wait > 0) {
                looper(this, "thread").idle()                // the engine works on each line as it comes
                ShadowSystemClock.advanceBy(Duration.ofMillis(wait))
            }
            if (o.optString("k") == "G") {
                if (gpsAfterMs == null || t < gpsAfterMs) continue
                lat += "%.3f".format(java.util.Locale.US, o.getDouble("lat"))
                onLocation(Location("gps").apply {
                    latitude = o.getDouble("lat"); longitude = o.getDouble("lon")
                    accuracy = (o.num("acc") ?: 5.0).toFloat(); speed = ((o.num("gspd") ?: 0.0) / 3.6).toFloat()
                    time = real0 + SystemClock.elapsedRealtime(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                })
                continue
            }
            if (o.optString("type") == "BOOT") o.put("boots", boots)
            val b = ((change(o) ?: continue).toString() + "\n").toByteArray()
            linkListener.onBytes(b, b.size)
        }
        settle()
        linkListener.onClosed()
        settle()
    }

    @Test fun aHeadUnitWithADeadClockStillKeepsItsDrivesInOrder() {
        val dir = File(app.filesDir, "copilot")
        val first = Hub.engine(app)
        first.settle()
        assertEquals(1970, 1970 + (first.clock.read().wall / 31_557_600_000L).toInt())
        assertFalse(first.clock.read().known)
        val from1 = SystemClock.elapsedRealtime()
        first.drive(boots = 1, gpsAfterMs = 60_000)
        val row = saved(dir, "the whole drive is on the disk") { it.size == 1 && it[0].durationS > 280 }.single()
        assertEquals(TimeSource.GPS, row.clock)
        assertTrue("started at ${row.startWallMs - real0 - from1}", abs(row.startWallMs - (real0 + from1)) < 30_000)
        assertTrue("lasted ${row.durationS}", row.durationS in 280.0..330.0)
        assertNotNull(row.tid)
        assertNull("GPS came a minute late, so nobody knows where it began", row.from)
        assertNotNull(row.to)
        assertTrue(first.clockWrong)
        assertTrue(first.clock.describe(), first.clock.describe().startsWith("GPS · head unit "))
        assertTrue(first.console.entries().any { it.code == "clock_wrong" })

        // Two hours parked, the head unit starts from nothing: its clock is unset again and there is no GPS.
        first.pass(1_000)
        ShadowSystemClock.advanceBy(Duration.ofHours(2))
        Hub.resetForTest()
        val second = Hub.engine(app)
        second.settle()
        assertEquals(row.key, second.snapshot().app.tripHistory.single().key)
        assertFalse(second.clock.read().known)
        val from2 = SystemClock.elapsedRealtime()
        second.linkListener.onOpened()
        val boot = "{\"k\":\"D\",\"type\":\"BOOT\",\"t\":900,\"fw\":\"copilot-1.2\",\"boots\":2,\"rst_name\":\"POWERON\"}\n".toByteArray()
        second.linkListener.onBytes(boot, boot.size)
        second.settle()
        assertEquals("the last drive's card at key-on", row.key, second.snapshot().app.report?.row?.key)
        assertEquals("spoken once", row.key, second.prefs.getString("spoken_drive"))

        second.drive(boots = 2, gpsAfterMs = 5_000)
        val rows = saved(dir, "both drives are on the disk") { it.size == 2 && it[0].durationS > 280 }
        assertEquals(row, rows[1])
        assertEquals(TimeSource.GPS, rows[0].clock)
        assertTrue("started at ${rows[0].startWallMs - (real0 + from2)}", rows[0].startWallMs - (real0 + from2) in 0..30_000)
        assertTrue(rows[0].key != row.key)
        assertNotNull(rows[0].from)

        // Nothing that leaves the head unit says where the car was.
        val report = second.fullReport(5_000) + second.store.tripsExport() + second.fullLogText()
        assertTrue(report.contains("== What has never worked =="))
        for (l in lat.toSet()) assertFalse("a position in the report: $l", report.contains(l))
    }

    /** What firmware 1.2 sends when the throttle never reads under 13 %. */
    private fun restsAt13(o: JSONObject): JSONObject? {
        when (o.optString("k")) {
            "O" -> o.num("thr")?.let { o.put("thr", 13 + it * 0.87) }
            "T" -> o.put("cut", false).put("brake_idx", 0)
            "E" -> if (o.optString("event").startsWith("BRAKE_HOT")) return null
            "S" -> o.remove("idle")
        }
        return o
    }

    @Test fun theBlindAlertsAreKnownAfterAFewDrivesAndARestart() {
        val e = Hub.engine(app)
        repeat(5) { e.drive(boots = it + 1, change = ::restsAt13); e.pass(2_000) }
        Hub.resetForTest()
        val again = Hub.engine(app)
        eventually("the list is loaded") { again.settle(); again.selfCheck().silent.isNotEmpty() }
        val r = again.selfCheck()
        assertEquals(setOf("brake_heat", "rollback", "lower_gear", "cut", "idle_trim", "speech"), r.silent.map { it.id }.toSet())
        assertEquals(13.0, r.rest!!.typical, 0.5)
        assertEquals(SelfCheck.State.WORKED, r.items.first { it.id == "clutch_heat" }.state)
    }

    private fun voice(name: String) = shadowOf(app.packageManager).run {
        val c = ComponentName(name, "$name.Service")
        addServiceIfNotPresent(c)
        addIntentFilterForService(c, IntentFilter(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).apply { addCategory("android.intent.category.DEFAULT") })
    }

    private fun answer(status: Int) =
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(status)

    @Test fun aSilentDefaultVoiceIsReplacedByGoogles() {
        voice(SpeechStarter.GOOGLE)
        ShadowTextToSpeech.addLanguageAvailability(java.util.Locale("en", "IN"))
        val e = Hub.engine(app)
        e.settle()
        val silent = ShadowTextToSpeech.getLastTextToSpeechInstance()
        assertNull(e.player.speaks)
        e.pass(4_000)
        assertTrue("still waiting", ShadowTextToSpeech.getLastTextToSpeechInstance() === silent)
        e.pass(2_000)
        assertTrue("another one is asked", ShadowTextToSpeech.getLastTextToSpeechInstance() !== silent)
        answer(TextToSpeech.SUCCESS)
        e.settle()
        assertEquals(true, e.player.speaks)
        assertEquals(SpeechStarter.GOOGLE, e.player.voiceText)
        assertTrue(shadowOf(silent).isShutdown)

        e.testVoice()
        e.pass(5_000)
        assertEquals("Co-Pilot voice test", shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
        assertTrue(e.console.entries().none { it.code == "speech_off" })
    }

    @Test fun withoutAVoiceTheAppSaysSoAndAsksAgainAtTheNextKeyOn() {
        val e = Hub.engine(app)
        e.settle()
        answer(TextToSpeech.ERROR)
        e.pass(2_000)
        assertEquals(false, e.player.speaks)
        assertEquals("no speech engine is installed", e.player.voiceText)
        assertEquals("no speech engine is installed", e.console.entries().single { it.code == "speech_off" }.detail)

        voice("com.github.olga_yakovleva.rhvoice.android")           // installed meanwhile
        ShadowTextToSpeech.addLanguageAvailability(java.util.Locale.US)
        e.onKeyOn()
        e.settle()
        answer(TextToSpeech.ERROR)                                   // still not Android's default
        e.settle()
        answer(TextToSpeech.SUCCESS)
        e.pass(2_000)
        assertEquals(true, e.player.speaks)
        assertEquals("com.github.olga_yakovleva.rhvoice.android", e.player.voiceText)
        assertEquals(1, e.console.entries().count { it.code == "speech_on" })
    }

    @Test fun anUpdateIsFoundWhenTheInternetComesUpLateAndAtTheNextKeyOn() {
        val asked = CopyOnWriteArrayList<Long>()
        fun idle() = Thread.getAllStackTraces().keys.none { it.name == "copilot-ota-check" }
        var online = false
        var version = 1
        val web = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!web.isClosed) runCatching {
                web.accept().use { c ->
                    val r = c.getInputStream().bufferedReader()
                    while (!r.readLine().isNullOrEmpty()) Unit
                    asked += SystemClock.elapsedRealtime()
                    val body = """{"tag_name":"v1.0.$version","assets":[{"name":"copilot-1.0.$version.apk","browser_download_url":"http://127.0.0.1/x.apk","size":9000000}]}"""
                    c.getOutputStream().write("HTTP/1.1 ${if (online) "200 OK" else "503 Busy"}\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
            }
        }
        try {
            Engine.testUpdateUrl = "http://127.0.0.1:${web.localPort}/latest"
            val e = Hub.engine(app)
            e.pass(14_000)
            assertEquals(0, asked.size)
            e.pass(3_000)
            eventually("asked after the start") { asked.size == 1 && idle() }
            online = true
            e.pass(9 * 60_000)
            assertEquals("not again at once", 1, asked.size)
            e.pass(2 * 60_000)
            eventually("asked again after 10 minutes") { asked.size == 2 && idle() }
            eventually("up to date") { e.updater.state.summary().startsWith("up to date") }
            e.onKeyOn()
            e.pass(60 * 60_000)
            assertEquals("an answer is good for 6 hours", 2, asked.size)

            version = 99_999
            ShadowSystemClock.advanceBy(Duration.ofHours(10))        // the head unit sleeps, the key is off
            e.onKeyOn()
            e.pass(17_000)
            eventually("asked at key-on") { asked.size == 3 && idle() }
            assertTrue(e.updater.hasUpdate)
            e.pass(5_000)
            assertNull("nobody is looking", e.snapshot().app.banner)
            e.dashboardVisible = true
            e.pass(1_500)
            assertEquals("App update 1.0.99999 is here: Settings, App", e.snapshot().app.banner?.text)
            e.pass(30_000)
            assertNull("shown once", e.snapshot().app.banner)
        } finally {
            web.close()
        }
    }
}
