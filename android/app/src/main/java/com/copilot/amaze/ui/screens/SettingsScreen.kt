package com.copilot.amaze.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.BuildConfig
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.core.Voice
import com.copilot.amaze.core.int
import com.copilot.amaze.core.num
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.ui.DriveView
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.BarView
import com.copilot.amaze.ui.widgets.Chip
import com.copilot.amaze.ui.widgets.Dialogs
import com.copilot.amaze.ui.widgets.Kit
import com.copilot.amaze.ui.widgets.Segmented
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

    init {
        // ---- Car
        val car = cardWithTitle("Car")
        car.addView(Kit.text(ctx, "People in the car", 20f, Theme.p.ink), Kit.lp(topDp = 12))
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

        // ---- Inputs fitted
        val inputs = cardWithTitle("Inputs fitted")
        inputs.addView(espToggle("Handbrake sensor", "Check the polarity first", "hb", "handbrake"))
        inputs.addView(Kit.divider(ctx))
        inputs.addView(espToggle("Headlight dimming", "Dims the OLED when headlights are on", "ill", "ill_dim"))
        inputs.addView(Kit.divider(ctx))
        inputs.addView(espToggle("ESP32 buzzer", "Sounds critical alerts when the app is not running", "buzzer", "buzzer"))
        inputs.addView(Kit.divider(ctx))
        inputs.addView(espToggle("CAN sniffer", "Needs Restart ESP32 (Tools)", "can", "can_sniff"))
        addCard(twoColumns(car, inputs))

        // ---- Alerts
        val alerts = cardWithTitle("Alerts")
        alerts.addView(Kit.text(ctx, "Spoken alerts", 20f, Theme.p.ink), Kit.lp(topDp = 12))
        alerts.addView(Segmented(ctx, listOf("Safety only", "Driving + safety", "All"), Voice.values().indexOf(prefs.voice)) { i ->
            prefs.setVoice(Voice.values()[i])
        }, Kit.lp(topDp = 8))
        alerts.addView(Kit.text(ctx, "Sound channel", 20f, Theme.p.ink), Kit.lp(topDp = 16))
        val channels = listOf("navigation", "alarm", "media")
        alerts.addView(Segmented(ctx, listOf("Navigation", "Alarm", "Media"), channels.indexOf(prefs.alertChannel).coerceAtLeast(0)) { i ->
            prefs.setAlertChannel(channels[i]); host.engine.onAudioSettingsChanged()
        }, Kit.lp(topDp = 8))
        alerts.addView(Kit.text(ctx, "Chime volume", 20f, Theme.p.ink), Kit.lp(topDp = 16))
        val boosts = listOf(0, 25, 50)
        alerts.addView(Segmented(ctx, listOf("Normal", "+25 %", "+50 %"), boosts.indexOf(prefs.boost).coerceAtLeast(0)) { i ->
            prefs.setBoost(boosts[i]); host.engine.onAudioSettingsChanged()
        }, Kit.lp(topDp = 8))
        val testChimes = button("Test chimes") { host.engine.testChimes(); it.done() }
        val testVoice = button("Test voice") { host.engine.testVoice(); it.done() }
        alerts.addView(buttonRow(testChimes, testVoice), Kit.lp(topDp = 16))
        alerts.addView(voiceInfo, Kit.lp(topDp = 12))

        // ---- Display and pill
        val display = cardWithTitle("Display")
        display.addView(Kit.text(ctx, "Theme", 20f, Theme.p.ink), Kit.lp(topDp = 12))
        val themes = listOf("auto", "light", "dark")
        display.addView(Segmented(ctx, listOf("Auto", "Light", "Dark"), themes.indexOf(prefs.theme).coerceAtLeast(0)) { i ->
            prefs.setTheme(themes[i]); onThemeChanged()
        }, Kit.lp(topDp = 8))
        display.addView(Kit.text(ctx, "Dashboard", 20f, Theme.p.ink), Kit.lp(topDp = 16))
        display.addView(Kit.text(ctx, "How the Drive screen looks. Each one works in light and dark. You can also swipe left or right on the Drive screen to change it.", 16f, Theme.p.ink3), Kit.lp(topDp = 2))
        // Seven styles don't fit one row: two rows that behave as one choice.
        val styles = DriveView.STYLES
        val cur = styles.indexOf(prefs.dashStyle).coerceAtLeast(0)
        val split = 4
        var rowB: Segmented? = null
        val rowA = Segmented(ctx, DriveView.STYLE_LABELS.take(split), if (cur < split) cur else -1) { i ->
            prefs.setDashStyle(styles[i]); rowB?.selected = -1
        }
        rowB = Segmented(ctx, DriveView.STYLE_LABELS.drop(split), if (cur >= split) cur - split else -1) { i ->
            prefs.setDashStyle(styles[split + i]); rowA.selected = -1
        }
        display.addView(rowA, Kit.lp(topDp = 8))
        display.addView(rowB, Kit.lp(topDp = 8))
        display.addView(Kit.text(ctx, "Font", 20f, Theme.p.ink), Kit.lp(topDp = 16))
        val fonts = listOf("barlow", "system")
        display.addView(Segmented(ctx, listOf("Barlow (sharp, narrow)", "System"), if (prefs.getString("font") == "system") 1 else 0) { i ->
            prefs.putString("font", fonts[i])
            com.copilot.amaze.ui.Ui.setFont(ctx, fonts[i])
            onThemeChanged()
        }, Kit.lp(topDp = 8))
        display.addView(Kit.text(ctx, "Centre panel", 20f, Theme.p.ink), Kit.lp(topDp = 16))
        display.addView(Segmented(ctx, listOf("Adaptive", "Always efficiency"), if (prefs.alwaysEfficiency) 1 else 0) { i ->
            prefs.setAlwaysEfficiency(i == 1)
        }, Kit.lp(topDp = 8))
        display.addView(toggleRow("Floating pill", "Over Android Auto and other apps", false, prefs.pillOn) { prefs.setPillOn(it) }, Kit.lp(topDp = 8))
        display.addView(Kit.divider(ctx))
        display.addView(toggleRow("Compact pill", "Gear and coolant only", false, prefs.pillCompact) { prefs.setPillCompact(it) })
        val resetPill = button("Reset pill position") { prefs.pillX = null; prefs.pillY = null; it.done() }
        val overlay = button("Allow over other apps") {
            try {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            } catch (_: Exception) { host.toast("Open Android settings → Apps → Amaze Co-Pilot → Display over other apps") }
        }
        display.addView(buttonRow(resetPill, overlay), Kit.lp(topDp = 12))
        addCard(twoColumns(alerts, display))

        // ---- Logging
        val logs = cardWithTitle("Drive logs")
        logs.addView(Kit.caption(ctx, "Saved in Android/data/com.copilot.amaze/files/logs. Full adds motion data (about 30 MB per hour)."), Kit.lp(topDp = 4))
        val modes = listOf("off", "events", "full")
        logs.addView(Segmented(ctx, listOf("Off", "Events only", "Full"), modes.indexOf(prefs.logMode).coerceAtLeast(0)) { i ->
            prefs.setLogMode(modes[i]); host.engine.onLogSettingsChanged()
        }, Kit.lp(topDp = 12))
        logs.addView(Kit.text(ctx, "Storage limit", 20f, Theme.p.ink), Kit.lp(topDp = 16))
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
        addCard(welcome)

        // ---- Engine sound
        val es = cardWithTitle("Engine sound")
        es.addView(Kit.caption(ctx, "A synthesized premium engine that follows your revs and throttle, mixed over the music. It lowers itself while alerts speak."), Kit.lp(topDp = 4))
        val p = host.engine.prefs
        es.addView(toggleRow("Play engine sound", "Follows the real RPM from the OBDII adapter", false, p.getLong("engine_sound") == 1L) { on ->
            p.putLong("engine_sound", if (on) 1 else 0)
        }, Kit.lp(topDp = 8))
        val profiles = com.copilot.amaze.core.EngineSynth.PROFILES
        es.addView(Kit.text(ctx, "Character", 20f, Theme.p.ink), Kit.lp(topDp = 12))
        es.addView(Segmented(ctx, listOf("V8", "Flat-6", "V12"), profiles.indexOfFirst { it.key == (p.getString("engine_profile") ?: "v8") }.coerceAtLeast(0)) { i ->
            p.putString("engine_profile", profiles[i].key)
        }, Kit.lp(topDp = 8))
        es.addView(Kit.caption(ctx, "V8 grand tourer: deep burble · Flat-6 sports car: metallic rasp · V12 supercar: smooth scream"), Kit.lp(topDp = 6))
        es.addView(Kit.text(ctx, "Volume", 20f, Theme.p.ink), Kit.lp(topDp = 12))
        es.addView(Segmented(ctx, listOf("Low", "Medium", "High"), (p.getLong("engine_vol") ?: 1L).toInt().coerceIn(0, 2)) { i ->
            p.putLong("engine_vol", i.toLong())
        }, Kit.lp(topDp = 8))
        val pv = button("Preview", icon = com.copilot.amaze.ui.Icon.PLAY) { host.engine.engineSound.preview(); it.done() }
        es.addView(pv, Kit.lp(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 12))
        addCard(es)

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
        addCard(phone)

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
        addCard(link)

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
        addCard(twoColumns(logs, app))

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
        val left = Kit.col(ctx)
        val right = Kit.col(ctx)
        rows.forEachIndexed { i, (key, label, range) ->
            (if (i % 2 == 0) left else right).addView(numberRow(label, key, null, range.first, range.second, 5, thr = true))
        }
        right.addView(numberRow("OBD latency (ms)", "latency_ms", null, 0.0, 1000.0, 0))
        left.addView(numberRow("Wheel radius (m)", "wheel_r", null, 0.2, 0.45, 3))
        adv.addView(twoColumns(left, right), Kit.lp(topDp = 8))
        addCard(adv)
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
        Kit.setIfChanged(voiceInfo, when (s.app.ttsReady) {
            true -> "Speech works."
            false -> "Speech isn't working, so alerts only beep (${s.app.ttsText}). Install “Speech Services by Google” or RHVoice, choose it in Android's Text-to-speech settings, then press Test voice."
            null -> "Asking for a voice, this can take a few seconds…"
        }, if (s.app.ttsReady == false) Theme.p.critText else Theme.p.ink3)
        Kit.setIfChanged(welcomeName, host.engine.welcome.name?.let { "Sound: $it" } ?: "No sound chosen")
        if (SystemClock.elapsedRealtime() - phoneAt > 5_000) {
            phoneAt = SystemClock.elapsedRealtime()
            val addrs = com.copilot.amaze.web.PhoneServer.addresses()
            Kit.setIfChanged(phoneInfo, "PIN: " + com.copilot.amaze.web.PhoneServer.pin(host.engine) + "\n" +
                (if (addrs.isEmpty()) "No network yet: turn on the head unit's hotspot." else "Address: " + addrs.joinToString("  or  ")))
        }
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
}
