package com.copilot.amaze.ui

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.engine.Hub
import com.copilot.amaze.engine.Prefs
import com.copilot.amaze.engine.Store
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.ui.screens.DiagScreen
import com.copilot.amaze.ui.screens.HealthScreen
import com.copilot.amaze.ui.screens.Host
import com.copilot.amaze.ui.screens.OnboardingScreen
import com.copilot.amaze.ui.screens.Screen
import com.copilot.amaze.ui.screens.SettingsScreen
import com.copilot.amaze.ui.screens.ToolsScreen
import com.copilot.amaze.ui.screens.TripScreen
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.Chip
import com.copilot.amaze.ui.widgets.Kit
import com.copilot.amaze.ui.widgets.Tile
import java.io.File
import java.util.Locale
import kotlin.math.min

/**
 * The single activity: rail | (title + status) / screen, with the alert banner
 * and a snackbar on top. It only reads [Engine.snapshot] on a timer (5 Hz on
 * Drive, 2 Hz elsewhere) while visible; it never depends on the service object.
 * Night mode and size changes recolour/relayout in place (no recreation).
 */
class MainActivity : Activity(), Host, DriveView.Actions {
    override val activity: Activity get() = this
    override lateinit var engine: Engine

    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var rail: RailView
    private lateinit var titleView: TextView
    private lateinit var topBar: LinearLayout
    private lateinit var area: LinearLayout
    private lateinit var body: FrameLayout
    private lateinit var cluster: StatusCluster
    private lateinit var content: FrameLayout
    private lateinit var banner: BannerView
    private lateinit var snack: TextView

    private var current = 0
    private var onboarding = false
    private var drive: DriveView? = null
    private var screen: Screen? = null
    private var tick = 0
    private var resumed = false
    private var oledPage = 0
    private var pendingExport: Pair<String, String>? = null
    private var pendingLog: File? = null
    private var summaryDialog: Dialog? = null
    private var summaryRefresh: Runnable? = null

    private val refresh = object : Runnable {
        override fun run() {
            if (!resumed) return
            tick++
            update()
            main.postDelayed(this, 200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.copilot.amaze.core.Trace.log("LIFE", "activity create" + if (savedInstanceState != null) " (restored)" else "")
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        engine = Hub.engine(this)
        Ui.init(this)
        Ui.setFont(this, engine.prefs.getString("font"))
        refreshTheme()
        onboarding = !engine.prefs.onboarded
        current = savedInstanceState?.getInt("screen") ?: 0
        build()
        CopilotService.start(this)
        if (savedInstanceState == null) summaryWanted = intent?.getBooleanExtra(EXTRA_SUMMARY, false) == true
    }

    /** "Summary" on the pill: shown once the window is there. */
    private var summaryWanted = false

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        summaryWanted = intent?.getBooleanExtra(EXTRA_SUMMARY, false) == true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("screen", current)
    }

    override fun onResume() {
        super.onResume()
        com.copilot.amaze.core.Trace.log("LIFE", "activity resume")
        resumed = true
        engine.dashboardVisible = true
        hideSystemBars()
        CopilotService.start(this, CopilotService.ACTION_REFRESH)
        main.removeCallbacks(refresh)
        main.post(refresh)
        if (summaryWanted && !onboarding) main.post { if (resumed) openTripSummary() }
        summaryWanted = false
    }

    override fun onPause() {
        super.onPause()
        com.copilot.amaze.core.Trace.log("LIFE", "activity pause")
        resumed = false
        saveStyleTime()
        engine.dashboardVisible = false
        main.removeCallbacks(refresh)
    }

    override fun onDestroy() {
        summaryRefresh?.let { main.removeCallbacks(it) }
        summaryRefresh = null
        summaryDialog?.dismiss()
        summaryDialog = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Ui.init(this)
        refreshTheme()
        build()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (current != 0 || onboarding) {
            onboarding = false
            show(0)
        } else {
            moveTaskToBack(true)
        }
    }

    // ---------------------------------------------------------------- layout

    private fun build() {
        val p = Theme.p
        builtWith = p
        window.decorView.setBackgroundColor(p.bg)
        root = FrameLayout(this).apply { setBackgroundColor(p.bg) }
        val shell = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rail = RailView(this) { i ->
            onboarding = false
            show(i)
        }
        shell.addView(rail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        area = right
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar = top
        titleView = Kit.title(this, "")
        top.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cluster = StatusCluster(this) { tap ->
            when (tap) {
                StatusCluster.Tap.STOP_DEMO -> engine.stopDemo()
                StatusCluster.Tap.PHONE -> openPhoneSettings()
                StatusCluster.Tap.DIAG -> { onboarding = false; show(5) }
            }
        }
        top.addView(cluster, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        right.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(40)))

        body = FrameLayout(this)
        content = FrameLayout(this)
        body.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        banner = BannerView(this) { engine.dismissBanner() }.apply { visibility = View.GONE }
        body.addView(banner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        right.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Ui.dp(16) })
        shell.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        root.addView(shell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        snack = Kit.text(this, "", 18f, p.surface, Ui.medium, 3).apply {
            background = Kit.rounded(p.ink, 14f)
            val ph = Ui.dp(24)
            setPadding(ph, Ui.dp(14), ph, Ui.dp(14))
            visibility = View.GONE
            gravity = Gravity.CENTER
        }
        root.addView(snack, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = Ui.dp(32); leftMargin = Ui.dp(120); rightMargin = Ui.dp(24) })
        setContentView(root)
        show(current)
    }

