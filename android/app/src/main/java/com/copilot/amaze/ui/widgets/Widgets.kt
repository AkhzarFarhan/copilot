package com.copilot.amaze.ui.widgets

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Icons
import com.copilot.amaze.ui.Look
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Tone
import com.copilot.amaze.ui.Ui

/** Small builders for plain views, all sized through [Ui.dp]. */
object Kit {
    fun card(ctx: Context, padDp: Int = 24): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Theme.p.surface, 20f, Theme.p.line, Theme.p.border)
        val p = Ui.dp(padDp)
        setPadding(p, p, p, p)
    }

    fun rounded(fill: Int, radiusDp: Float, stroke: Int? = null, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = Ui.dp(radiusDp)
            if (stroke != null) setStroke(maxOf(1, Ui.dp(strokeDp).toInt()), stroke)
        }

    fun text(ctx: Context, s: CharSequence, sizeDp: Float, color: Int, face: android.graphics.Typeface = Ui.regular, lines: Int = 0): TextView =
        TextView(ctx).apply {
            text = s
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.dp(sizeDp))
            setTextColor(color)
            typeface = face
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setLineSpacing(0f, 1.15f)
            if (lines > 0) {
                maxLines = lines
                ellipsize = TextUtils.TruncateAt.END
            }
        }

    fun title(ctx: Context, s: String) = text(ctx, s, 24f, Theme.p.ink, Ui.bold, 1)
    fun body(ctx: Context, s: CharSequence) = text(ctx, s, 20f, Theme.p.ink2)
    fun caption(ctx: Context, s: CharSequence) = text(ctx, s, 16f, Theme.p.ink3)
    /** Heading over a control. */
    fun heading(ctx: Context, s: String) = text(ctx, s, 20f, Theme.p.ink, Ui.medium)

    fun space(ctx: Context, dp: Int): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(dp)) }

    fun row(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun col(ctx: Context): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    fun lp(w: Int = LinearLayout.LayoutParams.MATCH_PARENT, h: Int = LinearLayout.LayoutParams.WRAP_CONTENT, weight: Float = 0f, topDp: Int = 0, startDp: Int = 0, bottomDp: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply {
            topMargin = Ui.dp(topDp)
            leftMargin = Ui.dp(startDp)
            bottomMargin = Ui.dp(bottomDp)
        }

    fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(Theme.p.line)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, Ui.dp(1)))
    }

    /** [s] with ✓ and ✗ replaced by drawn icons: many head units have no such letters in their fonts. In [mono] text the icon keeps the width of a letter. */
    fun marked(s: CharSequence, mono: Boolean = false): CharSequence {
        if (s.none { it == '✓' || it == '✗' }) return s
        val sb = android.text.SpannableStringBuilder(s)
        for (i in s.indices) {
            val icon = when (s[i]) { '✓' -> Icon.CHECK; '✗' -> Icon.CLOSE; else -> null } ?: continue
            sb.setSpan(IconSpan(icon, mono), i, i + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return sb
    }

    fun setIfChanged(tv: TextView, s: CharSequence, color: Int? = null) {
        if (tv.text.toString() != s.toString()) tv.text = s
        if (color != null && tv.currentTextColor != color) tv.setTextColor(color)
    }
}

/** Draws an [Icon] in place of one character, in the colour and size of the text around it. */
class IconSpan(private val icon: Icon, private val mono: Boolean = false) : android.text.style.ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return width(paint).toInt()
    }

    private fun width(paint: Paint) = if (mono) paint.measureText("0") else paint.textSize * 0.95f

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val size = paint.textSize
        Icons.draw(canvas, icon, x + width(paint) / 2, y - size * 0.34f, size * 0.95f, paint.color)
    }
}

/** Round mark of one choice in a list: filled with a tick when chosen. */
class RadioMark(ctx: Context) : View(ctx) {
    var checked = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(Ui.dp(32), Ui.dp(32))

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        val r = width / 2f - Ui.dp(1.5f)
        paint.style = if (checked) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = Ui.dp(2f)
        paint.color = if (checked) p.accent else p.lineStrong
        c.drawCircle(width / 2f, height / 2f, r, paint)
        if (checked) Icons.draw(c, Icon.CHECK, width / 2f, height / 2f, Ui.dp(20f), p.onAccent)
    }
}

/**
 * Command / action button (ANDROID_UI_SPEC 4): primary, secondary or danger,
 * with pressed colour, driving-lock style and the command feedback states
 * (spinner while waiting, check when the reply arrived, "No reply" after 3 s).
 */
