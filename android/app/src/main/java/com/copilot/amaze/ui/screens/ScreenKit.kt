package com.copilot.amaze.ui.screens

import android.app.Activity
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.copilot.amaze.R
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.Fmt
import com.copilot.amaze.ui.Ui

/** Shared screen scaffolding: header/status cluster, page, dialogs, keypad, feedback. */
open class ScreenHost(context: Context, title: String) : LinearLayout(context) {
    var onStatusTap: (() -> Unit)? = null

    private val espDot = statusDot(context)
    private val obdDot = statusDot(context)
    private val imuDot = statusDot(context)
    private val recDot = statusDot(context)
    private val obdTextView: TextView
    private val recTextView: TextView

    val body: LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        layoutParams = LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ).apply { topMargin = Ui.dimen(context, R.dimen.space_16) }
    }

    init {
        orientation = VERTICAL
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dimen(context, R.dimen.status_height)
            )
        }
        header.addView(Ui.text(context, title, 24f, R.color.ink, bold = true))
        header.addView(flexSpace())
        obdTextView = Ui.text(context, "OBD –", 15f, R.color.ink2)
        recTextView = Ui.text(context, "REC", 15f, R.color.ink2)
        listOf(
            statusChip(context, "ESP32", espDot, null),
            statusChip(context, null, obdDot, obdTextView),
            statusChip(context, "IMU", imuDot, null),
            statusChip(context, null, recDot, recTextView)
        ).forEach { chip ->
            (chip.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.leftMargin = Ui.dimen(context, R.dimen.space_8)
                chip.layoutParams = lp
            }
            header.addView(chip)
        }
        addView(header)
        addView(body)
    }

    fun updateStatus(snapshot: Snapshot?) {
        espDot.setBackgroundColor(
            Ui.color(context, if (snapshot?.esp32Connected == true) R.color.good else R.color.stale)
        )
        val hz = snapshot?.obdHz
        obdTextView.text = if (hz == null) "OBD –" else "OBD ${Fmt.oneDecimal(hz)} Hz"
        obdDot.setBackgroundColor(
            Ui.color(
                context,
                when {
                    snapshot == null || !snapshot.obdConnected -> R.color.stale
                    hz != null && hz < 3.0 -> R.color.warn
                    else -> R.color.good
                }
            )
        )
        imuDot.setBackgroundColor(
            Ui.color(context, if (snapshot?.imuFresh == true) R.color.good else R.color.stale)
        )
        val logging = snapshot != null && snapshot.imuOut == 1
        recDot.setBackgroundColor(Ui.color(context, if (logging) R.color.crit else R.color.stale))
    }

    private fun statusDot(ctx: Context): View = View(ctx).apply {
        val s = Ui.dimen(ctx, R.dimen.space_8)
        layoutParams = LinearLayout.LayoutParams(s, s).apply {
            gravity = Gravity.CENTER_VERTICAL
            rightMargin = Ui.dimen(ctx, R.dimen.space_8)
        }
        background = Ui.roundedFill(ctx, R.color.stale, 999f)
    }

    private fun statusChip(ctx: Context, label: String?, dot: View, textView: TextView?): LinearLayout {
        val chip = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.roundedStroke(ctx, R.color.surface, R.color.line, 999f)
            val padH = Ui.dimen(ctx, R.dimen.space_12)
            setPadding(padH, Ui.dimen(ctx, R.dimen.space_4), padH, Ui.dimen(ctx, R.dimen.space_4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Ui.dimen(ctx, R.dimen.status_height)
            )
            setOnClickListener { onStatusTap?.invoke() }
        }
        chip.addView(dot)
        if (label != null) chip.addView(Ui.text(ctx, label, 15f, R.color.ink2))
        if (textView != null) chip.addView(textView)
        return chip
    }

    private fun flexSpace(): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }
}

object ScreenKit {
    fun scrollPage(context: Context): Pair<ScrollView, LinearLayout> {
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(content)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        return scroll to content
    }

