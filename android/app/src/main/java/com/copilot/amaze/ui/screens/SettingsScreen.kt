package com.copilot.amaze.ui.screens

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R
import com.copilot.amaze.data.AppPrefs
import com.copilot.amaze.overlay.OverlayController
import com.copilot.amaze.proto.Proto
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.SegmentedControl
import com.copilot.amaze.ui.ToggleView
import com.copilot.amaze.ui.Ui

/** Settings (§9.8): two-pane section list + rows; ESP32-backed rows echo via CONFIG. */
class SettingsScreen(context: Context) : ScreenHost(context, "Settings") {
    private val sectionList: LinearLayout
    private val sectionBody: LinearLayout
    private val sections = listOf("Car", "Inputs fitted", "Alerts", "Overlay", "Logging", "Display", "Advanced", "App")
    private var selectedSection = 0
    private var lastSnapshot: Snapshot? = null
    private var service: CopilotService? = null
    private val pendingButtons = mutableMapOf<String, ScreenKit.Feedback>()
    private var advancedExpanded = false

    init {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        sectionList = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                Ui.dimen(context, R.dimen.space_48) * 5,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(0, 0, Ui.dimen(context, R.dimen.space_16), 0)
        }
        sections.forEachIndexed { index, name ->
            val item = Ui.text(context, name, 20f, R.color.ink2).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = Ui.dimen(context, R.dimen.touch_min)
                setPadding(Ui.dimen(context, R.dimen.space_16), 0, Ui.dimen(context, R.dimen.space_16), 0)
                setOnClickListener { selectSection(index) }
                tag = "section_$index"
            }
            sectionList.addView(item)
        }
        val (scroll, sectionScrollContent) = ScreenKit.scrollPage(context)
        sectionBody = sectionScrollContent
        val rightScroll = scroll
        val rightWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            addView(rightScroll)
        }
        row.addView(sectionList)
        row.addView(rightWrap)
        body.addView(row)
        selectSection(0)
    }

    private fun selectSection(index: Int) {
        selectedSection = index
        for (i in 0 until sectionList.childCount) {
            val child = sectionList.getChildAt(i) as? TextView ?: continue
            val selected = i == index
            child.background = if (selected) Ui.roundedFill(context, R.color.accent_tint, 16f) else null
            child.setTextColor(Ui.color(context, if (selected) R.color.accent else R.color.ink2))
        }
        sectionBody.removeAllViews()
        when (index) {
            0 -> buildCarSection()
            1 -> buildInputsSection()
            2 -> buildAlertsSection()
            3 -> buildOverlaySection()
            4 -> buildLoggingSection()
            5 -> buildDisplaySection()
            6 -> buildAdvancedSection()
            else -> buildAppSection()
        }
    }

    private fun buildCarSection() {
        val config = lastSnapshot?.config
        val mass = config?.optDouble("mass", 1050.0) ?: 1050.0
        val people = ((mass - 975.0) / 75.0).toInt().coerceIn(1, 5)
        sectionBody.addView(sectionTitle("Car"))
        sectionBody.addView(Ui.text(context, "People in car", 20f, R.color.ink))
        sectionBody.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_8)))
        val peopleRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        (1..5).forEach { n ->
            val btn = Ui.button(context, n.toString(), primary = n == people).apply {
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = 0; weight = 1f
                    if (n > 1) leftMargin = Ui.dimen(context, R.dimen.space_8)
                }
                setOnClickListener {
                    if (locked()) return@setOnClickListener
                    val newMass = 975.0 + 75.0 * n
                    sendSet("mass", newMass, this)
                    selectSection(0)
                }
            }
            peopleRow.addView(btn)
        }
        sectionBody.addView(peopleRow)
        sectionBody.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        sectionBody.addView(
            numericRow("Fuel price", "₹/L", configValue("price"), 50.0, 200.0) { v ->
                sendSet("price", v, null)
            }
        )
        sectionBody.addView(
            Ui.row(context, "Fuel correction", configValue("fuel_cal"), "Set by the fill-up wizard on the Trip screen")
        )
        sectionBody.addView(
            numericRow("Speed correction", "speed_cal", configValue("speed_cal"), 0.8, 1.2) { v ->
                sendSet("speed_cal", v, null)
            }
        )
        sectionBody.addView(
            numericRow("Redline", "rpm", configValue("redline"), 4000.0, 8000.0) { v ->
                sendSet("redline", v, null)
            }
        )
    }

    private fun sectionTitle(text: String): TextView =
        Ui.text(context, text, 24f, R.color.ink, bold = true)

    private fun configValue(key: String): String {
        val config = lastSnapshot?.config ?: return "--"
        if (!config.has(key)) return "--"
        return config.optString(key)
    }

    private fun locked(): Boolean {
        val driving = ScreenKit.isDriving(lastSnapshot)
        if (driving) ScreenKit.showLockedToast(context)
        return driving
    }

    private fun sendSet(key: String, value: Number, button: TextView?) {
        val svc = service ?: return
        button?.let { pendingButtons[key] = ScreenKit.Feedback(context, it).apply { begin() } }
        svc.sendJson(Proto.cmdSet(key, value))
    }


    private fun buildInputsSection() {
        val config = lastSnapshot?.config
        sectionBody.addView(sectionTitle("Inputs fitted"))
        sectionBody.addView(
            toggleRow("Handbrake sensor", "Check polarity first", config?.optInt("hb", 0) == 1) { on ->
                sendSet("handbrake", if (on) 1 else 0, null)
            }
        )
        sectionBody.addView(
            toggleRow("Headlight dimming", "Dims the OLED when headlights are on", config?.optInt("ill", 0) == 1) { on ->
                sendSet("ill_dim", if (on) 1 else 0, null)
            }
        )
        sectionBody.addView(
            toggleRow("Buzzer", "Local ESP32 buzzer for critical alerts", config?.optInt("buzzer", 1) == 1) { on ->
                sendSet("buzzer", if (on) 1 else 0, null)
            }
        )
        sectionBody.addView(
            toggleRow("CAN sniffer", "Needs Restart ESP32 to take effect", config?.optInt("can", 0) == 1) { on ->
                sendSet("can_sniff", if (on) 1 else 0, null)
            }
        )
    }

    private fun buildAlertsSection() {
        val prefs = service?.prefs() ?: AppPrefs(context)
        sectionBody.addView(sectionTitle("Alerts"))
        sectionBody.addView(Ui.label(context, "VOICE LEVEL"))
        sectionBody.addView(SegmentedControl(context).apply {
            setItems(
                listOf("All", "Driving + safety", "Safety only"),
                when (prefs.voiceLevel) {
                    "all" -> 0
                    "safety" -> 2
                    else -> 1
                }
            )
            onSelect = { index, _ ->
                prefs.voiceLevel = when (index) {
                    0 -> "all"
                    2 -> "safety"
                    else -> "driving"
                }
            }
        })
        sectionBody.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        sectionBody.addView(Ui.label(context, "ALERT SOUND CHANNEL"))
        sectionBody.addView(SegmentedControl(context).apply {
            setItems(
                listOf("Navigation", "Alarm", "Media"),
                when (prefs.alertChannel) {
                    "alarm" -> 1
                    "media" -> 2
                    else -> 0
                }
            )
            onSelect = { index, _ ->
                prefs.alertChannel = when (index) {
                    1 -> "alarm"
                    2 -> "media"
                    else -> "navigation"
                }
            }
        })
        sectionBody.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        sectionBody.addView(Ui.label(context, "VOLUME BOOST"))
        sectionBody.addView(SegmentedControl(context).apply {
            setItems(listOf("0 %", "+25 %", "+50 %"), when (prefs.volumeBoostPercent) {
                25 -> 1
                50 -> 2
                else -> 0
            })
            onSelect = { index, _ ->
                prefs.volumeBoostPercent = when (index) {
                    1 -> 25
                    2 -> 50
                    else -> 0
                }
            }
        })
        sectionBody.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        val testRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        testRow.addView(Ui.button(context, "Test sounds", primary = false).apply {
            setOnClickListener {
                com.copilot.amaze.audio.ChimeSynth.NAMES.forEachIndexed { i, name ->
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        service?.testChime(name)
                    }, (i * 900).toLong())
                }
            }
        })
        testRow.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_16)))
        testRow.addView(Ui.button(context, "Test voice", primary = false).apply {
            setOnClickListener { service?.testSpeech() }
        })
        sectionBody.addView(testRow)
    }


    private fun buildOverlaySection() {
        val prefs = service?.prefs() ?: AppPrefs(context)
        sectionBody.addView(sectionTitle("Overlay"))
        sectionBody.addView(
            toggleRow("Floating pill", "Shows over Android Auto", prefs.pillEnabled) { on ->
                prefs.pillEnabled = on
                if (!on) OverlayController.hidePill(context)
            }
        )
        sectionBody.addView(
            toggleRow("Compact by default", "Gear and coolant only", prefs.pillCompactDefault) { on ->
                prefs.pillCompactDefault = on
            }
        )
        sectionBody.addView(Ui.button(context, "Reset pill position", primary = false).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = Ui.dimen(context, R.dimen.space_16)
            }
            setOnClickListener { OverlayController.resetPosition(context, prefs) }
        })
    }

    private fun buildLoggingSection() {
        val prefs = service?.prefs() ?: AppPrefs(context)
        sectionBody.addView(sectionTitle("Logging"))
        sectionBody.addView(Ui.label(context, "LOG DRIVES"))
        sectionBody.addView(SegmentedControl(context).apply {
            setItems(
                listOf("Off", "Events only", "Full"),
                when (prefs.logMode) {
                    "off" -> 0
                    "events" -> 1
                    else -> 2
                }
            )
            onSelect = { index, _ ->
                val mode = when (index) {
                    0 -> "off"
                    1 -> "events"
                    else -> "full"
                }
                prefs.logMode = mode
                val svc = service
                if (svc != null) {
                    svc.sessionLogger().mode = mode
                    val wanted = if (mode == "full") 1 else 0
                    val current = lastSnapshot?.imuOut
                    if (current != null && current != wanted) {
                        svc.sendJson(Proto.cmdSet("imu_out", wanted))
                    }
                }
            }
        })
        sectionBody.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        val usedMb = (service?.sessionLogger()?.totalBytes() ?: 0L) / (1024 * 1024)
        sectionBody.addView(Ui.row(context, "Log storage used", "$usedMb MB"))
        sectionBody.addView(
            numericRow("Storage cap", "MB", prefs.logCapMb.toString(), 100.0, 4096.0) { v ->
                prefs.logCapMb = v.toLong()
            }
        )
        sectionBody.addView(Ui.button(context, "Delete all logs", primary = false, danger = true).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = Ui.dimen(context, R.dimen.space_16)
            }
            setOnClickListener {
                if (locked()) return@setOnClickListener
                ScreenKit.confirmDialog(
                    context,
                    title = "Delete all logs?",
                    message = "All recorded drives from this device are deleted.",
                    confirmLabel = "Delete all",
                    danger = true
                ) {
                    service?.sessionLogger()?.deleteAll()
                    selectSection(4)
                }
            }
        })
    }

    private fun buildDisplaySection() {
        val prefs = service?.prefs() ?: AppPrefs(context)
        sectionBody.addView(sectionTitle("Display"))
        sectionBody.addView(Ui.label(context, "THEME"))
        sectionBody.addView(SegmentedControl(context).apply {
            setItems(
                listOf("Auto", "Light", "Dark"),
                when (prefs.themeMode) {
                    "light" -> 1
                    "dark" -> 2
                    else -> 0
                }
            )
            onSelect = { index, _ ->
                prefs.themeMode = when (index) {
                    1 -> "light"
                    2 -> "dark"
                    else -> "auto"
                }
                applyThemeMode()
            }
        })
        sectionBody.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        sectionBody.addView(Ui.label(context, "FOCUS PANEL"))
        sectionBody.addView(SegmentedControl(context).apply {
            setItems(
                listOf("Auto", "Always efficiency"),
                if (prefs.alwaysEfficiency) 1 else 0
            )
            onSelect = { index, _ -> prefs.alwaysEfficiency = index == 1 }
        })
    }

    private fun applyThemeMode() {
        val activity = context as? android.app.Activity ?: return
        val mode = (service?.prefs() ?: AppPrefs(context)).themeMode
        val night = when (mode) {
            "dark" -> true
            "light" -> false
            else -> (activity.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        val flags = android.content.res.Configuration().apply {
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (night) android.content.res.Configuration.UI_MODE_NIGHT_YES
                else android.content.res.Configuration.UI_MODE_NIGHT_NO
        }
        activity.resources.updateConfiguration(flags, activity.resources.displayMetrics)
        activity.recreate()
    }


    private fun buildAdvancedSection() {
        sectionBody.addView(sectionTitle("Advanced"))
        sectionBody.addView(Ui.chip(context, "For tuning from logs", "warn"))
        sectionBody.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        if (!advancedExpanded) {
            sectionBody.addView(Ui.button(context, "Show thresholds", primary = false).apply {
                setOnClickListener {
                    if (locked()) return@setOnClickListener
                    advancedExpanded = true
                    selectSection(6)
                }
            })
            return
        }
        val defaults = linkedMapOf<String, Triple<String, String, Pair<Double, Double>>>(
            "road_thr" to Triple("Road threshold", "g", 0.0 to 1.0),
            "road_thr_kmh" to Triple("Road threshold per km/h", "g", 0.0 to 0.05),
            "scrape_thr" to Triple("Scrape threshold", "", 0.0 to 2.0),
            "rb_drop" to Triple("Rollback drop", "g", 0.01 to 0.3),
            "rb_hold_ms" to Triple("Rollback hold", "ms", 50.0 to 1000.0),
            "ac_delta" to Triple("AC delta", "°C", 1.0 to 10.0),
            "ac_vent_max" to Triple("AC vent max", "°C", 5.0 to 25.0),
            "ac_cabin_min" to Triple("AC cabin min", "°C", 15.0 to 35.0),
            "brake_k1" to Triple("Brake K1", "", 0.0 to 0.001),
            "brake_k2" to Triple("Brake K2", "", 0.0 to 0.05),
            "latency_ms" to Triple("IMU latency", "ms", 0.0 to 1000.0),
            "wheel_r" to Triple("Wheel radius", "m", 0.2 to 0.4)
        )
        val config = lastSnapshot?.config
        val thr = config?.optJSONObject("thr")
        defaults.forEach { (key, spec) ->
            val current = thr?.optDouble(key, Double.NaN) ?: config?.optDouble(key, Double.NaN) ?: Double.NaN
            val valueText = if (current.isNaN()) "--" else current.toString()
            sectionBody.addView(
                numericRow(spec.first, spec.second, valueText, spec.third.first, spec.third.second) { v ->
                    sendSet(key, v, null)
                }
            )
        }
        listOf("axis_fwd", "axis_left", "axis_up").forEach { key ->
            sectionBody.addView(
                numericRow(key.replace('_', ' ').uppercase(), "code", config?.optInt(key, -1)?.toString() ?: "--", 0.0, 5.0) { v ->
                    sendSet(key, v.toInt(), null)
                }
            )
        }
        sectionBody.addView(
            Ui.row(
                context,
                "ELM327 MAC",
                config?.optString("elm_mac", "")?.ifBlank { "By name (OBDII)" } ?: "--",
                "Saved address; empty means connect by name"
            )
        )
        sectionBody.addView(
            Ui.text(context, "Defaults: road 0.18 g · scrape 0.5 · rb_drop 0.06 g · ac_delta 4 °C · brake_k1 0.00019 · brake_k2 0.004 · latency 200 ms · wheel_r 0.29 m", 15f, R.color.ink3)
        )
    }


    private fun buildAppSection() {
        sectionBody.addView(sectionTitle("App"))
        sectionBody.addView(Ui.row(context, "Version", "1.0"))
        sectionBody.addView(Ui.button(context, "Open onboarding again", primary = false).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = Ui.dimen(context, R.dimen.space_16)
            }
            setOnClickListener {
                (context as? com.copilot.amaze.ui.MainActivity)?.reopenOnboarding()
            }
        })
        sectionBody.addView(Ui.button(context, "Quit app", primary = false, danger = true).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = Ui.dimen(context, R.dimen.space_16)
            }
            setOnClickListener {
                ScreenKit.confirmDialog(
                    context,
                    title = "Quit Co-Pilot?",
                    message = "The service stops and heartbeats stop, so the ESP32 buzzer takes over critical alerts.",
                    confirmLabel = "Quit",
                    danger = true
                ) {
                    val prefs = service?.prefs() ?: AppPrefs(context)
                    prefs.quitRequested = true
                    CopilotService.quit(context)
                    (context as? android.app.Activity)?.finish()
                }
            }
        })
    }

    private fun numericRow(title: String, unit: String, valueText: String, min: Double, max: Double, onValue: (Double) -> Unit): LinearLayout {
        val row = Ui.row(context, title, valueText, if (unit.isBlank()) null else unit)
        row.setOnClickListener {
            if (locked()) return@setOnClickListener
            val initial = valueText.toDoubleOrNull()
            ScreenKit.numericKeypad(context, title, initial, min, max, unit) { v -> onValue(v) }
        }
        return row
    }

    private fun toggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dimen(context, R.dimen.touch_min)
        }
        val left = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        left.addView(Ui.text(context, title, 20f, R.color.ink))
        left.addView(Ui.text(context, subtitle, 15f, R.color.ink3))
        row.addView(left)
        val toggle = ToggleView(context).apply {
            this.checked = checked
            this.onChange = { on -> onChange(on) }
        }
        row.addView(toggle)
        row.setOnClickListener {
            if (locked()) return@setOnClickListener
            toggle.checked = !toggle.checked
            onChange(toggle.checked)
        }
        return row
    }

    fun bind(snapshot: Snapshot?, service: CopilotService?) {
        updateStatus(snapshot)
        lastSnapshot = snapshot
        this.service = service
        val replied = snapshot?.config != null
        pendingButtons.values.forEach { it.onSnapshot(replied) }
        pendingButtons.entries.removeIf { !it.value.isPending() }
    }

    fun release() {
        pendingButtons.values.forEach { it.release() }
        pendingButtons.clear()
    }
}