@SuppressLint("ViewConstructor")
class ActionButton(ctx: Context, var label: String, val style: Style = Style.SECONDARY, private val heightDp: Int = 72, private val textDp: Float = 20f) : View(ctx) {
    enum class Style { PRIMARY, SECONDARY, DANGER }

    var onTap: (() -> Unit)? = null
    /** Disabled by the driving lock: drawn at 40 %, a tap calls [onLockedTap]. */
    var locked = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var onLockedTap: (() -> Unit)? = null
    var icon: Icon? = null

    private enum class State { IDLE, PENDING, DONE, FAILED }

    private var state = State.IDLE
    private var stateAt = 0L
    private var failText = "No reply"
    private var expect: ((Snapshot) -> Boolean)? = null
    private var pressed = false

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium; textAlign = Paint.Align.CENTER; fontFeatureSettings = "tnum" }
    private val spin = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val r = RectF()

    init {
        isClickable = true
        contentDescription = label
    }

    /** Waits for [until] to become true on a later snapshot (or 3 s → "No reply"). */
    fun pending(until: ((Snapshot) -> Boolean)?) {
        if (until == null) {
            done()
            return
        }
        expect = until
        state = State.PENDING
        stateAt = SystemClock.elapsedRealtime()
        invalidate()
    }

    fun done() {
        expect = null
        state = State.DONE
        stateAt = SystemClock.elapsedRealtime()
        invalidate()
    }

    fun fail(text: String) {
        expect = null
        failText = text
        state = State.FAILED
        stateAt = SystemClock.elapsedRealtime()
        invalidate()
    }

    /** Called with each new snapshot. */
    fun check(s: Snapshot) {
        val now = SystemClock.elapsedRealtime()
        when (state) {
            State.PENDING -> {
                if (expect?.invoke(s) == true) done()
                else if (now - stateAt > 3_000) fail("No reply")
            }
            State.DONE -> if (now - stateAt > 1_500) { state = State.IDLE; invalidate() }
            State.FAILED -> if (now - stateAt > 3_000) { state = State.IDLE; invalidate() }
            State.IDLE -> {}
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        text.textSize = Ui.dp(textDp)
        val want = (text.measureText(label) + Ui.dp(48f) + (if (icon != null) Ui.dp(32f) else 0f)).toInt()
        val w = resolveSize(want, widthMeasureSpec)
        setMeasuredDimension(w, Ui.dp(heightDp))
    }

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        val inset = Ui.dp(1f)
        r.set(inset, inset, width - inset, height - inset)
        val rad = Ui.dp(14f)
        val fg: Int
        when (style) {
            Style.PRIMARY -> {
                bg.color = if (pressed) p.accentPressed else p.accent
                c.drawRoundRect(r, rad, rad, bg)
                fg = p.onAccent
            }
            Style.SECONDARY, Style.DANGER -> {
                bg.color = if (pressed) p.surfaceSunken else p.surface
                c.drawRoundRect(r, rad, rad, bg)
                border.strokeWidth = Ui.dp(1.5f)
                border.color = if (style == Style.DANGER) p.crit else p.lineStrong
                c.drawRoundRect(r, rad, rad, border)
                fg = if (style == Style.DANGER) p.critText else p.ink
            }
        }
        val alpha = if (locked) 102 else 255
        text.textSize = Ui.dp(textDp)
        text.color = if (state == State.FAILED) (if (style == Style.PRIMARY) p.onAccent else p.critText) else fg
        text.alpha = alpha
        if (label.isEmpty()) {
            icon?.let { Icons.draw(c, it, width / 2f, height / 2f, Ui.dp(30f), withAlpha(fg, alpha)) }
            return
        }
        val label = if (state == State.FAILED) failText else label
        Ui.fit(text, label, width - Ui.dp(24f) - (if (state != State.IDLE || icon != null) Ui.dp(32f) else 0f), Ui.dp(textDp))
        val tw = text.measureText(label)
        val showIcon = state == State.PENDING || state == State.DONE || icon != null
        val iconSize = Ui.dp(22f)
        val total = tw + if (showIcon) iconSize + Ui.dp(10f) else 0f
        val left = (width - total) / 2
        val fm = text.fontMetrics
        val base = height / 2f - (fm.ascent + fm.descent) / 2
        if (showIcon) {
            val cx = left + iconSize / 2
            val cy = height / 2f
            when (state) {
                State.PENDING -> {
                    spin.color = if (style == Style.PRIMARY) p.onAccent else p.accent
                    spin.strokeWidth = Ui.dp(2.5f)
                    val a = ((SystemClock.uptimeMillis() % 1000) / 1000f) * 360f
                    r.set(cx - iconSize / 2.4f, cy - iconSize / 2.4f, cx + iconSize / 2.4f, cy + iconSize / 2.4f)
                    c.drawArc(r, a, 270f, false, spin)
                    postInvalidateDelayed(32)
                }
                State.DONE -> Icons.draw(c, Icon.CHECK, cx, cy, iconSize, if (style == Style.PRIMARY) p.onAccent else p.good)
                else -> icon?.let { Icons.draw(c, it, cx, cy, iconSize, withAlpha(fg, alpha)) }
            }
            c.drawText(label, left + iconSize + Ui.dp(10f) + tw / 2, base, text)
        } else {
            c.drawText(label, width / 2f, base, text)
        }
    }

    private fun withAlpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a shl 24)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressed = true; invalidate() }
            MotionEvent.ACTION_CANCEL -> { pressed = false; invalidate() }
            MotionEvent.ACTION_UP -> {
                val inside = e.x in 0f..width.toFloat() && e.y in 0f..height.toFloat()
                pressed = false
                invalidate()
                if (inside) {
                    if (locked) onLockedTap?.invoke()
                    else if (state != State.PENDING) onTap?.invoke()
                }
            }
        }
        return true
    }
}

