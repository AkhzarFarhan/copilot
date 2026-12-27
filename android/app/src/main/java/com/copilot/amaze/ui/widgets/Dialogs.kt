package com.copilot.amaze.ui.widgets

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.KeypadEntry
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import kotlin.math.min

/** Confirm, choice and numeric keypad dialogs (ANDROID_UI_SPEC 4). No animations, no system keyboard. */
object Dialogs {

    private fun base(a: Activity): Dialog = Dialog(a).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setWindowAnimations(0)
        window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window?.setDimAmount(0.45f)
    }

    /** Centered card: title, one sentence, Cancel + action. */
    fun confirm(
        a: Activity, title: String, sentence: String, action: String,
        danger: Boolean = false, cancel: String = "Cancel", onCancel: (() -> Unit)? = null, onOk: () -> Unit
    ) {
        val d = base(a)
        val card = Kit.card(a)
        card.addView(Kit.title(a, title))
        card.addView(Kit.body(a, sentence).apply { setTextColor(Theme.p.ink2) }, Kit.lp(topDp = 12))
        val row = Kit.row(a).apply { gravity = Gravity.END }
        val no = ActionButton(a, cancel, ActionButton.Style.SECONDARY)
        val yes = ActionButton(a, action, if (danger) ActionButton.Style.DANGER else ActionButton.Style.PRIMARY)
        var handled = false
        no.onTap = {
            if (!handled) { handled = true; d.dismiss(); onCancel?.invoke() }
        }
        yes.onTap = {
            if (!handled) { handled = true; d.dismiss(); onOk() }
        }
        d.setOnCancelListener {
            if (!handled) { handled = true; onCancel?.invoke() }
        }
        row.addView(no, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(yes, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 16))
        card.addView(row, Kit.lp(topDp = 24))
        val scroll = ScrollView(a).apply { addView(card) }
        d.setContentView(scroll)
        d.show()
        val dm = a.resources.displayMetrics
        d.window?.setLayout(min(Ui.dp(560), dm.widthPixels - Ui.dp(48)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /**
     * Number entry sheet on the right. [initial] pre-fills the field and the first
     * digit replaces it; OK is accepted only inside [min]..[max].
     */
    fun keypad(
        a: Activity, title: String, initial: Double?, min: Double, max: Double, unit: String,
        decimals: Int = 2, onOk: (Double) -> Unit
    ) {
        val p = Theme.p
        val d = base(a)
        val sheet = Kit.col(a).apply {
            background = Kit.rounded(p.surface, 20f, p.line)
            val pad = Ui.dp(24)
            setPadding(pad, pad, pad, pad)
        }
        sheet.addView(Kit.title(a, title))
        val entry = KeypadEntry(initial)
        val field = Kit.text(a, "", 48f, p.ink, Ui.bold, 1).apply {
            background = Kit.rounded(p.surfaceSunken, 12f, p.lineStrong)
            val ph = Ui.dp(16)
            setPadding(ph, Ui.dp(8), ph, Ui.dp(8))
        }
        sheet.addView(field, Kit.lp(topDp = 16))
        val range = Kit.caption(a, "Min ${Commands.plain(min)} · Max ${Commands.plain(max)} $unit")
        sheet.addView(range, Kit.lp(topDp = 8))

        // A pre-filled value looks selected, because the first digit replaces it.
        fun refresh() {
            field.text = SpannableString(entry.text.ifEmpty { "0" }).apply {
                if (entry.fresh) setSpan(BackgroundColorSpan(p.accentTint), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            field.setTextColor(if (entry.text.isEmpty()) p.stale else p.ink)
        }
        refresh()

        val grid = GridLayout(a).apply { columnCount = 3 }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", if (decimals > 0) "." else "", "0", KeypadEntry.BACKSPACE)
        for (k in keys) {
            val b = ActionButton(a, k, ActionButton.Style.SECONDARY, heightDp = 64)
            b.onTap = {
                entry.press(k)
                refresh()
            }
            if (k.isEmpty()) b.visibility = android.view.View.INVISIBLE
            grid.addView(b, GridLayout.LayoutParams().apply {
                width = Ui.dp(96)
                height = Ui.dp(64)
                setMargins(Ui.dp(4), Ui.dp(4), Ui.dp(4), Ui.dp(4))
            })
        }
        sheet.addView(grid, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, topDp = 12).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val row = Kit.row(a).apply { gravity = Gravity.END }
        val cancel = ActionButton(a, "Cancel", ActionButton.Style.SECONDARY)
        val ok = ActionButton(a, "OK", ActionButton.Style.PRIMARY)
        cancel.onTap = { d.dismiss() }
        ok.onTap = {
            val v = entry.value
            if (v == null || v < min || v > max) {
                range.setTextColor(p.critText)
            } else {
                d.dismiss()
                onOk(v)
            }
        }
        row.addView(cancel)
        row.addView(ok, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 16))
        sheet.addView(row, Kit.lp(topDp = 16))

        val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = true; addView(sheet) }
        val frame = FrameLayout(a).apply { addView(scroll) }
        d.setContentView(frame)
        d.show()
        val dm = a.resources.displayMetrics
        d.window?.apply {
            setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
            setLayout(min(Ui.dp(400), dm.widthPixels - Ui.dp(24)), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }
}
