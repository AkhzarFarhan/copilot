package com.copilot.amaze.ui

import android.app.Activity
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
import com.copilot.amaze.overlay.OverlayController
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
 * Single landscape activity: 96 dp rail + content. The service owns all data;
 * this shell only renders snapshots and forwards commands. Night-mode changes
 * recolor in place (configChanges includes uiMode) â€” never recreated.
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = AppPrefs(this)
        buildShell()
        setContentView(root)
        if (!prefs.onboardingDone) {
            showOnboarding()
        } else {
            showScreen(0)
        }
        hookService()
        CopilotServiceStarter.start(this)
    }

    override fun onResume() {
        super.onResume()
        hookService()
        OverlayController.hidePill(this)
        lastSnapshot?.let { onSnapshot(it) }
        CopilotService.latestSnapshot?.let { onSnapshot(it) }
    }

    override fun onPause() {
        super.onPause()
        maybeShowPill()
    }

    override fun onDestroy() {
        serviceHooked?.removeSnapshotListener(snapshotListener)
        serviceHooked = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        root.setBackgroundColor(Ui.color(this, R.color.bg))
        rail.background = Ui.roundedStroke(this, R.color.surface, R.color.line, 0f)
        refreshNavSelection()
        lastSnapshot?.let { onSnapshot(it) }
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
            setPadding(0, Ui.dimen(this@MainActivity, R.dimen.space_16), 0, Ui.dimen(this@MainActivity, R.dimen.space_16))
        }
        navItems.forEachIndexed { index, item ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = Ui.dimen(this@MainActivity, R.dimen.rail_item_height)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dimen(this@MainActivity, R.dimen.rail_item_height)
                ).apply {
                    val m = Ui.dimen(this@MainActivity, R.dimen.space_8)
                    setMargins(m, Ui.dimen(this@MainActivity, R.dimen.space_4), m, Ui.dimen(this@MainActivity, R.dimen.space_4))
                }
                setOnClickListener { showScreen(index) }
            }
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
        return railView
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
        val close = Ui.text(this, "âœ•", 20f, R.color.ink2, bold = true).apply {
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
        serviceHooked?.let { service ->
            currentContentView = view
        }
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


    private fun hookService() {
        val service = CopilotService.instance ?: return
        if (serviceHooked === service) return
        serviceHooked?.removeSnapshotListener(snapshotListener)
        serviceHooked = service
        service.addSnapshotListener(snapshotListener)
        CopilotService.latestSnapshot?.let { onSnapshot(it) }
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
        OverlayController.updatePill(this, snapshot, bannerAlert)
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
        if (current.priority != 1 && snapshot.nowElapsedMs - bannerShownAtMs > alertLifetimeMs(current.priority)) {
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
        statusObdText?.text = if (snapshot.obdHz == null) "OBD â€“" else "OBD ${Fmt.oneDecimal(snapshot.obdHz)} Hz"
    }

    private fun maybeShowPill() {
        OverlayController.maybeShowPill(this, prefs)
    }
}

