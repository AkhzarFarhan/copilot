package com.copilot.amaze.ui.widgets

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.copilot.amaze.audio.VoiceClips
import com.copilot.amaze.core.Commands
import com.copilot.amaze.core.KeypadEntry
import com.copilot.amaze.core.TripReport
import com.copilot.amaze.core.VoiceLines
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.drive.Brush
import com.copilot.amaze.ui.drive.ReportCard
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
     * The spoken sentences, each with play and "Use my file" or "Remove mine". [choose] gets the key and a
     * function to call when the file is in place.
     */
    fun voiceLines(a: Activity, clips: VoiceClips, play: (String) -> Unit, choose: (String, () -> Unit) -> Unit) {
        val p = Theme.p
        val d = base(a)
        val card = Kit.card(a, padDp = 20)
        val head = Kit.row(a)
        head.addView(Kit.title(a, "Sentences"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(ActionButton(a, "Close", ActionButton.Style.PRIMARY, heightDp = 64).apply { onTap = { d.dismiss() } })
        card.addView(head)
        val list = Kit.col(a).apply { setPadding(0, 0, Ui.dp(12), 0) }      // clear of the scroll bar
        fun fill() {
            list.removeAllViews()
            for (line in VoiceLines.ALL) {
                if (line.key == VoiceLines.TEST) continue
                if (list.childCount > 0) list.addView(Kit.divider(a))
                val mine = line.key in clips.own
                val row = Kit.row(a).apply { setPadding(0, Ui.dp(8), 0, Ui.dp(8)) }
                val words = Kit.col(a)
                words.addView(Kit.text(a, line.text, 18f, p.ink))
                words.addView(Kit.text(a, if (mine) "Your own file" else line.key, 16f, if (mine) p.good else p.ink3), Kit.lp(topDp = 2))
                row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(ActionButton(a, "Play", heightDp = 64, textDp = 18f).apply { icon = Icon.PLAY; onTap = { play(line.key) } },
                    Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 12))
                row.addView(ActionButton(a, if (mine) "Remove mine" else "Use my file", heightDp = 64, textDp = 18f).apply {
                    onTap = { if (mine) { clips.remove(line.key); fill() } else choose(line.key) { fill() } }
                }, LinearLayout.LayoutParams(Ui.dp(172), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dp(12) })
                list.addView(row)
            }
        }
        fill()
        card.addView(ScrollView(a).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = Ui.dp(12) })
        d.setContentView(card)
        d.show()
        val dm = a.resources.displayMetrics
        d.window?.setLayout(min(Ui.dp(880), dm.widthPixels - Ui.dp(48)), dm.heightPixels - Ui.dp(48))
    }

    /**
     * Number entry in two columns: what is typed, its range, [quick] values and OK on the
     * left, the keys on the right. Everything is visible at once, nothing scrolls.
     * [initial] pre-fills the field and the first digit replaces it; OK is accepted only
     * inside [min]..[max].
     */
    fun keypad(
        a: Activity, title: String, initial: Double?, min: Double, max: Double, unit: String,
        decimals: Int = 2, quick: List<Double> = emptyList(), onOk: (Double) -> Unit
    ) {
        val p = Theme.p
        val d = base(a)
        val card = Kit.card(a, padDp = 20).apply { orientation = LinearLayout.HORIZONTAL }
        val left = Kit.col(a)
        left.addView(Kit.text(a, title, 24f, p.ink, Ui.bold, 2))
        val entry = KeypadEntry(initial)
        val field = Kit.text(a, "", 48f, p.ink, Ui.num, 1).apply {
            background = Kit.rounded(p.surfaceSunken, 12f, p.lineStrong, 2f)
            val ph = Ui.dp(16)
            setPadding(ph, Ui.dp(10), ph, Ui.dp(10))
        }
        left.addView(field, Kit.lp(topDp = 14))
        val rangeText = "${Commands.plain(min)} to ${Commands.plain(max)} $unit".trim()
        val range = Kit.text(a, rangeText, 18f, p.ink2)
        left.addView(range, Kit.lp(topDp = 8))

        // A pre-filled value looks selected, because the first digit replaces it.
        fun refresh() {
            field.text = SpannableString(entry.text.ifEmpty { "0" }).apply {
                if (entry.fresh) setSpan(BackgroundColorSpan(p.accentTint), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            field.setTextColor(if (entry.text.isEmpty()) p.stale else p.ink)
            range.text = rangeText
            range.setTextColor(p.ink2)
        }
        refresh()

        if (quick.isNotEmpty()) {
            val row = Kit.row(a)
            quick.forEachIndexed { i, v ->
                val b = ActionButton(a, Commands.plain(v), ActionButton.Style.SECONDARY, heightDp = 64)
                b.onTap = { entry.set(v); refresh() }
                row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = Ui.dp(8) })
            }
            left.addView(row, Kit.lp(topDp = 12))
        }
        left.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))

        val row = Kit.row(a)
        val cancel = ActionButton(a, "Cancel", ActionButton.Style.SECONDARY)
        val ok = ActionButton(a, "OK", ActionButton.Style.PRIMARY)
        cancel.onTap = { d.dismiss() }
        ok.onTap = {
            val v = entry.value
            if (v == null || v < min || v > max) {
                range.text = Kit.marked("✗ Must be $rangeText")
                range.setTextColor(p.critText)
            } else {
                d.dismiss()
                onOk(v)
            }
        }
        row.addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(ok, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(12) })
        left.addView(row, Kit.lp(topDp = 12))
        card.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        val grid = GridLayout(a).apply { columnCount = 3 }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", if (decimals > 0) "." else "", "0", KeypadEntry.BACKSPACE)
        for (k in keys) {
            val back = k == KeypadEntry.BACKSPACE
            val b = ActionButton(a, if (back) "" else k, ActionButton.Style.SECONDARY, heightDp = KEY_H, textDp = 30f)
            if (back) {
                b.icon = Icon.BACKSPACE
                b.contentDescription = "Delete last digit"
            }
            b.onTap = {
                entry.press(k)
                refresh()
            }
            if (k.isEmpty()) b.visibility = View.INVISIBLE
            grid.addView(b, GridLayout.LayoutParams().apply {
                width = Ui.dp(KEY_W)
                height = Ui.dp(KEY_H)
                setMargins(Ui.dp(5), Ui.dp(5), Ui.dp(5), Ui.dp(5))
            })
        }
        card.addView(grid, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 20))

        d.setContentView(card)
        d.show()
        val dm = a.resources.displayMetrics
        d.window?.setLayout(min(Ui.dp(740), dm.widthPixels - Ui.dp(24)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** The report card of any drive; a tap anywhere closes it. */
    fun report(a: Activity, rep: TripReport, title: String) {
        val d = base(a)
        val v = ReportView(a, rep, title)
        v.setOnClickListener { d.dismiss() }
        d.setContentView(v)
        d.setCanceledOnTouchOutside(true)
        d.show()
        d.window?.setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private const val KEY_W = 96
    private const val KEY_H = 80
}

/** [ReportCard] as a view of its own size. */
@SuppressLint("ViewConstructor")
class ReportView(ctx: Context, private val rep: TripReport, private val title: String) : View(ctx) {
    private val brush = Brush()
    private val card = ReportCard(ctx, brush)
    private val area = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dm = resources.displayMetrics
        val w = min(Ui.dp(ReportCard.WIDTH + 4), dm.widthPixels - Ui.dp(24f))
        setMeasuredDimension(w.toInt(), (w * (ReportCard.HEIGHT + 4) / (ReportCard.WIDTH + 4)).toInt())
    }

    override fun onDraw(c: Canvas) {
        brush.u = width / (ReportCard.WIDTH + 4)
        area.set(0f, 0f, width.toFloat(), height.toFloat())
        card.draw(c, rep, area, title)
    }
}