    private fun show(i: Int) {
        current = i
        rail.selected = if (onboarding) -1 else i
        // Drive uses the whole height and draws its own margins and connection light. There the
        // banner covers the bottom bar, never the numbers the alert is about.
        val full = i == 0 && !onboarding
        val pad = if (full) 0 else Ui.dp(24)
        area.setPadding(pad, if (full) 0 else Ui.dp(16), pad, pad)
        topBar.visibility = if (full) View.GONE else View.VISIBLE
        (body.layoutParams as LinearLayout.LayoutParams).topMargin = if (full) 0 else Ui.dp(16)
        banner.heightDp = if (full) 74 else 88
        (banner.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = if (full) Gravity.BOTTOM else Gravity.TOP
            val m = if (full) Ui.dp(12) else 0
            setMargins(m, 0, m, m)
        }
        body.requestLayout()
        banner.requestLayout()
        content.removeAllViews()
        drive = null
        screen = null
        if (onboarding) {
            val s = OnboardingScreen(this) {
                engine.prefs.setOnboarded(true)
                onboarding = false
                show(0)
            }
            screen = s
            content.addView(s)
            titleView.text = ""
        } else if (i == 0) {
            val d = DriveView(this, this)
            d.oledPage = oledPage
            d.style = engine.prefs.dashStyle
            d.favourites = engine.prefs.dashFavourites
            drive = d
            content.addView(d, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            titleView.text = ""
        } else {
            val s: Screen = when (i) {
                1 -> TripScreen(this)
                2 -> HealthScreen(this)
                3 -> ToolsScreen(this)
                4 -> SettingsScreen(this) { onThemeSetting() }
                else -> DiagScreen(this)
            }
            screen = s
            content.addView(s)
            titleView.text = s.title
        }
        update(force = true)
    }

    private fun update(force: Boolean = false) {
        val s = engine.snapshot()
        refreshTheme(s)
        if (Theme.p !== builtWith) {
            build()
            return
        }
        countStyle(s)
        rail.settingsBadge = engine.updater.hasUpdate
        cluster.bind(s)
        banner.bind(s.app.banner)
        drive?.let {
            // A Settings pick shows at once, and a swipe on the dashboard is kept the same way
            it.style = engine.prefs.dashStyle
            it.bind(s)
        }
        if (force || tick % 2 == 0) screen?.bind(s)
    }

    override fun statusTapped(demoChip: Boolean) {
        if (demoChip) engine.stopDemo() else { onboarding = false; show(5) }
    }

    /** Theme or font changed in Settings: redraw everything in place. */
    private fun onThemeSetting() {
        refreshTheme()
        build()
    }

    /** The colours [build] used. The pill switches [Theme.p] too, so its change must not be missed here. */
    private var builtWith: com.copilot.amaze.ui.Palette? = null

    private fun refreshTheme(s: Snapshot = engine.snapshot()) {
        Theme.refresh(this, engine.prefs, engine.clock.read(), s.t?.illOn)
        applyDim()
    }

    /**
     * The optional night dimming of Settings: this window's own brightness, only with the
     * night colours. Some head units ignore it, so it is off unless chosen.
     */
    private fun applyDim() {
        val pct = engine.prefs.nightDim
        val want = if (Theme.p.night && pct > 0) pct / 100f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        val lp = window.attributes
        if (lp.screenBrightness != want) {
            lp.screenBrightness = want
            window.attributes = lp
        }
    }

    // ---------------------------------------------------------------- minutes per dashboard style

    private var styleMs = 0L
    private var styleName = ""
    private var styleAt = 0L

    /** Counts how long each style is used while really driving, to see which ones earn their place. */
    private fun countStyle(s: Snapshot) {
        val now = SystemClock.elapsedRealtime()
        val style = drive?.style
        val dt = now - styleAt
        styleAt = now
        if (style == null || !s.isDriving || s.demo) return
        if (style != styleName) {
            saveStyleTime()
            styleName = style
        }
        if (dt in 1..2_000) styleMs += dt
        if (styleMs >= 60_000) saveStyleTime()
    }

    private fun saveStyleTime() {
        if (styleMs > 0 && styleName.isNotEmpty()) {
            val key = Prefs.styleTimeKey(styleName)
            engine.prefs.putLong(key, (engine.prefs.getLong(key) ?: 0L) + styleMs)
        }
        styleMs = 0
    }

    private fun hideSystemBars() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                window.insetsController?.let {
                    it.hide(WindowInsets.Type.statusBars())
                    it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            } else {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            }
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- Host

    private val hideSnack = Runnable { snack.visibility = View.GONE }

    override fun toast(msg: String) {
        snack.text = msg
        snack.visibility = View.VISIBLE
        main.removeCallbacks(hideSnack)
        main.postDelayed(hideSnack, if (msg.length > 60) 4_000 else 2_500)
    }

    override fun command(button: ActionButton?, cmd: String, expect: ((Snapshot) -> Boolean)?): Boolean {
        return when (engine.send(cmd)) {
            Engine.Send.SENT -> { button?.pending(expect); true }
            Engine.Send.NOT_CONNECTED -> {
                button?.fail("Not connected")
                toast("The ESP32 is not connected")
                false
            }
            Engine.Send.DEMO -> {
                button?.done()
                toast("Demo drive: nothing is sent to the ESP32")
                false
            }
        }
    }

    private fun openPhoneSettings() {
        SettingsScreen.section = SettingsScreen.PHONE
        open(4)
    }

    override fun open(screen: Int) {
        onboarding = false
        show(screen)
    }

    override fun reopenOnboarding() {
        onboarding = true
        show(0)
    }

    override fun snapshot(): Snapshot = engine.snapshot()

    override fun shareText(subject: String, text: String) {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
        try { startActivity(Intent.createChooser(i, subject)) } catch (_: Exception) { toast("No app can share text on this device") }
    }

    override fun exportText(fileName: String, text: String) {
        pendingExport = fileName to text
        pendingLog = null
        createDocument(fileName, "text/plain")
    }

    private var welcomeDone: ((Boolean) -> Unit)? = null
    private var firmwarePicked: ((String, ByteArray) -> Unit)? = null

    override fun pickWelcomeSound(done: (Boolean) -> Unit) {
        welcomeDone = done
        if (!pickAudio(REQ_WELCOME, many = false)) { welcomeDone = null; done(false) }
    }

    private var soundsDone: ((List<Pair<android.net.Uri, String>>) -> Unit)? = null

    override fun pickSounds(many: Boolean, done: (List<Pair<android.net.Uri, String>>) -> Unit) {
        soundsDone = done
        if (!pickAudio(REQ_SOUNDS, many)) { soundsDone = null; done(emptyList()) }
    }

    private fun pickAudio(request: Int, many: Boolean): Boolean {
        for (action in listOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_GET_CONTENT)) {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many), request)
                return true
            } catch (_: Exception) {
            }
        }
        toast("This head unit has no file picker")
        return false
    }

    private fun nameOf(uri: android.net.Uri): String? = try {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) { null }

    override fun pickFirmwareFile(onPicked: (name: String, bytes: ByteArray) -> Unit) {
        firmwarePicked = onPicked
        val open = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        val get = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        for (i in listOf(open, get)) {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(i, REQ_FIRMWARE)
                return
            } catch (_: Exception) {
            }
        }
        firmwarePicked = null
        toast("This head unit has no file picker")
    }

    override fun exportLog() {
        val f = engine.logger.files().firstOrNull()
        if (f == null) {
            toast("No drive logs yet")
            return
        }
        pendingLog = f
        pendingExport = null
        createDocument(f.name, "application/octet-stream")
    }

    private fun createDocument(name: String, mime: String) {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_EXPORT)
        } catch (_: Exception) {
            toast("This head unit has no file picker")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SOUNDS) {
            val cb = soundsDone
            soundsDone = null
            val clip = data?.clipData
            val uris = if (resultCode != RESULT_OK) emptyList()
                else if (clip != null) (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
                else listOfNotNull(data?.data)
            cb?.invoke(uris.map { it to (nameOf(it) ?: "") })
            return
        }
        if (requestCode == REQ_WELCOME) {
            val cb = welcomeDone
            welcomeDone = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) { cb?.invoke(false); return }
            val name = nameOf(uri)
            Thread {
                val ok = engine.welcome.import(uri, name)
                main.post {
                    toast(if (ok) "Welcome sound saved" else "Could not read that file (max 20 MB)")
                    cb?.invoke(ok)
                }
            }.start()
            return
        }
        if (requestCode == REQ_FIRMWARE) {
            val cb = firmwarePicked
            firmwarePicked = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null || cb == null) return
            val name = nameOf(uri) ?: "firmware.bin"
            Thread {
                val cap = com.copilot.amaze.link.BundledFirmware.MAX_APP_SIZE + 1
                val bytes = try {
                    contentResolver.openInputStream(uri)?.use { inp ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (total < cap) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            val take = minOf(n, cap - total)
                            out.write(buf, 0, take)
                            total += take
                        }
                        out.toByteArray()
                    }
                } catch (_: Exception) {
                    null
                }
                main.post {
                    when {
                        bytes == null -> toast("Could not read that file")
                        bytes.size > com.copilot.amaze.link.BundledFirmware.MAX_APP_SIZE -> toast("File is too large for ESP32 firmware (max 3 MB)")
                        else -> cb(name, bytes)
                    }
                }
            }.start()
            return
        }
        if (requestCode != REQ_EXPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            val ok = try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    val text = pendingExport?.second
                    val log = pendingLog
                    if (text != null) out.write(text.toByteArray())
                    else log?.inputStream()?.use { it.copyTo(out) }
                }
                true
            } catch (_: Exception) {
                false
            }
            main.post { toast(if (ok) "Saved" else "Could not save the file") }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        CopilotService.start(this, CopilotService.ACTION_REFRESH)
    }

    // ---------------------------------------------------------------- Drive actions

    override fun oledNext() {
        val next = (oledPage + 1) % 3
        if (command(null, Commands.oledPage(next))) {
            oledPage = next
            drive?.oledPage = next
        }
    }

    override fun playDemo() {
        if (!engine.startDemo()) toast("Unplug the ESP32 to play the demo")
    }

    override fun allowUsb() {
        engine.askUsbPermission()
    }

    override fun dashStyleChanged(style: String) {
        engine.prefs.setDashStyle(style)
    }

    override fun dismissReport() {
        engine.dismissReport()
    }

    override fun openTripSummary() {
        engine.flushCurrentTrip()
        summaryRefresh?.let { main.removeCallbacks(it) }
        summaryDialog?.dismiss()

        val p = Theme.p
        val d = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.setWindowAnimations(0)
            window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setDimAmount(0.50f)
        }
        val card = Kit.card(this, padDp = 22)

        val header = Kit.row(this)
        val titleCol = Kit.col(this)
        val dlgTitle = Kit.title(this, "Trip Summary")
        val dlgSub = Kit.caption(this, "")
        titleCol.addView(dlgTitle)
        titleCol.addView(dlgSub, Kit.lp(topDp = 2))
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val syncChip = Chip(this)
        header.addView(syncChip, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
        card.addView(header)

        val tileGap = Ui.dp(10)
        val distanceT = Tile(this, "Distance", valueDp = 34f, heightDp = 100)
        val averageT = Tile(this, "Average", valueDp = 34f, heightDp = 100)
        val costT = Tile(this, "Fuel cost", valueDp = 34f, heightDp = 100)
        val fuelT = Tile(this, "Fuel used", valueDp = 34f, heightDp = 100)
        val durationT = Tile(this, "Duration", valueDp = 34f, heightDp = 100)
        val idleT = Tile(this, "Idle time", valueDp = 34f, heightDp = 100)
        val cutT = Tile(this, "Zero-fuel", valueDp = 34f, heightDp = 100)
        val maxEctT = Tile(this, "Max coolant", valueDp = 34f, heightDp = 100)
        val clutchT = Tile(this, "Clutch heat", valueDp = 34f, heightDp = 100)
        val tiles = listOf(distanceT, averageT, costT, fuelT, durationT, idleT, cutT, maxEctT, clutchT)
        val grid = GridLayout(this).apply { columnCount = 3; rowCount = 3 }
        tiles.forEachIndexed { idx, tile ->
            val col = idx % 3
            val row = idx / 3
            grid.addView(tile, GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(col, 1f)
                rowSpec = GridLayout.spec(row)
                setMargins(
                    if (col == 0) 0 else tileGap / 2,
                    if (row == 0) 0 else tileGap,
                    if (col == 2) 0 else tileGap / 2,
                    0
                )
            })
        }
        card.addView(grid, Kit.lp(topDp = 16))

        val emptyMsg = Kit.body(this, "No trip data recorded yet. Start driving to see live stats here.").apply {
            visibility = View.GONE
            setTextColor(p.ink3)
        }
        card.addView(emptyMsg, Kit.lp(topDp = 12))

        val smoothRow = Kit.row(this)
        val lugChip = Chip(this)
        val accelChip = Chip(this)
        val brakeChip = Chip(this)
        smoothRow.addView(lugChip)
        smoothRow.addView(accelChip, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 10))
        smoothRow.addView(brakeChip, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 10))
        card.addView(smoothRow, Kit.lp(topDp = 14))

        val actions = Kit.row(this).apply { gravity = Gravity.END }
        val pairBtn = ActionButton(this, "Pair phone", ActionButton.Style.SECONDARY, heightDp = 64).apply {
            onTap = { d.dismiss(); openPhoneSettings() }
        }
        val tripBtn = ActionButton(this, "Trip tab & Fill-up", ActionButton.Style.SECONDARY, heightDp = 64).apply {
            onTap = { d.dismiss(); open(1) }
        }
        val closeBtn = ActionButton(this, "Close", ActionButton.Style.PRIMARY, heightDp = 64).apply {
            onTap = { d.dismiss() }
        }
        actions.addView(pairBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        actions.addView(tripBtn, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
        actions.addView(closeBtn, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
        card.addView(actions, Kit.lp(topDp = 18))

        fun bindSummary() {
            val s = engine.snapshot()
            val t = s.t
            val tr = s.app.trip
            val curKm = t?.tripKm ?: s.app.currentTrip?.km ?: 0.0
            val curDur = tr.tripSeconds.takeIf { it > 0 } ?: (s.app.currentTrip?.durationS ?: 0.0)
            val hasCurrent = curKm >= 0.01 || curDur >= 5.0
            val lastSaved = s.app.lastDrive ?: s.app.tripHistory.firstOrNull()

            when {
                s.app.phoneLive -> syncChip.set("Ubiverse live sync", Chip.Kind.GOOD)
                s.app.phoneConnected > 0 -> syncChip.set("Phone connected", Chip.Kind.GOOD)
                s.app.phonePaired > 0 -> syncChip.set("Waiting for Wi-Fi", Chip.Kind.WARN)
                else -> syncChip.set("Ubiverse not paired", Chip.Kind.NEUTRAL)
            }
            pairBtn.visibility = if (s.app.phonePaired == 0) View.VISIBLE else View.GONE

            if (hasCurrent) {
                Kit.setIfChanged(dlgTitle, "Current Trip Summary (So Far)")
                val startWall = s.app.currentTrip?.startWallMs
                Kit.setIfChanged(dlgSub, buildString {
                    if (startWall != null && startWall > 0) append("Started ${Store.dateTime(startWall)} · ")
                    append("Saved locally · syncs live to Ubiverse")
                })
                grid.visibility = View.VISIBLE
                smoothRow.visibility = View.VISIBLE
                emptyMsg.visibility = View.GONE

                val km = t?.tripKm ?: s.app.currentTrip?.km
                val litres = t?.tripL ?: s.app.currentTrip?.litres
                val rs = t?.tripRs ?: s.app.currentTrip?.rupees
                val idleS = t?.idleS ?: s.app.currentTrip?.idleS
                val avg = s.tripAvgKml ?: s.app.currentTrip?.kml
                val cutPct = if (tr.movingSeconds > 30) (tr.cutMovingSeconds / tr.movingSeconds * 100) else s.app.currentTrip?.cutPct
                val maxEct = tr.maxCoolant ?: s.app.currentTrip?.maxCoolant ?: s.ect
                val clutch = t?.clutchKj ?: s.app.currentTrip?.clutchKj

                distanceT.set(Fmt.km(km), "km")
                averageT.set(Fmt.one(avg), "km/L")
                costT.set(Fmt.money(rs), "", if (km != null && km > 0.2 && rs != null) "${Fmt.RUPEE}${Fmt.one(rs / km)}/km" else "")
                fuelT.set(if (litres == null) Fmt.DASH else String.format(Locale.US, "%.2f", litres), "L")
                durationT.set(if (curDur > 0) Fmt.clock(curDur) else Fmt.DASH, "h:mm")
                idleT.set(idleS?.let { Fmt.duration(it) } ?: Fmt.DASH, "", if (tr.idleLitres > 0) "${String.format(Locale.US, "%.2f", tr.idleLitres)} L" else "")
                cutT.set(cutPct?.let { Fmt.int(it) } ?: Fmt.DASH, "%", t?.cutKm?.takeIf { it > 0 }?.let { "${Fmt.one(it)} km" } ?: "")
                maxEctT.set(Fmt.celsius(maxEct), "°C", "", Levels.coolantMax(maxEct))
                clutchT.set(Fmt.int(clutch), "kJ", if (km != null && km > 0.5 && clutch != null) "${Fmt.one(clutch / km)}/km" else "")

                lugChip.set("Lugging ${tr.lugging}", if (tr.lugging > 0) Chip.Kind.WARN else Chip.Kind.GOOD)
                accelChip.set("Harsh accel ${tr.harshAccel}", if (tr.harshAccel > 0) Chip.Kind.WARN else Chip.Kind.GOOD)
                brakeChip.set("Harsh braking ${tr.harshBrake}", if (tr.harshBrake > 0) Chip.Kind.WARN else Chip.Kind.GOOD)
            } else if (lastSaved != null) {
                Kit.setIfChanged(dlgTitle, "Last Saved Trip Summary")
                Kit.setIfChanged(dlgSub, "${Store.dateTime(lastSaved.startWallMs)} · Saved before shutdown")
                grid.visibility = View.VISIBLE
                smoothRow.visibility = View.GONE
                emptyMsg.visibility = View.GONE

                distanceT.set(Fmt.km(lastSaved.km), "km")
                averageT.set(Fmt.one(lastSaved.kml), "km/L")
                costT.set(Fmt.money(lastSaved.rupees), "", if (lastSaved.km > 0.2) "${Fmt.RUPEE}${Fmt.one(lastSaved.rupees / lastSaved.km)}/km" else "")
                fuelT.set(String.format(Locale.US, "%.2f", lastSaved.litres), "L")
                durationT.set(Fmt.clock(lastSaved.durationS), "h:mm")
                idleT.set(Fmt.duration(lastSaved.idleS))
                cutT.set(Fmt.int(lastSaved.cutPct), "%")
                maxEctT.set(Fmt.celsius(lastSaved.maxCoolant), "°C", "", Levels.coolantMax(lastSaved.maxCoolant))
                clutchT.set(Fmt.int(lastSaved.clutchKj), "kJ", if (lastSaved.km > 0.5) "${Fmt.one(lastSaved.clutchKj / lastSaved.km)}/km" else "")
            } else {
                Kit.setIfChanged(dlgTitle, "Trip Summary")
                Kit.setIfChanged(dlgSub, "Waiting for trip data")
                grid.visibility = View.GONE
                smoothRow.visibility = View.GONE
                emptyMsg.visibility = View.VISIBLE
            }
        }

        val scroll = ScrollView(this).apply { addView(card) }
        d.setContentView(scroll)
        bindSummary()
        val refresher = object : Runnable {
            override fun run() {
                if (summaryDialog === d && d.isShowing) {
                    bindSummary()
                    main.postDelayed(this, 1000)
                }
            }
        }
        summaryDialog = d
        summaryRefresh = refresher
        d.setOnDismissListener {
            main.removeCallbacks(refresher)
            if (summaryDialog === d) {
                summaryDialog = null
                summaryRefresh = null
            }
        }
        d.show()
        val dm = resources.displayMetrics
        d.window?.setLayout(min(Ui.dp(760), dm.widthPixels - Ui.dp(40)), ViewGroup.LayoutParams.WRAP_CONTENT)
        main.postDelayed(refresher, 1000)
    }

    companion object {
        /** Intent extra: open the trip summary ("Summary" on the pill). */
        const val EXTRA_SUMMARY = "summary"

        private const val REQ_EXPORT = 5001
        private const val REQ_WELCOME = 5002
        private const val REQ_FIRMWARE = 5003
        private const val REQ_SOUNDS = 5004
    }
}
