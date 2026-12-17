package com.copilot.amaze.ui

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.engine.Hub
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
import com.copilot.amaze.ui.widgets.Kit
import java.io.File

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
        Theme.refresh(this, engine.prefs)
        onboarding = !engine.prefs.onboarded
        current = savedInstanceState?.getInt("screen") ?: 0
        build()
        CopilotService.start(this)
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
    }

    override fun onPause() {
        super.onPause()
        com.copilot.amaze.core.Trace.log("LIFE", "activity pause")
        resumed = false
        engine.dashboardVisible = false
        main.removeCallbacks(refresh)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Ui.init(this)
        Theme.refresh(this, engine.prefs)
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
        window.decorView.setBackgroundColor(p.bg)
        root = FrameLayout(this).apply { setBackgroundColor(p.bg) }
        val shell = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rail = RailView(this) { i ->
            onboarding = false
            show(i)
        }
        shell.addView(rail, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dp(24)
            setPadding(pad, Ui.dp(16), pad, pad)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar = top
        titleView = Kit.title(this, "")
        top.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cluster = StatusCluster(this) { demoChip ->
            if (demoChip) engine.stopDemo() else { onboarding = false; show(5) }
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
        // On Drive the banner covers the trip strip, never the numbers the alert is about.
        (banner.layoutParams as FrameLayout.LayoutParams).gravity = if (i == 0 && !onboarding) Gravity.BOTTOM else Gravity.TOP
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
        if (Theme.refresh(this, engine.prefs)) {
            build()
            return
        }
        val s = engine.snapshot()
        rail.settingsBadge = engine.updater.hasUpdate
        cluster.bind(s)
        banner.bind(s.app.banner)
        drive?.let {
            // A Settings pick shows at once, and a swipe on the dashboard is kept the same way
            it.style = engine.prefs.dashStyle
            it.bind(s)
        }
        fitTopBar()
        if (force || tick % 2 == 0) screen?.bind(s)
    }

    /** Full-height dashboards (Telemetry) draw their own status lights, so the empty top row goes away. */
    private fun fitTopBar() {
        val full = drive?.fullHeight == true
        val vis = if (full) View.GONE else View.VISIBLE
        if (topBar.visibility != vis) {
            topBar.visibility = vis
            (body.layoutParams as LinearLayout.LayoutParams).topMargin = if (full) 0 else Ui.dp(16)
            body.requestLayout()
        }
    }

    override fun statusTapped(demoChip: Boolean) {
        if (demoChip) engine.stopDemo() else { onboarding = false; show(5) }
    }

    /** Theme or font changed in Settings: redraw everything in place. */
    private fun onThemeSetting() {
        Theme.refresh(this, engine.prefs)
        build()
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
        val open = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
        val get = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
        for (i in listOf(open, get)) {
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(i, REQ_WELCOME)
                return
            } catch (_: Exception) {
            }
        }
        welcomeDone = null
        toast("This head unit has no file picker")
        done(false)
    }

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
        if (requestCode == REQ_WELCOME) {
            val cb = welcomeDone
            welcomeDone = null
            val uri = data?.data
            if (resultCode != RESULT_OK || uri == null) { cb?.invoke(false); return }
            val name = try {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (_: Exception) { null }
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
            val name = try {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (_: Exception) { null } ?: "firmware.bin"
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

    private companion object {
        const val REQ_EXPORT = 5001
        const val REQ_WELCOME = 5002
        const val REQ_FIRMWARE = 5003
    }
}
