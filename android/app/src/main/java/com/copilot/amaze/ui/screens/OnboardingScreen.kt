package com.copilot.amaze.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.copilot.amaze.core.LinkState
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.Kit

/**
 * First-run checklist (plan 9.10, spec 5.9). Each row shows its live state and
 * a Fix button that opens the exact system screen. Nothing blocks: "Done" is
 * always available, so the app is usable on a phone without the ESP32.
 */
@SuppressLint("ViewConstructor")
class OnboardingScreen(host: Host, private val onDone: () -> Unit) : Screen(host) {
    override val title = "Set up Co-Pilot"

    private enum class St { OK, TODO, OPTIONAL, INFO }

    private class Item(val text: String, val fixLabel: String?, val state: (Snapshot) -> St, val fix: (() -> Unit)?)

    private val rows = ArrayList<Triple<Item, StatusIcon, ActionButton?>>()
    private val doneBtn: ActionButton

    init {
        val card = Kit.card(ctx)
        card.addView(Kit.title(ctx, "Set up Co-Pilot"))
        card.addView(Kit.body(ctx, "Allow these once so alerts work from key-on, over Android Auto. You can come back here from Settings."), Kit.lp(topDp = 8))

        val items = listOf(
            Item("Show the floating pill over other apps", "Fix", { if (canOverlay()) St.OK else St.TODO }) {
                open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            },
            Item("Location, for GPS logs, speed calibration and road memory", "Fix", { if (has(Manifest.permission.ACCESS_FINE_LOCATION)) St.OK else St.TODO }) {
                host.activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
            },
            Item("Location “Allow all the time”, so GPS works when started at key-on (optional)", "Fix", {
                when {
                    Build.VERSION.SDK_INT < 29 -> St.OK
                    has(Manifest.permission.ACCESS_BACKGROUND_LOCATION) -> St.OK
                    else -> St.OPTIONAL
                }
            }) {
                if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    host.toast("Allow location first")
                } else if (Build.VERSION.SDK_INT >= 29) {
                    host.activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BACKGROUND)
                }
            },
            Item("Notifications (shows that Co-Pilot is running)", "Fix", {
                if (Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)) St.OK else St.TODO
            }) {
                if (Build.VERSION.SDK_INT >= 33) host.activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
            },
            Item("Not stopped by battery saving", "Fix", { if (ignoringBattery()) St.OK else St.TODO }) {
                @SuppressLint("BatteryLife")
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                if (!open(i)) open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            },
            Item("Head unit: in its Settings (Apps, Factory or Auto-start), keep Co-Pilot running in the background", null, { St.INFO }, null),
            Item("When Android asks about the ESP32, tick “Use by default” and tap OK", "Allow USB", { s ->
                when (s.link) {
                    LinkState.OPEN -> St.OK
                    LinkState.PERMISSION_NEEDED -> St.TODO
                    else -> St.INFO
                }
            }) { host.engine.askUsbPermission() },
            Item("Speech engine for spoken alerts", "Test voice", { s ->
                when (s.app.ttsReady) { true -> St.OK; false -> St.TODO; null -> St.INFO }
            }) {
                if (host.engine.player.speaks == false) host.toast("If you hear only a beep, install “Speech Services by Google” or RHVoice and choose it in Android's Text-to-speech settings")
                host.engine.testVoice()
            },
            Item("ESP32 connected and sending data", "Demo", { s -> if (s.espConnected) St.OK else St.INFO }) {
                if (!host.engine.startDemo()) host.toast("Unplug the ESP32 to play the demo") else { onDone(); host.open(0) }
            }
        )
        for ((i, item) in items.withIndex()) {
            if (i > 0) card.addView(Kit.divider(ctx))
            val row = Kit.row(ctx).apply { minimumHeight = Ui.dp(80) }
            val icon = StatusIcon(ctx)
            row.addView(icon)
            row.addView(Kit.text(ctx, item.text, 19f, Theme.p.ink, lines = 3),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(16); rightMargin = Ui.dp(12) })
            val fix = item.fixLabel?.let { label ->
                ActionButton(ctx, label, ActionButton.Style.SECONDARY, heightDp = 64).also { b ->
                    b.onTap = { item.fix?.invoke(); b.done() }
                    row.addView(b)
                }
            }
            card.addView(row)
            rows += Triple(item, icon, fix)
        }
        doneBtn = button("Done", ActionButton.Style.PRIMARY) { onDone() }
        val foot = Kit.row(ctx).apply { gravity = android.view.Gravity.END }
        foot.addView(doneBtn)
        card.addView(foot, Kit.lp(topDp = 24))

        val wrap = LinearLayout(ctx).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL }
        val dm = ctx.resources.displayMetrics
        wrap.addView(card, LinearLayout.LayoutParams(minOf(Ui.dp(820), dm.widthPixels - Ui.dp(160)), ViewGroup.LayoutParams.WRAP_CONTENT))
        addCard(wrap)
    }

    override fun bind(s: Snapshot) {
        super.bind(s)
        var allRequired = true
        for ((item, icon, fix) in rows) {
            val st = item.state(s)
            icon.set(st.ordinal)
            fix?.visibility = if (st == St.OK) View.INVISIBLE else View.VISIBLE
            if (st == St.TODO) allRequired = false
        }
        doneBtn.label = if (allRequired) "Done" else "Finish later"
        doneBtn.invalidate()
    }

    private fun has(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun canOverlay() = Settings.canDrawOverlays(ctx)

    private fun ignoringBattery(): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(ctx.packageName)
    }

    private fun open(i: Intent): Boolean = try {
        ctx.startActivity(i)
        true
    } catch (_: Exception) {
        host.toast("This head unit does not offer that setting")
        false
    }

    /** Tick, warning triangle or i, drawn on Canvas. */
    @SuppressLint("ViewConstructor")
    private class StatusIcon(ctx: Context) : View(ctx) {
        private var state = -1
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun set(s: Int) {
            if (s != state) { state = s; invalidate() }
        }

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(Ui.dp(40), Ui.dp(40))

        override fun onDraw(c: Canvas) {
            val p = Theme.p
            paint.color = when (state) { 0 -> p.goodTint; 1 -> p.warnCard.fill; 2 -> p.surfaceSunken; else -> p.infoTint }
            c.drawCircle(width / 2f, height / 2f, width / 2f, paint)
            val fg = when (state) { 0 -> p.good; 1 -> p.warnCard.ink; 2 -> p.ink3; else -> p.info }
            Icons.draw(c, if (state == 0) Icon.CHECK else if (state == 1) Icon.ALERT else Icon.INFO, width / 2f, height / 2f, Ui.dp(22f), fg)
        }
    }

    companion object {
        const val REQ_LOCATION = 4101
        const val REQ_BACKGROUND = 4102
        const val REQ_NOTIFY = 4103
    }
}
