package com.copilot.amaze.ui.screens

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R
import com.copilot.amaze.proto.Proto
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.Ui
import org.json.JSONObject

/** Diagnostics (§9.9): ESP32 + App mono tables, Discovery card, Send status. */
class DiagScreen(context: Context) : ScreenHost(context, "Diagnostics") {
    private val espBody: LinearLayout
    private val appBody: LinearLayout
    private val discoveryBody: LinearLayout
    private val sendButton: TextView
    private val feedback: ScreenKit.Feedback
    private val replayButton: TextView
    private val replayNote: TextView

    init {
        val (scroll, content) = ScreenKit.scrollPage(context)
        body.addView(scroll)

        val cardsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        espBody = diagCard("ESP32")
        appBody = diagCard("App")
        cardsRow.addView(espBody, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cardsRow.addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.gutter)))
        cardsRow.addView(appBody, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(cardsRow)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.gutter)))

        discoveryBody = diagCard("Discovery")
        content.addView(discoveryBody)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))

        sendButton = Ui.button(context, "Send status", primary = false).apply {
            setOnClickListener {
                feedback.begin()
                CopilotService.instance?.sendJson(Proto.CMD_STATUS)
            }
        }
        feedback = ScreenKit.Feedback(context, sendButton)
        replayButton = Ui.button(context, "Play sample drive", primary = false).apply {
            visibility = View.GONE
            setOnClickListener {
                val service = CopilotService.instance ?: return@setOnClickListener
                if (service.replayRunning()) {
                    service.stopReplay()
                    replayNote.text = "Sample drive stopped."
                } else {
                    val problem = service.startSampleReplay()
                    replayNote.text = problem ?: "Playing the 5-minute sample drive. Open Drive to watch the Focus panel."
                }
                updateReplayButton(service)
            }
        }
        replayNote = Ui.text(context, "", 15f, R.color.ink2)
        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(sendButton)
            addView(ScreenKit.hSpace(context, Ui.dimen(context, R.dimen.space_16)))
            addView(replayButton)
        }
        content.addView(buttonRow)
        content.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_8)))
        content.addView(replayNote)
    }

    private fun updateReplayButton(service: CopilotService?) {
        val available = service?.replayAvailable() == true
        replayButton.visibility = if (available) View.VISIBLE else View.GONE
        replayNote.visibility = if (available) View.VISIBLE else View.GONE
        replayButton.text = if (service?.replayRunning() == true) "Stop sample drive" else "Play sample drive"
    }

    private fun diagCard(title: String): LinearLayout {
        val card = Ui.card(context)
        card.addView(Ui.text(context, title, 24f, R.color.ink, bold = true))
        card.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        return card
    }

    fun bind(snapshot: Snapshot?, service: CopilotService?) {
        updateStatus(snapshot)
        feedback.onSnapshot(snapshot?.config != null)
        rebuild(espBody, espRows(snapshot))
        rebuild(appBody, appRows(snapshot, service))
        rebuild(discoveryBody, discoveryRows(snapshot))
        updateReplayButton(service)
    }

    fun release() {
        feedback.release()
    }

    private fun rebuild(card: LinearLayout, rows: List<Pair<String, String>>) {
        while (card.childCount > 2) card.removeViewAt(2)
        if (rows.isEmpty()) {
            card.addView(Ui.text(context, "—", 15f, R.color.ink3, mono = true))
            return
        }
        rows.forEach { (key, value) -> card.addView(monoRow(key, value)) }
    }

    private fun monoRow(key: String, value: String): LinearLayout {
        val danger = isDangerValue(key, value)
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.text(context, key, 15f, R.color.ink3, mono = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Ui.text(context, value, 15f, if (danger) R.color.crit_text else R.color.ink, mono = true))
        return row
    }

    private fun isDangerValue(key: String, value: String): Boolean = when (key) {
        "drop" -> value != "0" && value != "--"
        "i2c_rec" -> value != "0" && value != "--"
        "hb_fault" -> value == "true"
        "imu_ok" -> value == "false"
        "ina_lead" -> value == "false"
        "oversize" -> value != "0" && value != "--"
        "parse_errors" -> value != "0" && value != "--"
        "log_dropped" -> value != "0" && value != "--"
        else -> false
    }

    private fun espRows(snapshot: Snapshot?): List<Pair<String, String>> {
        val diag: JSONObject? = snapshot?.diag
        fun d(key: String): String = diag?.opt(key)?.toString() ?: "--"
        fun b(key: String): String = diag?.takeIf { it.has(key) }?.optBoolean(key)?.toString() ?: "--"
        return listOf(
            "fw" to "copilot-1.0",
            "boots" to (snapshot?.boots?.toString() ?: "--"),
            "rst" to (snapshot?.resetReason ?: d("rst_name")),
            "drop" to (snapshot?.droppedLines?.toString() ?: d("drop")),
            "heap" to d("heap"),
            "heap_min" to d("heap_min"),
            "heap_max" to d("heap_max"),
            "stk_obd" to d("stk_obd"),
            "stk_loop" to d("stk_loop"),
            "i2c_err" to (snapshot?.i2cErrors?.toString() ?: d("i2c_err")),
            "i2c_rec" to (snapshot?.i2cRecoveries?.toString() ?: d("i2c_rec")),
            "imu_ovf" to (snapshot?.imuOverflows?.toString() ?: d("imu_ovf")),
            "imu_ok" to b("imu_ok"),
            "oled_ok" to (if (snapshot?.oledOk == true) "true" else b("oled_ok")),
            "ina_ok" to (if (snapshot?.inaOk == true) "true" else b("ina_ok")),
            "ina_lead" to (if (snapshot?.inaLeadOff == true) "false" else b("ina_lead")),
            "ds_n" to (snapshot?.dsCount?.toString() ?: d("ds_n")),
            "obd_age_ms" to (snapshot?.obdAgeMs?.toString() ?: d("obd_age_ms")),
            "elm_reconn" to (snapshot?.elmReconn?.toString() ?: d("elm_reconn")),
            "hb_fault" to (snapshot?.handbrakeFault?.toString() ?: b("hb_fault")),
            "trip_restored" to (snapshot?.tripRestored?.toString() ?: "--")
        )
    }

    private fun appRows(snapshot: Snapshot?, service: CopilotService?): List<Pair<String, String>> {
        val parser = service?.parserRef()
        val counts = parser?.countLines() ?: emptyMap()
        val total = counts.values.sum()
        val rows = mutableListOf<Pair<String, String>>()
        rows += "lines_total" to total.toString()
        counts.entries.sortedBy { it.key }.forEach { (kind, count) ->
            rows += "lines_$kind" to count.toString()
        }
        rows += "parse_errors" to (parser?.parseErrors?.toString() ?: "--")
        rows += "oversize" to (snapshot?.oversizeLines?.toString() ?: "--")
        rows += "log_dropped" to (service?.sessionLogger()?.droppedChunks?.toString() ?: "--")
        rows += "heartbeat_sent" to (service?.heartbeatSentCount()?.toString() ?: "--")
        rows += "cmd_roundtrip_ms" to (service?.lastRoundTripMs()?.toString() ?: "--")
        val can = snapshot?.canLine
        rows += "can_ids" to if (can == null) "--" else can.length().toString()
        return rows
    }

    private fun discoveryRows(snapshot: Snapshot?): List<Pair<String, String>> {
        val disc = snapshot?.discovery ?: return listOf("discovery" to "(waiting for ELM connection)")
        fun v(key: String): String = disc.opt(key)?.toString() ?: "--"
        return listOf(
            "elm_ver" to v("elm_ver"),
            "proto" to v("proto"),
            "volt" to v("volt"),
            "pids" to (disc.optJSONArray("pids")?.let { arr ->
                (0 until arr.length()).joinToString(" ") { arr.optString(it) }
            } ?: v("pids")),
            "m06_misfire" to v("m06_misfire"),
            "maf" to v("maf"),
            "ms_plain5" to v("ms_plain5"),
            "ms_suffix5" to v("ms_suffix5"),
            "suffix" to v("suffix"),
            "multi" to v("multi")
        )
    }
}

