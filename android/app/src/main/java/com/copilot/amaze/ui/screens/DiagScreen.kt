package com.copilot.amaze.ui.screens

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.Kit
import org.json.JSONObject

/** Diagnostics (plan 9.9, spec 5.8): ESP32 and app counters in monospace. */
@SuppressLint("ViewConstructor")
class DiagScreen(host: Host) : Screen(host) {
    override val title = "Diagnostics"

    private val esp = Kit.col(ctx)
    private val app = Kit.col(ctx)
    private val disc = Kit.col(ctx)
    private val link = Kit.body(ctx, "")
    private var demoBtn: ActionButton? = null

    init {
        val top = cardWithTitle("Connection")
        top.addView(link, Kit.lp(topDp = 8))
        val status = button("Send status") { b ->
            val sent = SystemClock.elapsedRealtime()
            host.command(b, Commands.STATUS) { it.configRxMs > sent }
        }
        val usb = button("Allow USB") { host.engine.askUsbPermission(); it.done() }
        val demo = button("Play demo drive", icon = Icon.PLAY) {
            if (host.engine.isDemo) host.engine.stopDemo()
            else if (!host.engine.startDemo()) host.toast("Unplug the ESP32 to play the demo")
            it.done()
        }
        demoBtn = demo
        top.addView(buttonRow(status, usb, demo), Kit.lp(topDp = 16))
        addCard(top)

        val espCard = cardWithTitle("ESP32")
        espCard.addView(esp, Kit.lp(topDp = 8))
        val appCard = cardWithTitle("App")
        appCard.addView(app, Kit.lp(topDp = 8))
        addCard(twoColumns(espCard, appCard))
        val discCard = cardWithTitle("OBDII adapter")
        discCard.addView(disc, Kit.lp(topDp = 8))
        addCard(discCard)
    }

    override fun bind(s: Snapshot) {
        super.bind(s)
        Kit.setIfChanged(link, "${s.linkText} · ESP32 ${if (s.espConnected) "sending" else "silent"} · OBDII ${s.elm ?: if (s.obdConnected) "connected" else "--"}")
        demoBtn?.label = if (s.demo) "Stop demo" else "Play demo drive"
        demoBtn?.invalidate()

        val d = s.diag
        val b = s.boot
        val espRows = ArrayList<Triple<String, String, Boolean>>()
        espRows += Triple("firmware", b?.fw ?: Fmt.DASH, false)
        espRows += Triple("boots", b?.boots?.toString() ?: Fmt.DASH, false)
        espRows += Triple("reset", b?.rstName ?: d?.optString("rst_name") ?: Fmt.DASH, (b?.rstName ?: "").let { it == "PANIC" || it.contains("WDT") || it == "BROWNOUT" })
        espRows += Triple("trip restored", (b?.tripRestored ?: false).toString(), false)
        if (d != null) {
            fun n(k: String) = d.opt(k)?.toString() ?: Fmt.DASH
            espRows += Triple("dropped lines", n("drop"), d.optLong("drop", 0) > 0)
            espRows += Triple("heap / min / max", "${n("heap")} / ${n("heap_min")} / ${n("heap_max")}", false)
            espRows += Triple("stack obd / loop", "${n("stk_obd")} / ${n("stk_loop")}", false)
            espRows += Triple("i2c errors / restarts", "${n("i2c_err")} / ${n("i2c_rec")}", d.optLong("i2c_rec", 0) > 0)
            espRows += Triple("imu ok / overflows", "${n("imu_ok")} / ${n("imu_ovf")}", !d.optBoolean("imu_ok", true))
            espRows += Triple("oled / ina / lead", "${n("oled_ok")} / ${n("ina_ok")} / ${n("ina_lead")}", false)
            espRows += Triple("ds18b20 probes", n("ds_n"), false)
            espRows += Triple("obd age ms", n("obd_age_ms"), false)
            espRows += Triple("elm reconnects", n("elm_reconn"), false)
            espRows += Triple("handbrake fault", n("hb_fault"), d.optBoolean("hb_fault", false))
            espRows += Triple("diag age", "${(s.now - s.diagRxMs) / 1000} s", s.now - s.diagRxMs > 12_000)
        } else {
            espRows += Triple("DIAG", "not received", false)
        }
        table(esp, espRows)

        val c = s.app.counters
        val appRows = ArrayList<Triple<String, String, Boolean>>()
        appRows += Triple("lines/s", c.linesPerSec.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}${it.value}" }.ifEmpty { "0" }, false)
        appRows += Triple("imu lines/s", c.imuPerSec.toString(), false)
        appRows += Triple("parse errors", c.parseErrors.toString(), c.parseErrors > 0)
        appRows += Triple("too-long lines", c.tooLong.toString(), c.tooLong > 0)
        appRows += Triple("oversize (ESP32)", "${s.oversizeCount}${s.oversize?.let { " ${it.what} ${it.len}" } ?: ""}", s.oversizeCount > 0)
        appRows += Triple("log chunks dropped", c.logDrops.toString(), c.logDrops > 0)
        appRows += Triple("heartbeats sent", c.heartbeats.toString(), false)
        appRows += Triple("status round trip", c.lastRoundTripMs?.let { "$it ms" } ?: Fmt.DASH, false)
        appRows += Triple("audio / speech", "${if (s.app.audioReady) "ready" else "not ready"} / ${when (s.app.ttsReady) { true -> "ready"; false -> "missing"; null -> "starting" }}",
            !s.app.audioReady || s.app.ttsReady == false)
        appRows += Triple("gps", s.app.gps?.let { "${Fmt.int(it.accuracyM)} m · ${it.ageMs / 1000} s ago" } ?: "no fix", false)
        appRows += Triple("recording", if (s.recording) "yes" else "no", false)
        table(app, appRows)

        val disco: JSONObject? = s.discovery
        val discRows = ArrayList<Triple<String, String, Boolean>>()
        if (disco == null) discRows += Triple("DISCOVERY", "not received", false)
        else for (k in listOf("elm_ver", "proto", "volt", "suffix", "multi", "maf", "m06_misfire", "ms_plain5", "ms_suffix5")) {
            disco.opt(k)?.let { discRows += Triple(k, it.toString(), false) }
        }
        disco?.optJSONArray("pids")?.let { discRows += Triple("pids", it.join(" ").replace("\"", ""), false) }
        s.can?.let { discRows += Triple("can ids", it.length().toString(), false) }
        table(disc, discRows)
    }

    private fun table(box: LinearLayout, rows: List<Triple<String, String, Boolean>>) {
        val p = Theme.p
        while (box.childCount > rows.size) box.removeViewAt(box.childCount - 1)
        rows.forEachIndexed { i, (k, v, bad) ->
            val row = box.getChildAt(i) as? LinearLayout ?: Kit.row(ctx).also { r ->
                r.minimumHeight = Ui.dp(34)
                r.addView(mono(""), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                r.addView(mono(""), Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
                box.addView(r)
            }
            Kit.setIfChanged(row.getChildAt(0) as TextView, k, p.ink3)
            Kit.setIfChanged(row.getChildAt(1) as TextView, v, if (bad) p.critText else p.ink)
        }
    }

    private fun mono(s: String): TextView = Kit.text(ctx, s, 15f, Theme.p.ink, Typeface.MONOSPACE, 2)
}
