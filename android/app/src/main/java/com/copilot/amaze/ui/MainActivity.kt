package com.copilot.amaze.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.copilot.amaze.R
import com.copilot.amaze.data.AppPrefs
import com.copilot.amaze.proto.Proto
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.service.CopilotServiceStarter
import com.copilot.amaze.state.AlertSnapshot
import com.copilot.amaze.state.FocusMode
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.screens.DiagScreen
import com.copilot.amaze.ui.screens.HealthScreen
import com.copilot.amaze.ui.screens.OnboardingScreen
import com.copilot.amaze.ui.screens.SettingsScreen
import com.copilot.amaze.ui.screens.ToolsScreen
import com.copilot.amaze.ui.screens.TripScreen
import java.util.Locale

/**
 * Single landscape activity: 96 dp rail + content. The service owns all data
 * (and the floating pill); this shell only renders snapshots and forwards commands.
 * Theme: Light/Dark force the colors through an override configuration (a switch
 * restarts the activity once, on the user's tap); Auto follows the head unit's
 * day/night and rebuilds the views in place when that flips, without a restart.
 */
class MainActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var rail: LinearLayout
    private lateinit var contentHost: FrameLayout
    private lateinit var banner: LinearLayout
    private lateinit var bannerText: TextView
    private lateinit var bannerIcon: ImageView
    private lateinit var prefs: AppPrefs

    private val navItems = listOf(
        NavItem("Drive", R.drawable.ic_drive),
        NavItem("Trip", R.drawable.ic_trip),
        NavItem("Health", R.drawable.ic_health),
        NavItem("Tools", R.drawable.ic_tools),
        NavItem("Settings", R.drawable.ic_settings),
        NavItem("Diag", R.drawable.ic_diag)
    )
    private val navViews = mutableListOf<Pair<ImageView, TextView>>()

    private var currentScreen = 0
    private var onboardingShown = false
    private var bannerAlert: AlertSnapshot? = null
    private var bannerShownAtMs: Long = 0
    private var statusEspDot: View? = null
    private var statusObdDot: View? = null
    private var statusImuDot: View? = null
    private var statusRecDot: View? = null
    private var statusObdText: TextView? = null
    private var serviceHooked: CopilotService? = null
    private var oledPage = 0
    private var lastSnapshot: Snapshot? = null
    private var lastAlertId: String? = null
    private var lastAlertReceivedMs: Long = 0

    private data class NavItem(val label: String, val iconRes: Int)

    private val snapshotListener: (Snapshot) -> Unit = { snapshot -> onSnapshot(snapshot) }
    private var resumed = false
    private var themeLabel: TextView? = null
    private var appliedNightBits = 0

    /** Until the service exists (first run, after Quit), keep trying to subscribe. */
    private val hookRetry = object : Runnable {
        override fun run() {
            if (hookService()) return
            mainHandler.postDelayed(this, 500L)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        ThemeManager.overrideConfiguration(AppPrefs(newBase).themeMode)?.let { applyOverrideConfiguration(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = AppPrefs(this)
        appliedNightBits = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        buildShell()
        setContentView(root)
        if (!prefs.onboardingDone) {
            showOnboarding()
        } else {
            showScreen(savedInstanceState?.getInt(KEY_SCREEN, 0) ?: 0)
        }
        CopilotServiceStarter.start(this)
        hookService()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SCREEN, currentScreen)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (!hookService()) {
            mainHandler.removeCallbacks(hookRetry)
            mainHandler.post(hookRetry)
        }
        serviceHooked?.setDashboardVisible(true)
        CopilotService.latestSnapshot?.let { onSnapshot(it) }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        mainHandler.removeCallbacks(hookRetry)
        // The service shows the pill once the dashboard is off screen.
        CopilotService.instance?.setDashboardVisible(false)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        serviceHooked?.removeSnapshotListener(snapshotListener)
        serviceHooked = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night != appliedNightBits) {
            // Auto theme and the head unit switched day/night (often with the headlights).
            // Rebuild the views in place with the other colors: no activity restart, no flash.
            appliedNightBits = night
            rebuildInPlace()
            return
        }
        lastSnapshot?.let { onSnapshot(it) }
    }

    @Deprecated("Activity API")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        CopilotService.instance?.onLocationPermissionChanged()
        // Refresh the checklist at once instead of waiting for the next update.
        (currentContentView as? OnboardingScreen)?.bind(CopilotService.latestSnapshot, CopilotService.instance)
    }

    private fun rebuildInPlace() {
        val wasOnboarding = onboardingShown
        val bannerWas = bannerAlert
        navViews.clear()
        buildShell()
        setContentView(root)
        if (wasOnboarding) showOnboarding() else showScreen(currentScreen)
        bannerWas?.let { showBanner(it) }
        CopilotService.instance?.onPillSettingsChanged()
        lastSnapshot?.let { onSnapshot(it) }
    }

    /** Called from the rail toggle and from Settings. */
    fun applyTheme(mode: String) {
        if (prefs.themeMode == mode) return
        prefs.themeMode = mode
        CopilotService.instance?.onPillSettingsChanged()
        recreate()
    }

    private fun buildShell() {
        root = FrameLayout(this).apply {
            setBackgroundColor(Ui.color(this@MainActivity, R.color.bg))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val shellRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        rail = buildRail()
        contentHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            val pad = Ui.dimen(this@MainActivity, R.dimen.space_24)
            setPadding(pad, pad, pad, pad)
        }
        shellRow.addView(rail)
        shellRow.addView(contentHost)
        root.addView(shellRow)
        root.addView(buildBanner())
    }

    private fun buildRail(): LinearLayout {
        val railView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.roundedStroke(this@MainActivity, R.color.surface, R.color.line, 0f)
            layoutParams = LinearLayout.LayoutParams(
                Ui.dimen(this@MainActivity, R.dimen.rail_width),
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(0, Ui.dimen(this@MainActivity, R.dimen.space_8), 0, Ui.dimen(this@MainActivity, R.dimen.space_8))
        }
        navItems.forEachIndexed { index, item ->
            val cell = railCell { showScreen(index) }
            val icon = ImageView(this).apply {
                setImageResource(item.iconRes)
                val s = Ui.dimen(this@MainActivity, R.dimen.space_32)
                layoutParams = LinearLayout.LayoutParams(s, s).apply { gravity = Gravity.CENTER_HORIZONTAL }
                contentDescription = item.label
            }
            val label = Ui.text(this, item.label, 13f, R.color.ink2, bold = true).apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            cell.addView(icon)
            cell.addView(label)
            navViews += icon to label
            railView.addView(cell)
        }
        // Quick day/night switch: one tap, no menu, reachable while driving.
        val themeCell = railCell {
            applyTheme(ThemeManager.next(prefs.themeMode))
        }
        val themeIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_theme)
            setColorFilter(Ui.color(this@MainActivity, R.color.ink2))
            val s = Ui.dimen(this@MainActivity, R.dimen.space_32)
            layoutParams = LinearLayout.LayoutParams(s, s).apply { gravity = Gravity.CENTER_HORIZONTAL }
            contentDescription = "Theme"
        }
        val label = Ui.text(this, ThemeManager.label(prefs.themeMode), 13f, R.color.ink2, bold = true).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        themeLabel = label
        themeCell.addView(themeIcon)
        themeCell.addView(label)
        railView.addView(themeCell)
        return railView
    }

    /**
     * Rail cells share the height: 7 cells fit a 600 dp head unit at ≥ 72 dp each
     * (the spec's minimum touch target) and grow to 88 dp on taller screens.
     */
    private fun railCell(onTap: () -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = Ui.dimen(this@MainActivity, R.dimen.touch_min)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            val m = Ui.dimen(this@MainActivity, R.dimen.space_8)
            setMargins(m, Ui.dimen(this@MainActivity, R.dimen.space_4), m, Ui.dimen(this@MainActivity, R.dimen.space_4))
        }
        isClickable = true
        setOnClickListener { onTap() }
    }


    private fun buildBanner(): LinearLayout {
        val bannerView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            val padH = Ui.dimen(this@MainActivity, R.dimen.space_24)
            setPadding(padH, 0, padH, 0)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dimen(this@MainActivity, R.dimen.banner_height)
            ).apply {
                gravity = Gravity.TOP
                leftMargin = Ui.dimen(this@MainActivity, R.dimen.rail_width) +
                    Ui.dimen(this@MainActivity, R.dimen.space_24)
                rightMargin = Ui.dimen(this@MainActivity, R.dimen.space_24)
                topMargin = Ui.dimen(this@MainActivity, R.dimen.space_48)
            }
            setOnClickListener { hideBanner() }
        }
        bannerIcon = ImageView(this).apply {
            val s = Ui.dimen(this@MainActivity, R.dimen.space_32)
            layoutParams = LinearLayout.LayoutParams(s, s)
        }
        bannerText = Ui.text(this, "", 22f, R.color.ink).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = Ui.dimen(this@MainActivity, R.dimen.space_16)
                rightMargin = Ui.dimen(this@MainActivity, R.dimen.space_16)
            }
        }
        val close = Ui.text(this, "✕", 20f, R.color.ink2, bold = true).apply {
            gravity = Gravity.CENTER
            minimumWidth = Ui.dimen(this@MainActivity, R.dimen.space_48)
            minimumHeight = Ui.dimen(this@MainActivity, R.dimen.space_48)
            setOnClickListener { hideBanner() }
        }
        bannerView.addView(bannerIcon)
        bannerView.addView(bannerText)
        bannerView.addView(close)
        banner = bannerView
        return bannerView
    }

    private fun refreshNavSelection() {
        navViews.forEachIndexed { index, (icon, label) ->
            val selected = index == currentScreen && !onboardingShown
            val cell = icon.parent as? ViewGroup
            cell?.background = if (selected) {
                Ui.roundedFill(this, R.color.accent_tint, 16f)
            } else null
            icon.setColorFilter(Ui.color(this, if (selected) R.color.accent else R.color.ink2))
            label.setTextColor(Ui.color(this, if (selected) R.color.accent else R.color.ink2))
        }
    }

    private fun showScreen(index: Int) {
        currentScreen = index
        onboardingShown = false
        refreshNavSelection()
        contentHost.removeAllViews()
        val service = CopilotService.instance
        val view: View = when (index) {
            0 -> DriveView(this).apply { bind(CopilotService.latestSnapshot, service?.appSideState(), oledPage) }
            1 -> TripScreen(this).apply { bind(CopilotService.latestSnapshot, service) }
            2 -> HealthScreen(this).apply { bind(CopilotService.latestSnapshot, service) }
            3 -> ToolsScreen(this).apply { bind(CopilotService.latestSnapshot, service) }
            4 -> SettingsScreen(this).apply { bind(CopilotService.latestSnapshot, service) }
            else -> DiagScreen(this).apply { bind(CopilotService.latestSnapshot, service) }
        }
        contentHost.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        attachSnapshotTarget(view)
    }

    private fun attachSnapshotTarget(view: View) {
        // Always: updates must go to the screen on show, not to the one it replaced.
        currentContentView = view
    }

    private var currentContentView: View? = null

    private fun showOnboarding() {
        onboardingShown = true
        refreshNavSelection()
        contentHost.removeAllViews()
        val screen = OnboardingScreen(this).apply {
            onDone = {
                prefs.onboardingDone = true
                showScreen(0)
            }
            onOpenDiag = { showScreen(5) }
        }
        contentHost.addView(
            screen,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        currentContentView = screen
        screen.bind(CopilotService.latestSnapshot, CopilotService.instance)
    }

    fun reopenOnboarding() {
        showOnboarding()
    }


    /** Subscribes to the running service; false if it isn't up yet. */
    private fun hookService(): Boolean {
        val service = CopilotService.instance ?: return false
        if (serviceHooked === service) return true
        serviceHooked?.removeSnapshotListener(snapshotListener)
        serviceHooked = service
        service.addSnapshotListener(snapshotListener)
        if (resumed) service.setDashboardVisible(true)
        // Screens built before the service existed hold a null service: rebuild the visible one.
        if (onboardingShown) showOnboarding() else showScreen(currentScreen)
        CopilotService.latestSnapshot?.let { onSnapshot(it) }
        return true
    }

    private fun onSnapshot(snapshot: Snapshot) {
        if (isFinishing || isDestroyed) return
        lastSnapshot = snapshot
        val service = CopilotService.instance
        // Focus mode is updated by the service; mirror it onto the Drive view.
        (currentContentView as? DriveView)?.setFocusMode(service?.focusMode()?.mode ?: FocusMode.EFFICIENCY)
        when (val view = currentContentView) {
            is DriveView -> view.bind(snapshot, service?.appSideState(), oledPage)
            is TripScreen -> view.bind(snapshot, service)
            is HealthScreen -> view.bind(snapshot, service)
            is ToolsScreen -> view.bind(snapshot, service)
            is SettingsScreen -> view.bind(snapshot, service)
            is DiagScreen -> view.bind(snapshot, service)
            is OnboardingScreen -> view.bind(snapshot, service)
        }
        updateBannerFromSnapshot(snapshot)
        updateStatusCluster(snapshot)
    }

    private fun updateBannerFromSnapshot(snapshot: Snapshot) {
        val latest = snapshot.alerts.lastOrNull() ?: run {
            if (bannerAlert != null && snapshot.nowElapsedMs - bannerShownAtMs > alertLifetimeMs(bannerAlert!!.priority)) hideBanner()
            return
        }
        val isNew = latest.receivedElapsedMs != lastAlertReceivedMs || latest.id != lastAlertId ||
            latest.receivedElapsedMs != bannerAlert?.receivedElapsedMs
        if (isNew && latest.audio) {
            showBanner(latest)
        }
        lastAlertId = latest.id
        lastAlertReceivedMs = latest.receivedElapsedMs
        val current = bannerAlert ?: return
        // Every banner times out (P1 after 15 s, P2/P3 after 6 s); a tap closes it sooner.
        if (snapshot.nowElapsedMs - bannerShownAtMs > alertLifetimeMs(current.priority)) {
            hideBanner()
        }
    }

    private fun alertLifetimeMs(priority: Int): Long = when (priority) {
        1 -> 15_000L
        else -> 6_000L
    }

    private fun showBanner(alert: AlertSnapshot) {
        if (alert.id == "REDLINE_BEEP") return
        bannerAlert = alert
        bannerShownAtMs = alert.receivedElapsedMs
        bannerText.text = alert.message.ifBlank { alert.id }
        when (alert.priority) {
            1 -> {
                banner.background = Ui.roundedFill(this, R.color.crit, 16f)
                bannerText.setTextColor(Ui.color(this, R.color.surface))
                bannerIcon.setImageResource(R.drawable.ic_alert)
                bannerIcon.setColorFilter(Ui.color(this, R.color.surface))
            }
            2 -> {
                banner.background = Ui.roundedStroke(this, R.color.warn_tint, R.color.warn, 16f, 2f)
                bannerText.setTextColor(Ui.color(this, R.color.ink))
                bannerIcon.setImageResource(R.drawable.ic_alert)
                bannerIcon.setColorFilter(Ui.color(this, R.color.warn_text))
            }
            else -> {
                banner.background = Ui.roundedStroke(this, R.color.info_tint, R.color.info, 16f, 2f)
                bannerText.setTextColor(Ui.color(this, R.color.ink))
                bannerIcon.setImageResource(R.drawable.ic_info)
                bannerIcon.setColorFilter(Ui.color(this, R.color.info))
            }
        }
        banner.visibility = View.VISIBLE
        banner.bringToFront()
    }

    private fun hideBanner() {
        bannerAlert = null
        if (::banner.isInitialized) banner.visibility = View.GONE
    }

    private fun updateStatusCluster(snapshot: Snapshot) {
        // The cluster views live in the (recreated) screen header; dots are
        // updated via the screen's own bind. Here we only keep pill/banner state.
        statusEspDot?.setBackgroundColor(
            Ui.color(this, if (snapshot.esp32Connected) R.color.good else R.color.stale)
        )
        statusObdText?.text = if (snapshot.obdHz == null) "OBD –" else "OBD ${Fmt.oneDecimal(snapshot.obdHz)} Hz"
    }

    private companion object {
        const val KEY_SCREEN = "screen"
    }
}

