package com.copilot.amaze.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.TabStopSpan
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.ConsoleEntry
import com.copilot.amaze.core.LinkChain
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.SelfCheck
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.Kit
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Diagnostics (plan 9.9, spec 5.8): ESP32 and app counters in monospace. */
@SuppressLint("ViewConstructor")
class DiagScreen(host: Host) : Screen(host) {
    override val title = "Diagnostics"

    private val esp = Kit.col(ctx)
    private val app = Kit.col(ctx)
    private val disc = Kit.col(ctx)
    private val link = Kit.body(ctx, "")
    private var demoBtn: ActionButton? = null
    private val consoleSummary = Kit.caption(ctx, "")
    private val consoleText = Kit.text(ctx, "", 15f, Theme.p.ink, Ui.mono).apply { setTextIsSelectable(true) }
    private var consoleShown = -1L
    private val findings = Kit.text(ctx, "", 15f, Theme.p.ink, Ui.mono).apply { setTextIsSelectable(true) }
    private var findingsAt = 0L
    private var findingsText = ""
    private var rest: String? = null
    private val checkIntro = Kit.text(ctx, "", 16f, Theme.p.ink)
    private val check = Kit.text(ctx, "", 16f, Theme.p.ink2).apply { setTextIsSelectable(true) }
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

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

        val chain = cardWithTitle("Findings")
        chain.addView(Kit.caption(ctx, Kit.marked("Each link from the head unit to the car's engine computer. ✓ works, ✗ fails (the first ✗ is where it stops), ! warning, ? no evidence yet.")), Kit.lp(topDp = 8))
        chain.addView(findings, Kit.lp(topDp = 12))
        addCard(chain)

        val never = cardWithTitle("What has never worked")
        never.addView(Kit.caption(ctx, Kit.marked("An alert that can't fire looks just like one with nothing to report. " +
            "✗ should have worked by now, ? too early to say, ✓ works or is ready, – not fitted.")), Kit.lp(topDp = 8))
        never.addView(checkIntro, Kit.lp(topDp = 12))
        never.addView(check, Kit.lp(topDp = 12))
        addCard(never)