/** Switch 64×36 dp, track lineStrong/accent, with a tick in the knob when on (ANDROID_UI_SPEC 4). */
class Toggle(ctx: Context) : View(ctx) {
    var checked = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(Ui.dp(64), Ui.dp(36))

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        paint.color = if (checked) p.accent else p.lineStrong
        c.drawRoundRect(r, height / 2f, height / 2f, paint)
        paint.color = if (checked) p.onAccent else p.surface
        val knob = Ui.dp(14f)
        val cx = if (checked) width - height / 2f else height / 2f
        c.drawCircle(cx, height / 2f, knob, paint)
        if (checked) Icons.draw(c, Icon.CHECK, cx, height / 2f, Ui.dp(20f), p.accent)
    }
}

/** One choice out of a few; the chosen one is filled with the accent tint and outlined (ANDROID_UI_SPEC 4). */
class Segmented(ctx: Context, private val items: List<String>, selected: Int, private val onSelect: (Int) -> Unit) : View(ctx) {
    var selected = selected
        set(v) { if (field != v) { field = v; invalidate() } }
    var locked = false
    var onLockedTap: (() -> Unit)? = null
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Ui.medium }
    private val r = RectF()

    init { isClickable = true }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        text.textSize = Ui.dp(18f)
        val want = items.sumOf { maxOf(text.measureText(it) + Ui.dp(40f), Ui.dp(76f)).toDouble() }.toInt()
        setMeasuredDimension(resolveSize(want, widthMeasureSpec), Ui.dp(64))
    }

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        val rad = Ui.dp(14f)
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        bg.color = p.surfaceSunken
        c.drawRoundRect(r, rad, rad, bg)
        val w = width.toFloat() / items.size
        val pad = Ui.dp(4f)
        text.textSize = Ui.dp(18f)
        items.forEachIndexed { i, s ->
            if (i == selected) {
                r.set(i * w + pad, pad, (i + 1) * w - pad, height - pad)
                bg.color = p.accentTint
                c.drawRoundRect(r, rad - pad, rad - pad, bg)
                border.color = p.accent
                border.strokeWidth = Ui.dp(1.5f)
                c.drawRoundRect(r, rad - pad, rad - pad, border)
            }
            text.color = if (i == selected) p.accent else p.ink2
            text.alpha = if (locked) 102 else 255
            Ui.fit(text, s, w - Ui.dp(16f), Ui.dp(18f))
            val fm = text.fontMetrics
            c.drawText(s, i * w + w / 2, height / 2f - (fm.ascent + fm.descent) / 2, text)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            if (locked) { onLockedTap?.invoke(); return true }
            val i = (e.x / (width.toFloat() / items.size)).toInt().coerceIn(0, items.size - 1)
            if (i != selected) {
                selected = i
                onSelect(i)
            }
        }
        return true
    }
}

/** Chip: 38 dp, fully rounded, 16 dp medium; a warning one carries a triangle (ANDROID_UI_SPEC 4). */
class Chip(ctx: Context) : View(ctx) {
    enum class Kind { NEUTRAL, GOOD, WARN, CRIT, INFO }

