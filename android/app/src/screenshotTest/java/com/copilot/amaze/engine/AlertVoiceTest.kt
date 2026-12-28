package com.copilot.amaze.engine

import android.content.Context
import android.location.Location
import android.media.AudioManager
import android.os.HandlerThread
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import com.copilot.amaze.core.VoiceLines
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
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.time.Duration

/** From an event of the ESP32 to the sound file that is played, on a head unit without text-to-speech. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], instrumentedPackages = ["com.copilot.amaze"])
class AlertVoiceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val am get() = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    /** What was started, as the key of the built-in sentence or the path of a file. */
    private val played = ArrayList<String>()
    private val sounds = HashMap<DataSource, String>()

    @Before fun setUp() {
        assumeTrue(System.getProperty("screenshots") == "1")
        Hub.resetForTest()
        Engine.testUpdateUrl = "http://127.0.0.1:1/none"
        ShadowSystemClock.advanceBy(Duration.ofSeconds(100))
        // A sound is known by its bytes at that place of the opened file
        DataSource.setFileDescriptorTransform { fd, offset ->
            val b = java.nio.ByteBuffer.allocate(4_000)
            java.io.FileInputStream(fd).channel.read(b, offset)
            "${b.array().contentHashCode()}"
        }
        for (l in VoiceLines.ALL) app.assets.openFd("voice/${l.key}.ogg").use {
            sounds[DataSource.toDataSource(it.fileDescriptor, it.startOffset, it.length)] = l.key
        }
        assertEquals(VoiceLines.ALL.size, sounds.size)
        ShadowMediaPlayer.setMediaInfoProvider { ds ->
            played += sounds.entries.firstOrNull { it.key == ds }?.value ?: ds.toString()
            ShadowMediaPlayer.MediaInfo(1_000, 0)
        }
    }

    @After fun tearDown() {
        Engine.testUpdateUrl = null
        ShadowMediaPlayer.resetStaticState()
        DataSource.reset()
        Hub.resetForTest()
    }

    private fun looper(owner: Any, field: String) =
        shadowOf((owner.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(owner) as HandlerThread).looper)

    private fun Engine.settle() = repeat(3) { looper(this, "thread").idle(); looper(player, "thread").idle() }

    private fun Engine.pass(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(left, 500)
            ShadowSystemClock.advanceBy(Duration.ofMillis(step))
            left -= step
            settle()
        }
    }

    /** An engine whose text-to-speech never works. */
    private fun silentUnit() = Hub.engine(app).apply {
        settle()
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(TextToSpeech.ERROR)
        pass(2_000)
        assertEquals(false, player.speaks)
        prefs.setVoice(com.copilot.amaze.core.Voice.ALL)
        linkListener.onOpened()
        settle()
        played.clear()
    }

    private fun Engine.line(o: JSONObject) {
        val b = "$o\n".toByteArray()
        linkListener.onBytes(b, b.size)
        settle()
    }

    private fun Engine.event(id: String, prio: Int, msg: String?, extra: JSONObject.() -> Unit = {}) =
        line(JSONObject().put("k", "E").put("event", id).put("t", SystemClock.elapsedRealtime()).put("prio", prio)
            .put("msg", msg).put("chime", "soft_bell").put("audio", true).apply(extra))

    private fun Engine.telemetry(spd: Double) =
        line(JSONObject().put("k", "T").put("t", SystemClock.elapsedRealtime()).put("spd", spd).put("bt", true).put("obd", true))

    private fun Engine.gps(lat: Double, kmh: Double) {
        onLocation(Location("gps").apply {
            latitude = lat; longitude = 77.5946; accuracy = 5f; speed = (kmh / 3.6).toFloat(); bearing = 0f
            time = 1_798_365_600_000L + SystemClock.elapsedRealtime(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        settle()
    }

    private val critical = setOf("HILL_ROLLBACK", "HANDBRAKE_DRIVING", "COOLANT_OVERHEAT", "FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY", "BRAKE_HOT_80")

    @Test fun everyFixedSentencePlaysItsOwnFileWithoutTextToSpeech() {
        val e = silentUnit()
        assertEquals("the warnings are spoken all the same", true, e.player.warns)
        for (l in VoiceLines.ALL.filter { it.key != VoiceLines.TEST && it.event != "ROAD_AHEAD" }) {
            played.clear()
            e.event(l.event, if (l.event in critical) 1 else 2, l.text)
            e.pass(3_000)
            assertEquals(l.text, listOf(l.key), played.distinct())
            assertFalse("${l.key} has ended", e.player.busy)
            e.pass(11 * 60_000)                                   // out of the limit's ten minutes
        }
        for (key in listOf("speed_breaker_ahead", "pothole_ahead", "scraper_ahead")) {
            played.clear()
            e.player.playLine(key)
            e.pass(3_000)
            assertEquals(listOf(key), played.distinct())
        }
        assertNull("nothing went to text-to-speech", shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).lastSpokenText)
    }

    @Test fun newCodesFallBackToTheirFixedSentence() {
        val e = silentUnit()
        e.event("DTC_PENDING", 3, "New pending engine code. Check the dashboard for details.") { put("codes", org.json.JSONArray().put("P0302")) }
        e.pass(3_000)
        assertEquals(listOf(VoiceLines.NEW_CODE), played.distinct())
        assertTrue("the banner names the code", e.snapshot().app.banner == null || "P0302" in e.snapshot().app.banner!!.text)
    }

    @Test fun theOwnersFileComesFirstAndABrokenOneIsSkipped() {
        val mine = File(app.filesDir, "voice/rolling_back").apply { parentFile!!.mkdirs(); writeText("my voice") }
        val broken = File(app.filesDir, "voice/handbrake_on").apply { writeText("no sound at all") }
        ShadowMediaPlayer.addException(DataSource.toDataSource(broken.absolutePath), java.io.IOException("unknown format"))
        sounds[DataSource.toDataSource(mine.absolutePath)] = "mine"
        val e = silentUnit()
        assertEquals(setOf("rolling_back", "handbrake_on"), e.player.clips.own)
        e.event("HILL_ROLLBACK", 1, "Rolling back!")
        e.pass(3_000)
        assertEquals(listOf("mine"), played.distinct())
        played.clear()
        e.event("HANDBRAKE_DRIVING", 1, "Handbrake is engaged!")
        e.pass(3_000)
        assertEquals("handbrake_on", played.last())
    }

    @Test fun aSafetyAlertCutsATipShortAndIsHeard() {
        val e = silentUnit()
        e.event("AC_WEAK", 3, "AC is not cooling well. Check the refrigerant gas and cabin filter.")
        assertTrue(e.player.busy)
        e.event("HILL_ROLLBACK", 1, "Rolling back!")
        assertEquals("rolling_back", played.last())
        e.pass(5_000)
        assertFalse(e.player.busy)
        assertEquals("the tip isn't taken up again", "rolling_back", played.last())
    }

    @Test fun atMostThreeTipsAreSpokenAndMuteLeavesSafetyAlone() {
        val e = silentUnit()
        val tips = listOf("ac_weak", "long_descent", "clutch_slipping", "engine_cold", "battery_not_charging").map { VoiceLines.line(it)!! }
        for (t in tips) { e.event(t.event, 2, t.text); e.pass(4_000) }
        assertEquals(tips.take(3).map { it.key }, played.distinct())
        assertEquals("the banner still shows", tips.last().text, e.snapshot().app.banner?.text)
        played.clear()
        e.event("BRAKE_HOT_80", 1, "Brakes very hot. Pull over safely and let them cool.")
        e.pass(4_000)
        assertEquals("P1 is never limited", listOf("brakes_very_hot"), played.distinct())

        e.pass(11 * 60_000)
        played.clear()
        e.mute(true)
        assertTrue(e.snapshot().app.muteLeftMs in 299_000..300_000)
        e.event("USE_LOWER_GEAR", 2, "Long descent. Use third gear and let the engine brake.")
        assertFalse("no chime either", e.player.busy)
        e.event("COOLANT_OVERHEAT", 1, VoiceLines.line("coolant_critical")!!.text)
        assertTrue(e.player.busy)
        e.pass(4_000)
        assertEquals(listOf("coolant_critical"), played.distinct())
        e.pass(Engine.MUTE_MS)
        assertEquals("over by itself", 0, e.snapshot().app.muteLeftMs)
        e.event("AC_WEAK", 3, VoiceLines.line("ac_weak")!!.text)
        e.pass(3_000)
        assertEquals("ac_weak", played.last())
    }

    @Test fun aBreakerMarkedByHandIsAnnouncedNextTime() {
        val e = silentUnit()
        assertNull("no GPS, no place", e.here())
        val lat = 12.9716
        e.gps(lat, 20.0)
        val here = e.here()
        assertNotNull(here)
        e.markBreaker(here!!)
        e.settle()
        e.pass(4 * 60_000)
        assertNull("the position is old", e.here())
        e.gps(lat - 80 / 110_540.0, 60.0)
        e.pass(1_000)
        assertEquals("speed_breaker_ahead", played.last())
        assertEquals(80.0, e.snapshot().app.roadAhead!!.distanceM, 1.0)
        // and it survives the key
        val file = File(File(app.filesDir, "copilot"), "").walk().filter { it.isFile && it.readText().contains("BREAKER") }.toList()
        assertTrue("on the disk", file.isNotEmpty())
    }

    @Test fun speedVolumeNeedsThePassedKnobTestAndKeepsStillDuringAlerts() {
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 6, 0)
        val e = silentUnit()
        val sv = e.speedVolume
        assertFalse("not before the test", sv.enable(true))
        e.startKnobTest(); e.pass(16_000)
        assertEquals("nobody turned it", false, sv.knobWorks)
        assertFalse(sv.enable(true))
        e.startKnobTest(); e.pass(2_000)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 7, 0)
        e.pass(1_000)
        assertEquals(true, sv.knobWorks)
        fun drive(kmh: Double, s: Int) = repeat(s) { e.telemetry(kmh); e.pass(1_000) }
        fun volume() = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        drive(95.0, 10)
        assertEquals("off until switched on", 7, volume())
        assertTrue(sv.enable(true))
        drive(0.0, 4); drive(95.0, 15)
        assertEquals("medium: two steps", 9, volume())
        am.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
        drive(95.0, 20)
        assertEquals("the driver's knob wins", 5, volume())
        e.event("COOLANT_OVERHEAT", 1, VoiceLines.line("coolant_critical")!!.text)
        e.telemetry(0.0); ShadowSystemClock.advanceBy(Duration.ofMillis(200)); e.settle()
        assertTrue(e.player.busy)
        assertEquals("not during an alert", 5, volume())
    }
}