    fun vSpace(context: Context, px: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px)
    }

    fun hSpace(context: Context, px: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(px, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    fun isDriving(snapshot: Snapshot?): Boolean =
        snapshot?.speedCorrected != null && (snapshot.speedCorrected ?: 0.0) > 5.0

    fun lockedText(context: Context): TextView =
        Ui.text(context, "Available when parked", 15f, R.color.ink3)

    fun showLockedToast(context: Context) {
        Toast.makeText(context, "Available when parked", Toast.LENGTH_SHORT).show()
    }

    fun confirmDialog(
        context: Context,
        title: String,
        message: String,
        confirmLabel: String,
        danger: Boolean = false,
        onConfirm: () -> Unit
    ) {
        val activity = context as? Activity ?: return
        val overlay = FrameLayout(context).apply {
            setBackgroundColor(Ui.color(context, R.color.bg))
            isClickable = true
        }
        val card = Ui.card(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                Ui.dimen(context, R.dimen.space_48) * 12,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        }
        card.addView(Ui.text(context, title, 24f, R.color.ink, bold = true))
        card.addView(vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        card.addView(Ui.text(context, message, 20f, R.color.ink2))
        card.addView(vSpace(context, Ui.dimen(context, R.dimen.space_24)))
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val cancel = Ui.button(context, "Cancel", primary = false).apply {
            setOnClickListener { (overlay.parent as? ViewGroup)?.removeView(overlay) }
        }
        val confirm = Ui.button(context, confirmLabel, primary = !danger, danger = danger).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                leftMargin = Ui.dimen(context, R.dimen.space_16)
            }
            setOnClickListener {
                (overlay.parent as? ViewGroup)?.removeView(overlay)
                onConfirm()
            }
        }
        buttons.addView(cancel)
        buttons.addView(confirm)
        card.addView(buttons)
        overlay.addView(card)
        (activity.window.decorView as? ViewGroup)?.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }


    /** Full-height right sheet with a 3×4 numeric keypad (never the system keyboard). */
    fun numericKeypad(
        context: Context,
        title: String,
        initial: Double?,
        min: Double,
        max: Double,
        unit: String,
        onOk: (Double) -> Unit
    ) {
        val activity = context as? Activity ?: return
        var entry = initial?.toString() ?: ""
        val overlay = FrameLayout(context).apply {
            setBackgroundColor(Ui.color(context, R.color.bg))
            isClickable = true
        }
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = Ui.dimen(context, R.dimen.space_24)
            setPadding(pad, pad, pad, pad)
            background = Ui.roundedStroke(context, R.color.surface, R.color.line, 0f)
            layoutParams = FrameLayout.LayoutParams(
                Ui.dimen(context, R.dimen.space_48) * 7,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { gravity = Gravity.END }
        }
        val display = Ui.text(context, entry.ifBlank { "0" }, 48f, R.color.ink, bold = true).apply {
            gravity = Gravity.END
            minHeight = Ui.dimen(context, R.dimen.space_48) * 2
        }
        fun refreshDisplay() {
            display.text = entry.ifBlank { "0" }
        }
        fun close() {
            (overlay.parent as? ViewGroup)?.removeView(overlay)
        }
        sheet.addView(Ui.text(context, title, 24f, R.color.ink, bold = true))
        sheet.addView(vSpace(context, Ui.dimen(context, R.dimen.space_12)))
        sheet.addView(display)
        sheet.addView(Ui.text(context, "Min $min · Max $max $unit", 15f, R.color.ink3))
        sheet.addView(vSpace(context, Ui.dimen(context, R.dimen.space_16)))

        val keys = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf(".", "0", "⌫")
        )
        keys.forEach { rowKeys ->
            val rowView = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            rowKeys.forEach { key ->
                val cell = Ui.text(context, key, 32f, R.color.ink, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = Ui.roundedStroke(context, R.color.surface_sunken, R.color.line, 12f)
                    layoutParams = LinearLayout.LayoutParams(0, Ui.dimen(context, R.dimen.touch_min), 1f).apply {
                        val m = Ui.dimen(context, R.dimen.space_4)
                        setMargins(m, m, m, m)
                    }
                    setOnClickListener {
                        entry = when (key) {
                            "⌫" -> entry.dropLast(1)
                            "." -> if (entry.contains('.')) entry else entry + "."
                            else -> (entry + key).trimStart('0').ifBlank { key }
                        }
                        refreshDisplay()
                    }
                }
                rowView.addView(cell)
            }
            sheet.addView(rowView)
        }
        sheet.addView(vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        val buttons = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cancel = Ui.button(context, "Cancel", primary = false).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                width = 0; weight = 1f
            }
            setOnClickListener { close() }
        }
        val ok = Ui.button(context, "OK", primary = true).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                width = 0; weight = 1f
                leftMargin = Ui.dimen(context, R.dimen.space_16)
            }
            setOnClickListener {
                val value = entry.toDoubleOrNull()
                if (value != null && value in min..max) {
                    close()
                    onOk(value)
                } else {
                    display.setTextColor(Ui.color(context, R.color.crit_text))
                }
            }
        }
        buttons.addView(cancel)
        buttons.addView(ok)
        sheet.addView(buttons)
        overlay.addView(sheet)
        (activity.window.decorView as? ViewGroup)?.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }


    /**
     * Command feedback state machine: idle -> pending (spinner arc) -> done (check, 1.5 s)
     * or failed ("No reply", 3 s). Screens call [begin] on press and [onSnapshot] per snapshot.
     */
    class Feedback(private val context: Context, private val button: TextView) {
        private val handler = android.os.Handler(android.os.Looper.getMainLooper())
        private val originalLabel: String = button.text.toString()
        private val originalColor: Int = button.currentTextColor
        private var pendingSinceMs: Long = 0
        private var state = State.IDLE

        private enum class State { IDLE, PENDING, DONE, FAILED }

        fun begin() {
            state = State.PENDING
            pendingSinceMs = System.currentTimeMillis()
            button.text = "Working…"
            button.alpha = 0.7f
            handler.removeCallbacksAndMessages(null)
            handler.postDelayed({ fail() }, 3000L)
        }

        fun succeed() {
            if (state != State.PENDING) return
            state = State.DONE
            handler.removeCallbacksAndMessages(null)
            button.alpha = 1f
            button.text = "✓ Done"
            button.setTextColor(Ui.color(context, R.color.good))
            handler.postDelayed({ reset() }, 1500L)
        }

        fun fail() {
            if (state != State.PENDING) return
            state = State.FAILED
            handler.removeCallbacksAndMessages(null)
            button.alpha = 1f
            button.text = "No reply"
            button.setTextColor(Ui.color(context, R.color.crit_text))
            handler.postDelayed({ reset() }, 3000L)
        }

        fun onSnapshot(replied: Boolean) {
            if (state == State.PENDING && replied) succeed()
        }

        fun isPending(): Boolean = state == State.PENDING

        fun release() {
            handler.removeCallbacksAndMessages(null)
        }

        private fun reset() {
            state = State.IDLE
            button.alpha = 1f
            button.text = originalLabel
            button.setTextColor(originalColor)
        }
    }
}