    private var label = ""
    private var kind = Kind.NEUTRAL
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium; fontFeatureSettings = "tnum" }
    private val r = RectF()

    fun set(label: String, kind: Kind) {
        if (label == this.label && kind == this.kind) return
        val relayout = label.length != this.label.length || icon(kind) != icon(this.kind)
        this.label = label
        this.kind = kind
        if (relayout) requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        text.textSize = Ui.dp(16f)
        val w = text.measureText(label) + Ui.dp(28f) + if (icon(kind) != null) Ui.dp(24f) else 0f
        setMeasuredDimension(w.toInt() + 1, Ui.dp(38))
    }

    override fun onDraw(c: Canvas) {
        val look = look(kind)
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        bg.color = look.fill
        c.drawRoundRect(r, height / 2f, height / 2f, bg)
        if (look.border != look.fill) {
            val bw = maxOf(1f, Ui.dp(1.5f))
            border.color = look.border
            border.strokeWidth = bw
            r.inset(bw / 2f, bw / 2f)
            c.drawRoundRect(r, (height - bw) / 2f, (height - bw) / 2f, border)
        }
        var x = Ui.dp(14f)
        icon(kind)?.let {
            Icons.draw(c, it, x + Ui.dp(8f), height / 2f, Ui.dp(18f), look.ink)
            x += Ui.dp(24f)
        }
        text.color = look.ink
        text.textSize = Ui.dp(16f)
        val fm = text.fontMetrics
        c.drawText(label, x, height / 2f - (fm.ascent + fm.descent) / 2, text)
    }

    companion object {
        fun look(k: Kind): Look {
            val p = Theme.p
            return when (k) {
                Kind.NEUTRAL -> p.quietChip
                Kind.GOOD -> p.goodChip
                Kind.INFO -> p.infoChip
                Kind.WARN -> p.warnCard
                Kind.CRIT -> p.critCard
            }
        }

        fun icon(k: Kind): Icon? = if (k == Kind.WARN || k == Kind.CRIT) Icon.ALERT else null
    }
}

/** Tile: label on top, big value with a small unit, optional caption (ANDROID_UI_SPEC 4). */
class Tile(ctx: Context, private val labelText: String, private val valueDp: Float = 46f, private val heightDp: Int = 132) : View(ctx) {
    private var value = "--"
    private var unit = ""
    private var caption = ""
    private var tone = Tone.NONE
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium }
    private val v = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.bold; fontFeatureSettings = "tnum" }
    private val u = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium }
    private val cap = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { fontFeatureSettings = "tnum"; typeface = Ui.regular }
    private val r = RectF()

    /** A warning [tone] changes the whole tile and adds a triangle, so it never depends on colour alone. */
    fun set(value: String, unit: String = "", caption: String = "", tone: Tone = Tone.NONE) {
        if (value == this.value && unit == this.unit && caption == this.caption && tone == this.tone) return
        this.value = value; this.unit = unit; this.caption = caption; this.tone = tone
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(resolveSize(Ui.dp(200), widthMeasureSpec), Ui.dp(heightDp))

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        val look = p.look(tone)
        val warn = tone == Tone.WARN || tone == Tone.CRIT
        val quiet = if (warn) look.ink2 else p.ink3
        val bw = maxOf(1f, Ui.dp(if (tone == Tone.WARN) maxOf(2.2f, p.border) else p.border))
        val inset = bw / 2f
        r.set(inset, inset, width - inset, height - inset)
        bg.color = look.fill
        c.drawRoundRect(r, Ui.dp(16f), Ui.dp(16f), bg)
        border.color = look.border
        border.strokeWidth = bw
        c.drawRoundRect(r, Ui.dp(16f), Ui.dp(16f), border)
        val pad = Ui.dp(16f)
        lab.textSize = Ui.dp(16f)
        lab.color = quiet
        val labelBase = pad - lab.fontMetrics.ascent * 0.82f
        var x = pad
        if (warn) {
            Icons.draw(c, Icon.ALERT, x + Ui.dp(9f), labelBase - Ui.dp(6f), Ui.dp(19f), look.ink)
            x += Ui.dp(24f)
        }
        c.drawText(labelText, x, labelBase, lab)

        v.color = if (value == "--") p.stale else if (warn) look.ink else p.text(tone)
        u.color = quiet
        u.textSize = maxOf(Ui.dp(16f), Ui.dp(valueDp) * 0.4f)
        val unitW = if (unit.isNotEmpty()) u.measureText(unit) + Ui.dp(6f) else 0f
        Ui.fit(v, value, width - pad * 2 - unitW, Ui.dp(valueDp))
        // The value stands on the same line with and without a caption
        val valueBase = height - pad - Ui.dp(if (heightDp >= 120) 26f else 0f)
        val base = if (caption.isEmpty() || heightDp >= 120) valueBase else height - pad - Ui.dp(20f)
        c.drawText(value, pad, base, v)
        if (unit.isNotEmpty()) c.drawText(unit, pad + v.measureText(value) + Ui.dp(6f), base, u)
        if (caption.isNotEmpty()) {
            cap.textSize = Ui.dp(16f)
            cap.color = quiet
            c.drawText(TextUtils.ellipsize(caption, cap, width - pad * 2, TextUtils.TruncateAt.END).toString(),
                pad, height - pad + Ui.dp(2f), cap)
        }
    }
}

