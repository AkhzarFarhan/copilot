package com.copilot.amaze.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.copilot.amaze.BuildConfig
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.KnobTest
import com.copilot.amaze.core.QuietTrial
import com.copilot.amaze.core.SpeedVolume
import com.copilot.amaze.core.Voice
import com.copilot.amaze.core.VoiceLines
import com.copilot.amaze.core.int
import com.copilot.amaze.core.num
import com.copilot.amaze.engine.Prefs
import com.copilot.amaze.engine.Store
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.ui.DriveView
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.BarView
import com.copilot.amaze.ui.widgets.Chip
import com.copilot.amaze.ui.widgets.Dialogs
import com.copilot.amaze.ui.widgets.Kit
import com.copilot.amaze.ui.widgets.RadioMark
import com.copilot.amaze.ui.widgets.Segmented
import com.copilot.amaze.ui.widgets.Toggle
import com.copilot.amaze.update.AppUpdater

/** Settings (plan 9.8, spec 5.7). ESP32 rows show CONFIG values and wait for the echo. */
@SuppressLint("ViewConstructor")
class SettingsScreen(host: Host, private val onThemeChanged: () -> Unit) : Screen(host) {
    override val title = "Settings"

    private val prefs = host.engine.prefs
    private val valueViews = HashMap<String, TextView>()
    private val toggles = HashMap<String, LockRow>()
    private var people: Segmented? = null
    private val logUsed = Kit.caption(ctx, "")
    private val welcomeName = Kit.body(ctx, "")
    private val voiceInfo = Kit.caption(ctx, "")
    private val voiceFiles = Kit.body(ctx, "")
    private val knobInfo = Kit.body(ctx, "")
    private var speedToggle: LockRow? = null
    private val phoneInfo = Kit.body(ctx, "")
    private var phoneAt = 0L
    private var welcomeToggle: LockRow? = null
    private val linkInfo = Kit.body(ctx, "")
    private val linkPhones = Kit.col(ctx)
    private var linkPhonesKey: String? = null
    private var linkRequest: com.copilot.amaze.carlink.PairingGate.Request? = null
    private val otaStatus = Kit.caption(ctx, "")
    private val otaBar = BarView(ctx).apply { visibility = View.GONE }
    private lateinit var otaRow: LinearLayout
    private lateinit var otaCheckBtn: ActionButton
    private lateinit var otaDownloadBtn: ActionButton
    private lateinit var otaDownloadBox: LinearLayout
    private lateinit var otaCancelBtn: ActionButton
    private lateinit var otaInstallBtn: ActionButton
    private lateinit var otaInstallBox: LinearLayout

