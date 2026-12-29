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
    private val openDialogs = ArrayList<java.lang.ref.WeakReference<Dialog>>()

    /** Dismisses any currently open modal dialogs so a Day/Night theme flip never leaves a stale-palette dialog floating. */
    fun dismissActive() {
        val copy = openDialogs.mapNotNull { it.get() }
        openDialogs.clear()
        for (d in copy) {
            try {
                if (d.isShowing) d.dismiss()
            } catch (_: Exception) {
            }
        }
    }

    private fun base(a: Activity): Dialog = Dialog(a).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setWindowAnimations(0)
        window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window?.setDimAmount(0.45f)
        openDialogs.removeAll { it.get()?.isShowing != true }
        openDialogs.add(java.lang.ref.WeakReference(this))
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

    /**
     * Single-sheet 2-column landscape Fill-Up dialog: Litres + Price per litre (pre-filled) +
     * Full-tank toggle + quick presets on the left, 3x4 keypad on the right. No scrolling,
     * replaces the old 3-dialog chain.
     */
    fun fillUp(
        a: Activity,
        initialPrice: Double?,
        kmSinceFill: Double,
        onSave: (litres: Double, price: Double, full: Boolean) -> Unit
    ) {
        val p = Theme.p
        val d = base(a)
        val card = Kit.card(a, padDp = 18).apply { orientation = LinearLayout.HORIZONTAL }
        val left = Kit.col(a)
        left.addView(Kit.text(a, "Record a fill-up", 24f, p.ink, Ui.bold, 1))

        val litresEntry = KeypadEntry(null)
        val priceEntry = KeypadEntry(initialPrice ?: 105.0)
        var focusLitres = true
        var fullTank = true

        val fieldsRow = Kit.row(a)
        val litresBox = Kit.col(a).apply {
            minimumHeight = Ui.dp(76)
            setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8))
            isClickable = true
        }
        val litresLbl = Kit.text(a, "LITRES (L)", 14f, p.accent, Ui.bold, 1)
        val litresVal = Kit.text(a, "", 34f, p.ink, Ui.num, 1)
        litresBox.addView(litresLbl)
        litresBox.addView(litresVal, Kit.lp(topDp = 2))

        val priceBox = Kit.col(a).apply {
            minimumHeight = Ui.dp(76)
            setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8))
            isClickable = true
        }
        val priceLbl = Kit.text(a, "PRICE (₹/L)", 14f, p.ink3, Ui.bold, 1)
        val priceVal = Kit.text(a, "", 34f, p.ink, Ui.num, 1)
        priceBox.addView(priceLbl)
        priceBox.addView(priceVal, Kit.lp(topDp = 2))

        fieldsRow.addView(litresBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fieldsRow.addView(priceBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = Ui.dp(10) })
        left.addView(fieldsRow, Kit.lp(topDp = 10))

        val quickRow = Kit.row(a)
        val quickValuesLitres = listOf(10.0, 20.0, 30.0, 35.0)
        val basePrice = (initialPrice ?: 105.0)
        val quickValuesPrice = listOf(
            (basePrice - 2.0).coerceAtLeast(50.0),
            basePrice,
            (basePrice + 2.0).coerceAtMost(250.0),
            105.0
        ).distinct().take(4)
        val quickBtns = (0 until 4).map { idx ->
            ActionButton(a, "", ActionButton.Style.SECONDARY, heightDp = 64).also { b ->
                quickRow.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) leftMargin = Ui.dp(8)
                })
            }
        }
        left.addView(quickRow, Kit.lp(topDp = 10))

        val fullRow = Kit.row(a).apply {
            minimumHeight = Ui.dp(64)
            background = Kit.rounded(p.surfaceSunken, 12f, p.line, 1f)
            setPadding(Ui.dp(14), Ui.dp(6), Ui.dp(14), Ui.dp(6))
            isClickable = true
        }
        val fullLabel = Kit.text(a, "Filled tank to full", 19f, p.ink, Ui.medium, 1)
        val fullToggle = Toggle(a).apply { checked = fullTank }
        fullRow.addView(fullLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        fullRow.addView(fullToggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        left.addView(fullRow, Kit.lp(topDp = 10))

        val status = Kit.text(a, "", 17f, p.ink2, Ui.regular, 1)
        left.addView(status, Kit.lp(topDp = 8))
        left.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))

        fun refresh() {
            litresBox.background = Kit.rounded(p.surfaceSunken, 12f, if (focusLitres) p.accent else p.lineStrong, if (focusLitres) 2.5f else 1.5f)
            priceBox.background = Kit.rounded(p.surfaceSunken, 12f, if (!focusLitres) p.accent else p.lineStrong, if (!focusLitres) 2.5f else 1.5f)
            litresLbl.setTextColor(if (focusLitres) p.accent else p.ink3)
            priceLbl.setTextColor(if (!focusLitres) p.accent else p.ink3)

            litresVal.text = SpannableString(litresEntry.text.ifEmpty { "0" }).apply {
                if (focusLitres && litresEntry.fresh && litresEntry.text.isNotEmpty()) {
                    setSpan(BackgroundColorSpan(p.accentTint), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            litresVal.setTextColor(if (litresEntry.text.isEmpty()) p.stale else p.ink)

            priceVal.text = SpannableString(priceEntry.text.ifEmpty { "0" }).apply {
                if (!focusLitres && priceEntry.fresh && priceEntry.text.isNotEmpty()) {
                    setSpan(BackgroundColorSpan(p.accentTint), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            priceVal.setTextColor(if (priceEntry.text.isEmpty()) p.stale else p.ink)

            val presets = if (focusLitres) quickValuesLitres else quickValuesPrice
            quickBtns.forEachIndexed { idx, btn ->
                val v = presets.getOrNull(idx)
                if (v == null) {
                    btn.visibility = View.INVISIBLE
                } else {
                    btn.visibility = View.VISIBLE
                    val lbl = if (focusLitres) "${Commands.plain(v)} L" else "₹${Commands.plain(v)}"
                    btn.label = lbl
                    btn.contentDescription = lbl
                    btn.invalidate()
                    btn.onTap = {
                        if (focusLitres) litresEntry.set(v) else priceEntry.set(v)
                        refresh()
                    }
                }
            }

            val lv = litresEntry.value
            val pv = priceEntry.value
            val totalStr = if (lv != null && pv != null && lv > 0 && pv > 0) {
                "Total ${com.copilot.amaze.core.Fmt.money(lv * pv)}"
            } else {
                "Enter litres (0.5 to 60 L)"
            }
            val kmStr = if (kmSinceFill >= 0.1) " · ${com.copilot.amaze.core.Fmt.km(kmSinceFill)} km since fill" else ""
            status.text = totalStr + kmStr
            status.setTextColor(p.ink2)
        }

        litresBox.setOnClickListener { focusLitres = true; refresh() }
        priceBox.setOnClickListener { focusLitres = false; refresh() }
        fullRow.setOnClickListener {
            fullTank = !fullTank
            fullToggle.checked = fullTank
        }
        refresh()

        val actionRow = Kit.row(a)
        val cancel = ActionButton(a, "Cancel", ActionButton.Style.SECONDARY, heightDp = 64)
        val save = ActionButton(a, "Save fill-up", ActionButton.Style.PRIMARY, heightDp = 64)
        cancel.onTap = { d.dismiss() }
        save.onTap = {
            val lv = litresEntry.value
            val pv = priceEntry.value
            when {
                lv == null || lv < 0.5 || lv > 60.0 -> {
                    focusLitres = true
                    refresh()
                    status.text = Kit.marked("✗ Litres must be 0.5 to 60 L")
                    status.setTextColor(p.critText)
                }
                pv == null || pv < 50.0 || pv > 250.0 -> {
                    focusLitres = false
                    refresh()
                    status.text = Kit.marked("✗ Price must be ₹50 to ₹250")
                    status.setTextColor(p.critText)
                }
                else -> {
                    d.dismiss()
                    onSave(lv, pv, fullTank)
                }
            }
        }
        actionRow.addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(save, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.25f).apply { leftMargin = Ui.dp(12) })
        left.addView(actionRow, Kit.lp(topDp = 10))
        card.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        val grid = GridLayout(a).apply { columnCount = 3 }
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", KeypadEntry.BACKSPACE)
        for (k in keys) {
            val back = k == KeypadEntry.BACKSPACE
            val b = ActionButton(a, if (back) "" else k, ActionButton.Style.SECONDARY, heightDp = KEY_H, textDp = 30f)
            if (back) {
                b.icon = Icon.BACKSPACE
                b.contentDescription = "Delete last digit"
            }
            b.onTap = {
                if (focusLitres) litresEntry.press(k) else priceEntry.press(k)
                refresh()
            }
            grid.addView(b, GridLayout.LayoutParams().apply {
                width = Ui.dp(KEY_W)
                height = Ui.dp(KEY_H)
                setMargins(Ui.dp(5), Ui.dp(5), Ui.dp(5), Ui.dp(5))
            })
        }
        card.addView(grid, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 18))

        d.setContentView(card)
        d.show()
        val dm = a.resources.displayMetrics
        d.window?.setLayout(min(Ui.dp(820), dm.widthPixels - Ui.dp(24)), ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** The report card of any drive; a tap anywhere closes it (with a brief guard against accidental double-taps). */
    fun report(a: Activity, rep: TripReport, title: String) {
        val d = base(a)
        val openedAt = android.os.SystemClock.uptimeMillis()
        val v = ReportView(a, rep, title)
        v.setOnClickListener {
            if (android.os.SystemClock.uptimeMillis() - openedAt >= 350L) d.dismiss()
        }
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