/** Horizontal bar with optional marker and right-aligned value (brake heat, misfire, efficiency). */
class BarView(ctx: Context, private val heightDp: Int = 28) : View(ctx) {
    /** Space for a triangle in front of the value, so that a bad bar is not only another colour. */
    var alertRoom = false
    var alert = false
    var fraction = 0f
    var color = 0
    var marker: Float? = null
    var valueText = ""
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.bold; fontFeatureSettings = "tnum"; textAlign = Paint.Align.RIGHT }
    private val r = RectF()

    fun set(fraction: Float, color: Int, value: String, marker: Float? = null) {
        this.fraction = fraction.coerceIn(0f, 1f); this.color = color; valueText = value; this.marker = marker
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(resolveSize(Ui.dp(200), widthMeasureSpec), Ui.dp(heightDp))

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        text.textSize = Ui.dp(18f)
        text.color = p.ink
        val tw = if (valueText.isEmpty()) 0f else maxOf(text.measureText("000/000"), text.measureText(valueText)) + Ui.dp(if (alertRoom) 40f else 12f)
        val track = Ui.dp(16f)
        val top = (height - track) / 2
        r.set(0f, top, width - tw, top + track)
        paint.color = p.track
        c.drawRoundRect(r, track / 2, track / 2, paint)
        if (fraction > 0f) {
            r.right = r.left + maxOf(track, (width - tw) * fraction)
            paint.color = color
            c.drawRoundRect(r, track / 2, track / 2, paint)
        }
        marker?.let { m ->
            paint.color = p.ink
            val x = (width - tw) * m.coerceIn(0f, 1f)
            c.drawRect(x - Ui.dp(1.25f), top - Ui.dp(4f), x + Ui.dp(1.25f), top + track + Ui.dp(4f), paint)
        }
        if (valueText.isNotEmpty()) {
            val fm = text.fontMetrics
            c.drawText(valueText, width.toFloat(), height / 2f - (fm.ascent + fm.descent) / 2, text)
            if (alert) Icons.draw(c, Icon.ALERT, width - text.measureText(valueText) - Ui.dp(15f), height / 2f, Ui.dp(20f), color)
        }
    }
}

/** Sparkline: 2 dp line, last point dot, optional good band (ANDROID_UI_SPEC 4). */
class Spark(ctx: Context, private val heightDp: Int = 56) : View(ctx) {
    private var values: List<Double> = emptyList()
    private var band: Pair<Double, Double>? = null
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()

    fun set(values: List<Double>, band: Pair<Double, Double>? = null) {
        if (values == this.values && band == this.band) return
        this.values = values.takeLast(60)
        this.band = band
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(resolveSize(Ui.dp(200), widthMeasureSpec), Ui.dp(heightDp))

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        if (values.isEmpty()) return
        var lo = values.min()
        var hi = values.max()
        band?.let { lo = minOf(lo, it.first); hi = maxOf(hi, it.second) }
        if (hi - lo < 1e-6) { hi += 1; lo -= 1 }
        val pad = Ui.dp(6f)
        fun y(v: Double) = (height - pad - (v - lo) / (hi - lo) * (height - 2 * pad)).toFloat()
        band?.let {
            fill.color = p.goodTint
            c.drawRect(0f, y(it.second), width.toFloat(), y(it.first), fill)
        }
        path.reset()
        val step = if (values.size > 1) (width - 2 * pad) / (values.size - 1) else 0f
        values.forEachIndexed { i, v ->
            val x = pad + i * step
            if (i == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
        }
        line.color = p.ink2
        line.strokeWidth = Ui.dp(2f)
        c.drawPath(path, line)
        fill.color = p.ink
        c.drawCircle(pad + (values.size - 1) * step, y(values.last()), Ui.dp(3f), fill)
    }
}