    /** The cards of each section, in [SECTIONS] order; only the chosen one is on the screen. */
    private val panes = SECTIONS.map { Kit.col(ctx).apply { setPadding(0, 0, 0, Ui.dp(24)) } }
    private val scroll = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = true
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = true
    }
    private val list = SectionList(ctx) { open(it) }
    private val styleMarks = ArrayList<RadioMark>()

    /** Shows one section of the right pane. */
    fun open(i: Int) {
        section = i
        list.selected = i
        scroll.removeAllViews()
        scroll.addView(panes[i], ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        scroll.scrollTo(0, 0)
    }

    private fun add(section: Int, card: View) = panes[section].addView(card, Kit.lp(topDp = if (panes[section].childCount == 0) 0 else 16))

    /** The right pane is narrower than a whole screen, so pairs of cards stack. */
    override fun contentWidthDesign(): Float = super.contentWidthDesign() - LIST_W - 16

    /** Rebuilds the app in the new colours or font without losing the place in this section. */
    private fun restyle() {
        keepScroll = scroll.scrollY
        onThemeChanged()
    }

    init {
        // Two panes instead of one long page: every setting is a tap on its section and one more
        removeAllViews()
        val both = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        both.addView(list, LinearLayout.LayoutParams(Ui.dp(LIST_W), ViewGroup.LayoutParams.MATCH_PARENT))
        both.addView(scroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = Ui.dp(16) })
        addView(both, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // ---- Car
        val car = cardWithTitle("Car")
        car.addView(Kit.heading(ctx, "People in the car"), Kit.lp(topDp = 12))
        val ppl = Segmented(ctx, listOf("1", "2", "3", "4", "5"), -1) { i ->
            val mass = 975.0 + 75.0 * (i + 1)
            host.command(null, Commands.set("mass", mass)) { s -> s.cfgNum("mass") == mass }
        }
        people = ppl
        car.addView(lockable(ppl), Kit.lp(topDp = 8))
        car.addView(numberRow("Fuel price", "price", "₹ per litre", 50.0, 250.0, 2))
        car.addView(Kit.divider(ctx))
        car.addView(numberRow("Redline", "redline", "rpm for the redline beep", 4000.0, 6500.0, 0))
        car.addView(Kit.divider(ctx))
        car.addView(infoRow("Fuel correction", "fuel_cal", "set by fill-ups (Trip)"))
        car.addView(Kit.divider(ctx))
        car.addView(infoRow("Speed correction", "speed_cal", "set in Tools"))

        add(CAR, car)

        // ---- Sensors and inputs on the ESP32
        val inputs = cardWithTitle("What is fitted")
        inputs.addView(espToggle("Handbrake sensor", "Check the polarity first", "hb", "handbrake"))
        inputs.addView(Kit.divider(ctx))
        inputs.addView(espToggle("Headlight dimming", "Dims the OLED when headlights are on", "ill", "ill_dim"))
        inputs.addView(Kit.divider(ctx))
        inputs.addView(espToggle("ESP32 buzzer", "Sounds critical alerts when the app is not running", "buzzer", "buzzer"))
        inputs.addView(Kit.divider(ctx))
        inputs.addView(espToggle("CAN sniffer", "Needs Restart ESP32 (Tools)", "can", "can_sniff"))
        add(SENSORS, inputs)

        // ---- Alerts
        val alerts = cardWithTitle("Alerts")
        alerts.addView(Kit.heading(ctx, "Spoken alerts"), Kit.lp(topDp = 12))
        alerts.addView(Segmented(ctx, listOf("Safety only", "Driving + safety", "All"), Voice.values().indexOf(prefs.voice)) { i ->
            prefs.setVoice(Voice.values()[i])
        }, Kit.lp(topDp = 8))
        alerts.addView(Kit.heading(ctx, "Sound channel"), Kit.lp(topDp = 16))
        val channels = listOf("navigation", "alarm", "media")
        alerts.addView(Segmented(ctx, listOf("Navigation", "Alarm", "Media"), channels.indexOf(prefs.alertChannel).coerceAtLeast(0)) { i ->
            prefs.setAlertChannel(channels[i]); host.engine.onAudioSettingsChanged()
        }, Kit.lp(topDp = 8))
        alerts.addView(Kit.heading(ctx, "Chime volume"), Kit.lp(topDp = 16))
        val boosts = listOf(0, 25, 50)
        alerts.addView(Segmented(ctx, listOf("Normal", "+25 %", "+50 %"), boosts.indexOf(prefs.boost).coerceAtLeast(0)) { i ->
            prefs.setBoost(boosts[i]); host.engine.onAudioSettingsChanged()
        }, Kit.lp(topDp = 8))
        val testChimes = button("Test chimes") { host.engine.testChimes(); it.done() }
        val testVoice = button("Test voice") { host.engine.testVoice(); it.done() }
        val testReader = button("Test reading") { host.engine.testReader(); it.done() }
        alerts.addView(buttonRow(testChimes, testVoice, testReader), Kit.lp(topDp = 16))
        alerts.addView(voiceInfo, Kit.lp(topDp = 12))

        alerts.addView(Kit.caption(ctx, "At most three warnings in ten minutes are spoken; the rest only chime and show their banner. Critical alerts are always spoken."), Kit.lp(topDp = 8))
        add(ALERTS, alerts)

        // New alerts that still run silently; nothing to see while there are none
        if (host.engine.trialViews.isNotEmpty()) {
            val trials = cardWithTitle("New alerts on trial")
            trials.addView(Kit.caption(ctx, "A new alert stays silent for ${QuietTrial.DRIVES} drives and only notes when it would have spoken. Then you decide."), Kit.lp(topDp = 4))
            val rows = Kit.col(ctx)
            trials.addView(rows, Kit.lp(topDp = 4))
            dynamic(rows, { host.engine.trialViews }) { _, box -> host.engine.trialViews.forEach { trialRow(box, it) } }
            add(ALERTS, trials)
        }

        // ---- Display: colours, dashboard, text, pill
        val colours = cardWithTitle("Colours")
        colours.addView(Kit.heading(ctx, "Theme"), Kit.lp(topDp = 12))
        colours.addView(Kit.caption(ctx, "Auto goes dark with the headlights when the ESP32 reports them, and otherwise at sunset."), Kit.lp(topDp = 4))
        val themes = listOf("auto", "light", "dark")
        colours.addView(Segmented(ctx, listOf("Auto", "Light", "Dark"), themes.indexOf(prefs.theme).coerceAtLeast(0)) { i ->
            prefs.setTheme(themes[i]); restyle()
        }, Kit.lp(topDp = 8))
        colours.addView(Kit.heading(ctx, "Night colours"), Kit.lp(topDp = 16))
        val looks = listOf("slate", "amber")
        colours.addView(Segmented(ctx, listOf("Slate blue", "Amber"), looks.indexOf(prefs.nightLook).coerceAtLeast(0)) { i ->
            prefs.setNightLook(looks[i]); restyle()
        }, Kit.lp(topDp = 8))
        colours.addView(Kit.heading(ctx, "Dim the screen at night"), Kit.lp(topDp = 16))
        colours.addView(Kit.caption(ctx, "Only while Co-Pilot is on the screen. Some head units ignore this."), Kit.lp(topDp = 4))
        val dims = listOf(0, 50, 30, 15)
        colours.addView(Segmented(ctx, listOf("Off", "50 %", "30 %", "15 %"), dims.indexOf(prefs.nightDim).coerceAtLeast(0)) { i ->
            prefs.setNightDim(dims[i])
        }, Kit.lp(topDp = 8))
        add(DISPLAY, colours)

        val dash = cardWithTitle("Dashboard")
        dash.addView(Kit.caption(ctx, "Tap a style to use it. The switch says whether a swipe on the Drive screen stops at it. A swipe works only while the car stands."), Kit.lp(topDp = 4))
        dash.addView(styleHead(), Kit.lp(topDp = 8))
        for (i in DriveView.STYLES.indices) {
            if (i > 0) dash.addView(Kit.divider(ctx))
            dash.addView(styleRow(i))
        }
        dash.addView(Kit.heading(ctx, "Centre panel"), Kit.lp(topDp = 16))
        dash.addView(Kit.caption(ctx, "In Classic, Cockpit and Calm: adapts to the drive, or always shows the economy."), Kit.lp(topDp = 4))
        dash.addView(Segmented(ctx, listOf("Adaptive", "Always economy"), if (prefs.alwaysEfficiency) 1 else 0) { i ->
            prefs.setAlwaysEfficiency(i == 1)
        }, Kit.lp(topDp = 8))
        dash.addView(Kit.heading(ctx, "Font"), Kit.lp(topDp = 16))
        dash.addView(Kit.caption(ctx, "B612 was drawn for aircraft cockpits; it is used for the big numbers only."), Kit.lp(topDp = 4))
        val fonts = listOf("jakarta", "b612", "system")
        dash.addView(Segmented(ctx, listOf("Jakarta Sans", "B612 numbers", "System"), fonts.indexOf(prefs.getString("font")).coerceAtLeast(0)) { i ->
            prefs.putString("font", fonts[i])
            Ui.setFont(ctx, fonts[i])
            restyle()
        }, Kit.lp(topDp = 8))
        add(DISPLAY, dash)

        val pill = cardWithTitle("Floating pill")
        pill.addView(toggleRow("Show the pill", "Over Android Auto and other apps. Tap it for Summary, + Breaker, Mute 5 min and Open app", false, prefs.pillOn) { prefs.setPillOn(it) }, Kit.lp(topDp = 4))
        pill.addView(Kit.divider(ctx))
        pill.addView(toggleRow("Compact pill", "Gear, coolant and a breaker ahead only", false, prefs.pillCompact) { prefs.setPillCompact(it) })
        val resetPill = button("Reset position") { prefs.pillX = null; prefs.pillY = null; it.done() }
        val overlay = button("Allow over other apps") {
            try {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            } catch (_: Exception) { host.toast("Open Android settings → Apps → Amaze Co-Pilot → Display over other apps") }
        }
        pill.addView(buttonRow(resetPill, overlay), Kit.lp(topDp = 12))
        add(DISPLAY, pill)

        // ---- Logging
        val logs = cardWithTitle("Drive logs")
        logs.addView(Kit.caption(ctx, "Saved in Android/data/com.copilot.amaze/files/logs. Full adds motion data (about 30 MB per hour)."), Kit.lp(topDp = 4))
        val modes = listOf("off", "events", "full")
        logs.addView(Segmented(ctx, listOf("Off", "Events only", "Full"), modes.indexOf(prefs.logMode).coerceAtLeast(0)) { i ->
            prefs.setLogMode(modes[i]); host.engine.onLogSettingsChanged()
        }, Kit.lp(topDp = 12))
        logs.addView(Kit.heading(ctx, "Storage limit"), Kit.lp(topDp = 16))
        val caps = listOf(512, 1024, 2048, 4096)
        logs.addView(Segmented(ctx, listOf("512 MB", "1 GB", "2 GB", "4 GB"), caps.indexOf(prefs.logCapMb).coerceAtLeast(1)) { i ->
            prefs.setLogCapMb(caps[i]); host.engine.onLogSettingsChanged()
        }, Kit.lp(topDp = 8))
        logs.addView(logUsed, Kit.lp(topDp = 12))
        val export = button("Save latest log") { host.exportLog(); it.done() }
        val del = button("Delete all logs", ActionButton.Style.DANGER, lock = true) { b ->
            Dialogs.confirm(ctx, "Delete all logs?", "Every saved drive log is deleted.", "Delete", danger = true) {
                host.engine.logger.deleteAll(); b.done()
            }
        }
        logs.addView(buttonRow(export, lockable(del)), Kit.lp(topDp = 12))

        // ---- The voice of the warnings
        val voice = cardWithTitle("Voice of the warnings")
        voice.addView(Kit.caption(ctx, "A built-in voice says them, so no voice app is needed. If you add your own sound file for a sentence, in any language or voice, that one is played instead."), Kit.lp(topDp = 4))
        voice.addView(voiceFiles, Kit.lp(topDp = 12))
        val sentences = button("Sentences") {
            Dialogs.voiceLines(ctx, host.engine.player.clips, play = { k -> host.engine.player.playLine(k) }) { key, done ->
                if (driving) host.toast("Available when parked")
                else host.pickSounds(many = false) { files -> files.firstOrNull()?.let { importVoice(listOf(key to it.first), 0, done) } }
            }
        }
        val addFiles = button("Add files by name", lock = true) {
            host.pickSounds(many = true) { files ->
                val known = files.mapNotNull { (uri, name) -> VoiceLines.keyOfFile(name)?.let { it to uri } }
                if (files.isNotEmpty()) importVoice(known, files.size - known.size) {}
            }
        }
        voice.addView(buttonRow(sentences, lockable(addFiles)), Kit.lp(topDp = 12))
        voice.addView(Kit.caption(ctx, "By name: speed_breaker_ahead.mp3 is the file for “Speed breaker ahead”. “Sentences” shows every name."), Kit.lp(topDp = 8))
        add(SOUNDS, voice)

        // ---- Welcome sound
        val welcome = cardWithTitle("Welcome sound")
        welcome.addView(Kit.caption(ctx, "Plays once when the key is turned to ACC (the first position). Choose any audio file; long files stop after 20 s."), Kit.lp(topDp = 4))
        welcome.addView(welcomeName, Kit.lp(topDp = 12))
        val w = host.engine.welcome
        welcomeToggle = toggleRow("Play at key-on", null, false, w.enabled) { on ->
            if (on && !w.hasFile) { host.toast("Choose a sound first"); welcomeToggle?.checked = false } else w.enabled = on
        }
        welcome.addView(welcomeToggle, Kit.lp(topDp = 4))
        welcome.addView(toggleRow("Say the last drive", "After the welcome sound: km, time, km/L and ₹ of the drive that ended when the head unit switched off", false,
            host.engine.speakLastDrive) { on -> host.engine.speakLastDrive = on }, Kit.lp(topDp = 4))
        val choose = button("Choose sound", ActionButton.Style.PRIMARY) { b ->
            host.pickWelcomeSound { ok -> if (ok) { b.done(); welcomeToggle?.checked = w.enabled } else b.fail("Not saved") }
        }
        val play = button("Play", icon = com.copilot.amaze.ui.Icon.PLAY) { if (w.hasFile) { w.test(); it.done() } else host.toast("Choose a sound first") }
        val remove = button("Remove") { w.remove(); welcomeToggle?.checked = false; it.done() }
        welcome.addView(buttonRow(choose, play, remove), Kit.lp(topDp = 12))
        add(SOUNDS, welcome)

        // ---- Engine sound
        val es = cardWithTitle("Engine sound")
        es.addView(Kit.caption(ctx, "A synthesized premium engine that follows your revs and throttle, mixed over the music. It lowers itself while alerts speak."), Kit.lp(topDp = 4))
        val p = host.engine.prefs
        es.addView(toggleRow("Play engine sound", "Follows the real RPM from the OBDII adapter", false, p.getLong("engine_sound") == 1L) { on ->
            p.putLong("engine_sound", if (on) 1 else 0)
        }, Kit.lp(topDp = 8))
        val profiles = com.copilot.amaze.core.EngineSynth.PROFILES
        es.addView(Kit.heading(ctx, "Character"), Kit.lp(topDp = 12))
        es.addView(Segmented(ctx, listOf("V8", "Flat-6", "V12"), profiles.indexOfFirst { it.key == (p.getString("engine_profile") ?: "v8") }.coerceAtLeast(0)) { i ->
            p.putString("engine_profile", profiles[i].key)
        }, Kit.lp(topDp = 8))
        es.addView(Kit.caption(ctx, "V8 grand tourer: deep burble · Flat-6 sports car: metallic rasp · V12 supercar: smooth scream"), Kit.lp(topDp = 6))
        es.addView(Kit.heading(ctx, "Volume"), Kit.lp(topDp = 12))
        es.addView(Segmented(ctx, listOf("Low", "Medium", "High"), (p.getLong("engine_vol") ?: 1L).toInt().coerceIn(0, 2)) { i ->
            p.putLong("engine_vol", i.toLong())
        }, Kit.lp(topDp = 8))
        val pv = button("Preview", icon = com.copilot.amaze.ui.Icon.PLAY) { host.engine.engineSound.preview(); it.done() }
        es.addView(pv, Kit.lp(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 12))
        add(SOUNDS, es)

        // ---- Speed volume
        val sv = host.engine.speedVolume
        val speedCard = cardWithTitle("Speed volume")
        speedCard.addView(Kit.caption(ctx, "Turns the music up a little from ${SpeedVolume.FROM_KMH.toInt()} km/h on, and down again. Look in the head unit's own sound menu first: if it has a speed volume, use that one and leave this off."), Kit.lp(topDp = 4))
        speedCard.addView(knobInfo, Kit.lp(topDp = 12))
        speedToggle = toggleRow("Louder with speed", "Your own turn of the knob always wins, and nothing moves during an alert", false, sv.enabled) { on ->
            if (!sv.enable(on)) { host.toast("Do the knob test first"); speedToggle?.checked = false }
        }
        speedCard.addView(speedToggle, Kit.lp(topDp = 4))
        speedCard.addView(Kit.heading(ctx, "How much"), Kit.lp(topDp = 12))
        speedCard.addView(Segmented(ctx, listOf("A little", "Medium", "More"), sv.strength - 1) { i -> sv.strength = i + 1 }, Kit.lp(topDp = 8))
        val knob = button("Test the knob") { host.engine.startKnobTest(); it.done() }
        speedCard.addView(knob, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 12))
        add(SOUNDS, speedCard)

        // ---- Phone access (web page on the hotspot)
        val phone = cardWithTitle("Phone access")
        phone.addView(Kit.caption(ctx, "Open the address below in the browser of a phone on the head unit's hotspot to see live data, trips, fill-ups and health, and to download reports and logs. Read-only. Works while the head unit is on."), Kit.lp(topDp = 4))
        phone.addView(toggleRow("Allow phone access", "Needs the PIN below", false, host.engine.prefs.getLong("phone_on") == 1L) { on ->
            host.engine.prefs.putLong("phone_on", if (on) 1 else 0)
            com.copilot.amaze.service.CopilotService.start(ctx)
        }, Kit.lp(topDp = 8))
        phone.addView(phoneInfo, Kit.lp(topDp = 8))
        val newPin = button("New PIN") { com.copilot.amaze.web.PhoneServer.newPin(host.engine); phoneAt = 0; it.done() }
        phone.addView(newPin, Kit.lp(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 12))

        // ---- Ubiverse phone (Car Link)
        val link = cardWithTitle("Ubiverse phone")
        link.addView(Kit.caption(ctx, "The Ubiverse app on your phone copies trips, fill-ups, service and fault codes from this head unit, and shows live data, over the hotspot. No internet needed. Tap Pair, then type the code in Ubiverse (Car Hub)."), Kit.lp(topDp = 4))
        link.addView(linkInfo, Kit.lp(topDp = 12))
        link.addView(linkPhones, Kit.lp(topDp = 4))
        val pair = button("Pair a phone", ActionButton.Style.PRIMARY) {
            host.engine.carLink.openPairing()
            CopilotService.start(ctx)
            it.done()
        }
        link.addView(pair, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 12))
        if (BuildConfig.DEBUG) {
            link.addView(toggleRow("Journal demo trips", "Testing only: demo trips go to the phone", false,
                prefs.getLong("carlink_demo") == 1L) { prefs.putLong("carlink_demo", if (it) 1 else 0) }, Kit.lp(topDp = 8))
        }
        add(PHONE, link)
        add(PHONE, phone)

        // ---- App
        val app = cardWithTitle("App")
        app.addView(Kit.body(ctx, "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"), Kit.lp(topDp = 8))
        app.addView(otaStatus, Kit.lp(topDp = 4))
        app.addView(otaBar, Kit.lp(topDp = 10))
        otaCheckBtn = button("Check for update", ActionButton.Style.SECONDARY) {
            host.engine.checkAppUpdate(silent = false)
        }
        otaDownloadBtn = button("Download update", ActionButton.Style.PRIMARY, lock = true) {
            host.engine.downloadAppUpdate()?.let { err -> host.toast(err) }
        }
        otaDownloadBox = lockable(otaDownloadBtn)
        otaCancelBtn = button("Cancel", ActionButton.Style.SECONDARY) {
            host.engine.updater.cancelDownload()
        }
        otaInstallBtn = button("Install update", ActionButton.Style.PRIMARY, lock = true) {
            val st = host.engine.updater.state as? AppUpdater.State.ReadyToInstall
            if (st == null) {
                host.toast("Download the update first")
                return@button
            }
            if (!AppUpdater.canInstallPackages(ctx)) {
                Dialogs.confirm(
                    ctx,
                    "Allow app installs?",
                    "Android requires permission for Amaze Co-Pilot to install updates. Turn on \"Allow from this source\", then come back and tap Install update.",
                    "Open settings"
                ) {
                    if (!AppUpdater.openInstallPermissionSettings(ctx)) {
                        host.toast("Could not open install permission settings")
                    }
                }
            } else {
                val r = st.release
                val fwNote = r.fw?.let { "\n\nAfter restarting, open Tools to flash bundled ESP32 firmware $it." } ?: ""
                Dialogs.confirm(
                    ctx,
                    "Install Co-Pilot ${r.versionName}?",
                    "The app will close briefly while Android installs the update. Trip history and settings are kept.$fwNote",
                    "Install"
                ) {
                    host.engine.installAppUpdate(ctx)?.let { err -> host.toast(err) }
                }
            }
        }
        otaInstallBox = lockable(otaInstallBtn)
        otaDownloadBox.visibility = View.GONE
        otaCancelBtn.visibility = View.GONE
        otaInstallBox.visibility = View.GONE
        otaRow = buttonRow(otaDownloadBox, otaInstallBox, otaCancelBtn, otaCheckBtn)
        app.addView(otaRow, Kit.lp(topDp = 12))
        val setup = button("Run setup again") { host.reopenOnboarding() }
        val demo = button("Play demo drive", icon = com.copilot.amaze.ui.Icon.PLAY) {
            if (host.engine.isDemo) host.toast("The demo is already playing")
            else if (!host.engine.startDemo()) host.toast("Unplug the ESP32 to play the demo")
            else host.open(0)
        }
        app.addView(buttonRow(setup, demo), Kit.lp(topDp = 12))
        app.addView(Kit.caption(ctx, "Quit stops the app and its heartbeat; the ESP32 buzzer then sounds critical alerts itself."), Kit.lp(topDp = 16))
        val quit = button("Quit app", ActionButton.Style.DANGER) {
            Dialogs.confirm(ctx, "Quit Co-Pilot?", "Alerts stop until the app starts again (it restarts when the ESP32 is plugged in).", "Quit", danger = true) {
                CopilotService.quit(ctx)
                host.activity.finishAndRemoveTask()
            }
        }
        app.addView(quit, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 8))
        add(APP, app)
        add(APP, logs)

        // ---- Advanced
        val adv = cardWithTitle("Advanced", Chip(ctx).apply { set("For tuning from logs", Chip.Kind.WARN) })
        adv.addView(Kit.caption(ctx, "Detector thresholds. Defaults are in PROTOCOL.md. Change only when tuning from logs."), Kit.lp(topDp = 4))
        val rows = listOf(
            Triple("road_thr", "Road spike threshold (g)", 0.05 to 1.0),
            Triple("road_thr_kmh", "Added per km/h (g)", 0.0 to 0.05),
            Triple("scrape_thr", "Scrape threshold", 0.05 to 5.0),
            Triple("rb_drop", "Rollback force drop (g)", 0.01 to 0.5),
            Triple("rb_hold_ms", "Rollback hold (ms)", 0.0 to 5000.0),
            Triple("ac_delta", "AC cooling delta (°C)", 1.0 to 20.0),
            Triple("ac_vent_max", "Weak AC vent above (°C)", 5.0 to 30.0),
            Triple("ac_cabin_min", "Weak AC cabin above (°C)", 15.0 to 45.0),
            Triple("brake_k1", "Brake heat gain", 0.00001 to 0.01),
            Triple("brake_k2", "Brake cooling rate", 0.0 to 0.1)
        )
        val list = Kit.col(ctx)
        for ((key, label, range) in rows) {
            list.addView(numberRow(label, key, null, range.first, range.second, 5, thr = true))
            list.addView(Kit.divider(ctx))
        }
        list.addView(numberRow("OBD latency (ms)", "latency_ms", null, 0.0, 1000.0, 0))
        list.addView(Kit.divider(ctx))
        list.addView(numberRow("Wheel radius (m)", "wheel_r", null, 0.2, 0.45, 3))
        adv.addView(list, Kit.lp(topDp = 8))
        add(ADVANCED, adv)

        open(section.coerceIn(SECTIONS.indices))
        val y = keepScroll
        keepScroll = 0
        if (y > 0) scroll.post { scroll.scrollTo(0, y) }
    }

    /** The heading over the switches of the style list. */
    private fun styleHead(): LinearLayout {
        val row = Kit.row(ctx)
        row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(Kit.text(ctx, "In swipe", 16f, Theme.p.ink3, Ui.medium))
        return row
    }

    /** One dashboard style: tap it to use it; the switch puts it in or out of the swipe. */
    private fun styleRow(i: Int): LinearLayout {
        val key = DriveView.STYLES[i]
        val row = Kit.row(ctx).apply { minimumHeight = Ui.dp(72) }
        val mark = RadioMark(ctx).apply { checked = prefs.dashStyle == key }
        styleMarks += mark
        row.addView(mark)
        val text = Kit.col(ctx)
        text.addView(Kit.text(ctx, DriveView.STYLE_LABELS[i], 20f, Theme.p.ink, Ui.medium))
        val used = (prefs.getLong(Prefs.styleTimeKey(key)) ?: 0L) / 1000.0
        text.addView(Kit.caption(ctx, DriveView.STYLE_NOTES[i] + if (used >= 60) " · driven ${Fmt.duration(used)}" else ""), Kit.lp(topDp = 2))
        row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(16) })
        row.setOnClickListener {
            prefs.setDashStyle(key)
            styleMarks.forEachIndexed { k, m -> m.checked = k == i }
        }
        val sw = Toggle(ctx).apply { checked = prefs.dashFavourites.isEmpty() || key in prefs.dashFavourites }
        // The whole right end of the row is the switch, not only its 36 dp
        val hold = FrameLayout(ctx).apply {
            isClickable = true
            addView(sw, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or Gravity.END))
            setOnClickListener {
                val now = prefs.dashFavourites.ifEmpty { DriveView.STYLES.toSet() }
                val next = if (key in now) now - key else now + key
                if (next.isEmpty()) {
                    host.toast("Keep at least one style in the swipe")
                } else {
                    prefs.setDashFavourites(if (next.size == DriveView.STYLES.size) emptySet() else next)
                    sw.checked = key in next
                }
            }
        }
        row.addView(hold, LinearLayout.LayoutParams(Ui.dp(96), Ui.dp(72)))
        return row
    }

    private fun cfgValue(s: Snapshot, key: String, thr: Boolean): Double? =
        if (thr) s.cfgThr(key) else s.cfgNum(key)

    private fun numberRow(label: String, key: String, sub: String?, min: Double, max: Double, decimals: Int, thr: Boolean = false): LinearLayout {
        val (row, value) = listRow(label, Fmt.DASH, sub)
        row.minimumHeight = Ui.dp(72)
        valueViews[(if (thr) "thr." else "") + key] = value
        row.isClickable = true
        row.setOnClickListener {
            val s = host.snapshot()
            if (s.isDriving) { host.toast("Available when parked"); return@setOnClickListener }
            if (!s.espConnected && !s.demo) { host.toast("Connect the ESP32 to change ESP32 settings"); return@setOnClickListener }
            Dialogs.keypad(ctx, label, cfgValue(s, key, thr), min, max, "", decimals) { v ->
                host.command(null, Commands.set(key, v)) { snap -> cfgValue(snap, key, thr)?.let { kotlin.math.abs(it - v) < 1e-6 + kotlin.math.abs(v) * 1e-4 } == true }
            }
        }
        return row
    }

    private fun infoRow(label: String, key: String, sub: String): LinearLayout {
        val (row, value) = listRow(label, Fmt.DASH, sub)
        valueViews[key] = value
        return row
    }

    private fun espToggle(label: String, sub: String, cfgKey: String, setKey: String): LockRow {
        val r = toggleRow(label, sub, lock = true, initial = false) { on ->
            val v = if (on) 1.0 else 0.0
            host.command(null, Commands.set(setKey, v)) { s -> s.config?.int(cfgKey) == v.toInt() }
        }
        toggles[cfgKey] = r
        return r
    }

    /** Copies the picked files off the main thread and says how it went. */
    private fun importVoice(files: List<Pair<String, Uri>>, unknown: Int, done: () -> Unit) {
        val clips = host.engine.player.clips
        Thread {
            val bad = files.mapNotNull { (key, uri) -> clips.import(uri, key)?.let { "${VoiceLines.line(key)?.text}: $it" } }
            post {
                val ok = files.size - bad.size
                host.toast(listOfNotNull(
                    if (ok > 0) "$ok saved" else null,
                    if (unknown > 0) "$unknown not known by name" else null,
                    bad.firstOrNull()
                ).joinToString(" · "))
                done()
            }
        }.start()
    }

    private fun trialRow(box: LinearLayout, v: QuietTrial.View) {
        val state = when (v.choice) {
            QuietTrial.Choice.ON -> "On"
            QuietTrial.Choice.OFF -> "Off"
            QuietTrial.Choice.QUIET -> if (v.done) "Trial done" else "Drive ${v.drives} of ${QuietTrial.DRIVES}"
        }
        box.addView(listRow(v.name, state, "It would have spoken ${v.times} times" +
            v.last.take(3).joinToString("") { "\n${Store.dateTime(it.wall)} · ${it.text}" }).first)
        val on = button("Switch on") { host.engine.chooseTrial(v.id, QuietTrial.Choice.ON) }
        val off = button("Leave off") { host.engine.chooseTrial(v.id, QuietTrial.Choice.OFF) }
        box.addView(buttonRow(on, off), Kit.lp(topDp = 4))
    }

    override fun bind(s: Snapshot) {
        super.bind(s)
        for ((k, tv) in valueViews) {
            val thr = k.startsWith("thr.")
            val key = k.removePrefix("thr.")
            val v = cfgValue(s, key, thr)
            Kit.setIfChanged(tv, when {
                v == null -> Fmt.DASH
                key == "price" -> "${Fmt.RUPEE}${Fmt.two(v)}"
                key == "redline" -> Fmt.rpm(v)
                key == "fuel_cal" || key == "speed_cal" -> String.format(java.util.Locale.US, "%.3f", v)
                else -> Commands.plain(v)
            }, if (v == null) Theme.p.stale else Theme.p.ink2)
        }
        for ((k, row) in toggles) {
            val v = s.config?.num(k) ?: continue
            row.checked = v != 0.0
        }
        Kit.setIfChanged(voiceInfo, when {
            s.app.voiceReady == false -> "No voice works, so alerts only beep (${s.app.ttsText})."
            s.app.ttsReady == true -> "Warnings are spoken. New engine codes and the last drive are read out by text-to-speech."
            s.app.ttsReady == false -> "Warnings are spoken. New engine codes and the last drive aren't read out, because this head unit has no working text-to-speech (${s.app.ttsText}). To add it, install “Speech Services by Google” or RHVoice, choose it in Android's Text-to-speech settings, then press Test reading."
            else -> "Warnings are spoken. Asking for text-to-speech, this can take a few seconds…"
        }, if (s.app.voiceReady == false) Theme.p.critText else Theme.p.ink3)
        Kit.setIfChanged(voiceFiles, host.engine.player.clips.own.size.let { if (it == 0) "All with the built-in voice" else "$it with your own files" })
        val sv = host.engine.speedVolume
        val test = sv.knob
        Kit.setIfChanged(knobInfo, when {
            test?.result == KnobTest.Result.WAITING -> "Turn the volume knob now… ${test.secondsLeft(SystemClock.elapsedRealtime())} s"
            sv.knobWorks == null -> "Not tested yet: press Test the knob, then turn the volume knob."
            sv.knobWorks == true -> "✓ The knob moves Android's music volume, so this works here."
            else -> "✗ The volume stood still: the loudness is set outside Android, so this app can't change it."
        }.let { Kit.marked(it) })
        if (speedToggle?.checked != sv.enabled) speedToggle?.checked = sv.enabled
        Kit.setIfChanged(welcomeName, host.engine.welcome.name?.let { "Sound: $it" } ?: "No sound chosen")
        if (SystemClock.elapsedRealtime() - phoneAt > 5_000) {
            phoneAt = SystemClock.elapsedRealtime()
            val addrs = com.copilot.amaze.web.PhoneServer.addresses()
            Kit.setIfChanged(phoneInfo, "PIN: " + com.copilot.amaze.web.PhoneServer.pin(host.engine) + "\n" +
                (if (addrs.isEmpty()) "No network yet: turn on the head unit's hotspot." else "Address: " + addrs.joinToString("  or  ")))
        }
        list.badge = host.engine.updater.hasUpdate
        bindLink()
        bindUpdate(s)
        val mass = s.cfgNum("mass")
        people?.selected = if (mass == null) -1 else (((mass - 975) / 75).toInt() - 1).let { if (it in 0..4) it else -1 }
        if (SystemClock.elapsedRealtime() - usedAt > 5_000) {
            usedAt = SystemClock.elapsedRealtime()
            val mb = host.engine.logger.totalBytes() / (1024.0 * 1024.0)
            Kit.setIfChanged(logUsed, "Using ${Fmt.one(mb)} MB of ${prefs.logCapMb} MB" +
                if (Build.VERSION.SDK_INT >= 30) "" else " · ${host.engine.logger.dir.absolutePath}")
        }
    }

    private fun bindUpdate(s: Snapshot) {
        val st = host.engine.updater.state
        val p = Theme.p
        val isFlashing = host.engine.flashStatus.active
        fun fmtMb(bytes: Long): String = String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

        var msg = "Checks public releases over the internet."
        var color = p.ink3
        var showBar = false
        var barFraction = 0f
        var barColor = p.accent
        var barText = ""
        var showCheck = true
        var showDownload = false
        var showCancel = false
        var showInstall = false

        when (st) {
            AppUpdater.State.Idle -> {}
            AppUpdater.State.Checking -> {
                msg = "Checking for updates…"
                color = p.ink2
            }
            is AppUpdater.State.UpToDate -> {
                msg = "Up to date"
                color = p.good
            }
            is AppUpdater.State.Available -> {
                val r = st.release
                val sizeStr = if (r.apkSize > 0) " · ${fmtMb(r.apkSize)}" else ""
                val fwStr = r.fw?.let { " · includes ESP32 $it" } ?: ""
                msg = "Update available: ${r.versionName} (${r.tag})$sizeStr$fwStr"
                color = p.accent
                showDownload = true
            }
            is AppUpdater.State.Downloading -> {
                val pct = (st.fraction.coerceIn(0f, 1f) * 100).toInt()
                val progress = if (st.totalBytes > 0) "${fmtMb(st.downloadedBytes)} / ${fmtMb(st.totalBytes)}" else fmtMb(st.downloadedBytes)
                msg = "Downloading ${st.release.versionName} · $progress"
                color = p.ink2
                showBar = true
                barFraction = st.fraction
                barColor = p.accent
                barText = "$pct%"
                showCheck = false
                showCancel = true
            }
            is AppUpdater.State.ReadyToInstall -> {
                val r = st.release
                val fwStr = r.fw?.let { " · includes ESP32 $it" } ?: ""
                msg = "Ready to install ${r.versionName} (${r.tag})$fwStr"
                color = p.good
                showCheck = false
                showInstall = true
            }
            is AppUpdater.State.Error -> {
                msg = st.message
                color = p.critText
                showDownload = st.release != null
            }
        }

        Kit.setIfChanged(otaStatus, msg, color)

        val barVis = if (showBar) View.VISIBLE else View.GONE
        if (otaBar.visibility != barVis) otaBar.visibility = barVis
        if (showBar) otaBar.set(barFraction, barColor, barText)

        fun setVis(v: View, show: Boolean) {
            val vis = if (show) View.VISIBLE else View.GONE
            if (v.visibility != vis) v.visibility = vis
        }
        setVis(otaDownloadBox, showDownload)
        setVis(otaInstallBox, showInstall)
        setVis(otaCancelBtn, showCancel)
        setVis(otaCheckBtn, showCheck)

        var firstVisible = true
        for (i in 0 until otaRow.childCount) {
            val child = otaRow.getChildAt(i)
            if (child.visibility == View.VISIBLE) {
                val lp = child.layoutParams as LinearLayout.LayoutParams
                val wantLeft = if (firstVisible) 0 else Ui.dp(16)
                if (lp.leftMargin != wantLeft) {
                    lp.leftMargin = wantLeft
                    child.layoutParams = lp
                }
                firstVisible = false
            }
        }

        otaCheckBtn.locked = host.engine.updater.isBusy
        otaCheckBtn.onLockedTap = { host.toast("Update check already running") }

        val parkMsg = "Available when parked"
        val flashMsg = "ESP32 firmware update in progress"
        if (isFlashing) {
            otaDownloadBtn.locked = true
            otaDownloadBtn.onLockedTap = { host.toast(flashMsg) }
            otaInstallBtn.locked = true
            otaInstallBtn.onLockedTap = { host.toast(flashMsg) }
        } else {
            otaDownloadBtn.locked = s.isDriving
            otaDownloadBtn.onLockedTap = { host.toast(parkMsg) }
            otaInstallBtn.locked = s.isDriving
            otaInstallBtn.onLockedTap = { host.toast(parkMsg) }
        }
    }

    private var usedAt = 0L

    private fun bindLink() {
        val cl = host.engine.carLink
        val g = cl.gate
        val waiting = cl.journal.size()
        Kit.setIfChanged(linkInfo, when {
            g.isOpen -> "Pairing code: ${g.code?.chunked(3)?.joinToString(" ")} · ${g.secondsLeft} s left"
            cl.running -> "Ready for the phone" + (if (waiting > 0) " · $waiting records to send" else "")
            cl.phones.isEmpty() -> "No phone paired"
            else -> "Starting…"
        })
        val list = cl.phones.all()
        val key = list.joinToString("|") { it.id + ":" + it.lastSyncAt }
        if (key != linkPhonesKey) {
            linkPhonesKey = key
            linkPhones.removeAllViews()
            list.forEachIndexed { i, p ->
                if (i > 0) linkPhones.addView(Kit.divider(ctx))
                val sync = p.lastSyncAt?.let { "Last sync " + com.copilot.amaze.engine.Store.dateTime(it) } ?: "Not synced yet"
                val (row, _) = listRow(p.name, "", sync)
                val forget = ActionButton(ctx, "Forget", ActionButton.Style.DANGER)
                forget.onTap = {
                    Dialogs.confirm(ctx, "Forget ${p.name}?", "It stops syncing until it is paired again.", "Forget", danger = true) {
                        cl.forget(p.id)
                    }
                }
                row.addView(forget, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
                linkPhones.addView(row)
            }
        }
        val req = g.pending
        if (req != null && req !== linkRequest) {
            linkRequest = req
            Dialogs.confirm(ctx, "Allow this phone?",
                "\"${req.phoneName}\" typed the right code. Allow it to read trips, fill-ups, service, fault codes and live data?",
                "Allow", cancel = "Deny", onCancel = { g.decide(req, false) }) { g.decide(req, true) }
        }
    }

    /** The left pane: section names, all visible without scrolling. */
    @SuppressLint("ViewConstructor")
    private class SectionList(ctx: Context, private val onSelect: (Int) -> Unit) : View(ctx) {
        var selected = 0
            set(v) { if (field != v) { field = v; invalidate() } }
        /** A dot at "App" while an update waits. */
        var badge = false
            set(v) { if (field != v) { field = v; invalidate() } }
        private var pressedIndex = -1
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        private fun itemH() = minOf(Ui.dp(72f), height.toFloat() / SECTIONS.size)

        override fun onDraw(c: Canvas) {
            val p = Theme.p
            val h = itemH()
            text.textSize = Ui.dp(20f)
            for (i in SECTIONS.indices) {
                val sel = i == selected
                r.set(0f, i * h + Ui.dp(2f), width.toFloat(), (i + 1) * h - Ui.dp(2f))
                if (sel || i == pressedIndex) {
                    bg.color = if (sel) p.accentTint else p.surface
                    c.drawRoundRect(r, Ui.dp(14f), Ui.dp(14f), bg)
                }
                if (sel) {
                    bg.color = p.accent
                    c.drawRoundRect(0f, r.top + Ui.dp(14f), Ui.dp(5f), r.bottom - Ui.dp(14f), Ui.dp(2.5f), Ui.dp(2.5f), bg)
                }
                text.typeface = if (sel) Ui.bold else Ui.medium
                text.color = if (sel) p.accent else p.ink2
                val fm = text.fontMetrics
                c.drawText(SECTIONS[i], Ui.dp(20f), r.centerY() - (fm.ascent + fm.descent) / 2, text)
                if (i == APP && badge) {
                    bg.color = p.accent
                    c.drawCircle(width - Ui.dp(20f), r.centerY(), Ui.dp(5f), bg)
                }
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val i = (e.y / itemH()).toInt()
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pressedIndex = i; invalidate() }
                MotionEvent.ACTION_CANCEL -> { pressedIndex = -1; invalidate() }
                MotionEvent.ACTION_UP -> {
                    val was = pressedIndex
                    pressedIndex = -1
                    invalidate()
                    if (i == was && i in SECTIONS.indices) onSelect(i)
                }
            }
            return true
        }
    }

    companion object {
        val SECTIONS = listOf("Car", "Sensors", "Alerts", "Display", "Sounds", "Phone", "App", "Advanced")
        const val CAR = 0
        const val SENSORS = 1
        const val ALERTS = 2
        const val DISPLAY = 3
        const val SOUNDS = 4
        const val PHONE = 5
        const val APP = 6
        const val ADVANCED = 7
        private const val LIST_W = 188

        /** The section to open; kept while the app runs, so coming back lands where you were. */
        var section = CAR
        private var keepScroll = 0
    }
}