        val con = cardWithTitle("Console")
        con.addView(Kit.caption(ctx, "Problems between the head unit, the ESP32 and the OBDII scanner, with what to try. " +
            "Copy, Share and Send to phone give the full report (findings, problems, system, the newest trace); Save full log adds the whole trace file."), Kit.lp(topDp = 8))
        con.addView(consoleSummary, Kit.lp(topDp = 12))
        con.addView(consoleText, Kit.lp(topDp = 8))
        val copy = button("Copy") { b ->
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Co-Pilot console", host.engine.consoleReport()))
            host.toast("Console copied")
            b.done()
        }
        val share = button("Share") { b ->
            host.shareText("Co-Pilot console", host.engine.consoleReport())
            b.done()
        }
        val phone = button("Send to phone") { b ->
            if (host.engine.carLink.sendDiag()) host.toast("Sent: the phone gets it at its next sync")
            else host.toast("Pair a Ubiverse phone first (Settings › Ubiverse phone)")
            b.done()
        }
        val save = button("Save full log") { b ->
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(host.engine.clock.now()))
            host.exportText("copilot-report-$stamp.txt", host.engine.fullLogText())
            b.done()
        }
        val ask = button("Ask ESP32") { b ->
            val since = host.engine.console.version
            host.command(b, Commands.STATUS) { host.engine.console.version != since || it.configRxMs > 0 }
        }
        val clear = button("Clear") { b -> host.engine.clearConsole(); b.done() }
        con.addView(buttonRow(copy, share, phone), Kit.lp(topDp = 16))
        con.addView(buttonRow(save, ask, clear), Kit.lp(topDp = 12))
        addCard(con)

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

        bindConsole()
        if (s.now - findingsAt >= 2_000) {
            findingsAt = s.now
            val text = try { LinkChain.render(LinkChain.evaluate(host.engine.chainInput())).trimEnd() } catch (e: Exception) { "could not evaluate: $e" }
            if (text != findingsText) { findingsText = text; findings.text = Kit.marked(text, mono = true) }
            val c = host.engine.selfCheck()
            Kit.setIfChanged(checkIntro, c.intro)
            Kit.setIfChanged(check, checkText(c))
            rest = c.rest?.toString()
        }

        val d = s.diag
        val b = s.boot
        val espRows = ArrayList<Triple<String, String, Boolean>>()
        espRows += Triple("firmware", b?.fw ?: Fmt.DASH, false)
        espRows += Triple("build", b?.build ?: Fmt.DASH, false)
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
        appRows += Triple("audio / voice", "${if (s.app.audioReady) "ready" else "not ready"} / ${when (s.app.voiceReady) { true -> "ready"; false -> "off"; null -> "starting" }}",
            !s.app.audioReady || s.app.voiceReady == false)
        appRows += Triple("own voice files", host.engine.player.clips.own.size.toString(), false)
        appRows += Triple("text-to-speech", "${when (s.app.ttsReady) { true -> "ready"; false -> "off"; null -> "starting" }} · ${s.app.ttsText}", false)
        appRows += Triple("clock", host.engine.clock.describe(), host.engine.clockWrong)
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
        discRows += Triple("throttle, foot off", rest ?: "not known yet", false)
        s.can?.let { discRows += Triple("can ids", it.length().toString(), false) }
        table(disc, discRows)
    }

    /** The newest [SHOWN] console entries, newest first, coloured by level; rebuilt only when the console changes. */
    private fun bindConsole() {
        val console = host.engine.console
        val v = console.version
        if (v == consoleShown) return
        consoleShown = v
        clock.timeZone = TimeZone.getDefault()
        val all = console.entries()
        val e = all.count { it.lvl == 'E' }
        val w = all.count { it.lvl == 'W' }
        Kit.setIfChanged(consoleSummary, if (all.isEmpty()) "No entries yet" else
            "${all.size} entries · $e errors · $w warnings${if (all.size > SHOWN) " · newest $SHOWN shown, Copy and Share include all" else ""}")
        val p = Theme.p
        val sb = SpannableStringBuilder()
        for (x in all.sortedWith(compareBy<ConsoleEntry>({ it.wallMs }, { it.seq })).takeLast(SHOWN).asReversed()) {
            if (sb.isNotEmpty()) sb.append('\n')
            val start = sb.length
            sb.append(clock.format(Date(x.wallMs))).append("  ").append(x.lvl).append("  ").append(x.src.padEnd(5)).append(' ').append(x.msg)
            if (x.count > 1) sb.append("  ×").append(x.count.toString())
            val color = when (x.lvl) { 'E' -> p.critText; 'W' -> p.warnText; else -> p.ink2 }
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            val more = listOfNotNull(x.detail?.lineSequence()?.firstOrNull(), x.hint?.let { "→ $it" })
            for (m in more) {
                val s0 = sb.length
                sb.append('\n').append("          ").append(m)
                sb.setSpan(ForegroundColorSpan(p.ink3), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        consoleText.text = sb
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

    /** Mark, name and reason in columns; a long reason wraps in its own one. */
    private fun checkText(r: SelfCheck.Report): CharSequence {
        val sb = SpannableStringBuilder()
        for (i in r.items) {
            if (sb.isNotEmpty()) sb.append('\n')
            val at = sb.length
            sb.append(i.state.mark).append('\t').append(i.label).append('\t').append(i.note)
            val color = if (i.state == SelfCheck.State.SILENT) Theme.p.critText else Theme.p.ink
            sb.setSpan(ForegroundColorSpan(color), at, at + 2 + i.label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (column in listOf(24, 250)) sb.setSpan(TabStopSpan.Standard(Ui.dp(column)), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        sb.setSpan(LeadingMarginSpan.Standard(0, Ui.dp(250)), 0, sb.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return Kit.marked(sb)
    }

    private fun mono(s: String): TextView = Kit.text(ctx, s, 16f, Theme.p.ink, Ui.mono, 2)

    private companion object {
        const val SHOWN = 40
    }
}
