package com.copilot.amaze.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.copilot.amaze.core.Banner
import com.copilot.amaze.core.CarState
import com.copilot.amaze.core.Fmt
import com.copilot.amaze.core.Snapshot

/** Left navigation rail: 6 items, icon + label (ANDROID_UI_SPEC 3). */
@SuppressLint("ViewConstructor")
class RailView(ctx: Context, private val onSelect: (Int) -> Unit) : View(ctx) {
    private val items = listOf(Icon.DRIVE to "Drive", Icon.TRIP to "Trip", Icon.HEALTH to "Health",
        Icon.TOOLS to "Tools", Icon.SETTINGS to "Settings", Icon.DIAG to "Diag")
    var selected = 0
        set(v) { if (field != v) { field = v; invalidate() } }
    var settingsBadge = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** True when the rail sits on the right edge of the screen (right-hand-drive cabins). */
    var onRight = false
        set(v) { if (field != v) { field = v; invalidate() } }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium; textAlign = Paint.Align.CENTER }
    private val r = RectF()
    private var pressedIndex = -1

    private fun itemH(): Float = minOf(Ui.dp(88f), (height - Ui.dp(16f)) / items.size)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(Ui.dp(96), MeasureSpec.getSize(heightMeasureSpec))

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        c.drawColor(p.surface)
        bg.color = p.line
        val lineW = maxOf(1f, Ui.dp(1f))
        if (onRight) c.drawRect(0f, 0f, lineW, height.toFloat(), bg)
        else c.drawRect(width - lineW, 0f, width.toFloat(), height.toFloat(), bg)
        val ih = itemH()
        val top = Ui.dp(8f)
        text.textSize = Ui.dp(16f)
        items.forEachIndexed { i, (icon, label) ->
            val y0 = top + i * ih
            val sel = i == selected
            if (sel || i == pressedIndex) {
                r.set(Ui.dp(8f), y0 + Ui.dp(4f), width - Ui.dp(8f), y0 + ih - Ui.dp(4f))
                bg.color = if (sel) p.accentTint else p.surfaceSunken
                c.drawRoundRect(r, Ui.dp(16f), Ui.dp(16f), bg)
            }
            if (sel) {
                bg.color = p.accent
                val barW = Ui.dp(4f)
                val barL = if (onRight) width - barW else 0f
                c.drawRoundRect(barL, y0 + Ui.dp(18f), barL + barW, y0 + ih - Ui.dp(18f), barW / 2, barW / 2, bg)
            }
            val color = if (sel) p.accent else p.ink2
            val iconSize = minOf(Ui.dp(28f), ih * 0.36f)
            val cy = y0 + ih * 0.38f
            Icons.draw(c, icon, width / 2f, cy, iconSize, color)
            if (i == 4 && settingsBadge) {
                bg.color = p.accent
                c.drawCircle(width / 2f + iconSize * 0.55f, cy - iconSize * 0.40f, Ui.dp(4.5f), bg)
            }
            text.color = color
            text.textSize = minOf(Ui.dp(16f), ih * 0.2f)
            c.drawText(label, width / 2f, y0 + ih * 0.80f, text)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = ((e.y - Ui.dp(8f)) / itemH()).toInt()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressedIndex = i; invalidate() }
            MotionEvent.ACTION_CANCEL -> { pressedIndex = -1; invalidate() }
            MotionEvent.ACTION_UP -> {
                pressedIndex = -1
                invalidate()
                if (i in items.indices) onSelect(i)
            }
        }
        return true
    }
}

/**
 * Status chips: ESP32, OBD x Hz, IMU, PHONE, REC (+ DEMO while the demo plays). A problem gets
 * its own words and a triangle, never only another colour. Tap → Diag / Settings / stop demo.
 */
@SuppressLint("ViewConstructor")
class StatusCluster(ctx: Context, private val onTap: (Tap) -> Unit) : View(ctx) {
    enum class Tap { DIAG, STOP_DEMO, PHONE }
    private class C(val text: String, val tone: Tone, val tap: Tap) {
        val warn get() = tone == Tone.WARN || tone == Tone.CRIT
    }
    private class Hit(val left: Float, val right: Float, val tap: Tap)

    private var chips: List<C> = emptyList()
    private val hits = ArrayList<Hit>()
    private var key = ""
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium; fontFeatureSettings = "tnum" }
    private val r = RectF()

    fun bind(s: Snapshot) {
        val list = ArrayList<C>()
        if (s.demo) list += C("DEMO", Tone.INFO, Tap.STOP_DEMO)
        list += when {
            s.espConnected -> C("ESP32", Tone.GOOD, Tap.DIAG)
            s.link == com.copilot.amaze.core.LinkState.OPEN || s.espEverSeen -> C("ESP32 LOST", Tone.CRIT, Tap.DIAG)
            else -> C("NO ESP32", Tone.NONE, Tap.DIAG)
        }
        val hz = s.obdHz
        list += when {
            !s.espConnected -> C("OBD", Tone.NONE, Tap.DIAG)
            !s.obdConnected -> C("OBD LOST", Tone.CRIT, Tap.DIAG)
            hz == null -> C("OBD", Tone.WARN, Tap.DIAG)
            else -> C("OBD ${Fmt.one(hz)} Hz", if (hz < 3.0) Tone.WARN else Tone.GOOD, Tap.DIAG)
        }
        list += when (s.imuState) {
            CarState.IMU_OK -> C("IMU", Tone.GOOD, Tap.DIAG)
            CarState.IMU_LOST -> C("IMU LOST", Tone.CRIT, Tap.DIAG)
            else -> C("IMU", Tone.NONE, Tap.DIAG)
        }
        list += when {
            s.app.phoneLive -> C("PHONE LIVE", Tone.GOOD, Tap.PHONE)
            s.app.phoneConnected > 0 -> C("PHONE", Tone.GOOD, Tap.PHONE)
            s.app.phonePaired > 0 -> C("PHONE AWAY", Tone.NONE, Tap.PHONE)
            else -> C("PAIR PHONE", Tone.NONE, Tap.PHONE)
        }
        list += C(if (s.recording) "REC" else "REC OFF", if (s.recording) Tone.GOOD else Tone.NONE, Tap.DIAG)
        val k = list.joinToString("|") { it.text + it.tone } + Theme.p.name
        if (k != key) {
            key = k
            chips = list
            requestLayout()
            invalidate()
        }
    }

    /** Space for the dot or triangle in front of the words. */
    private fun lead(c: C) = if (c.warn) Ui.dp(34f) else Ui.dp(28f)

    private fun chipW(c: C): Float {
        text.textSize = Ui.dp(16f)
        return lead(c) + text.measureText(c.text) + Ui.dp(12f) + if (c.tap == Tap.STOP_DEMO) Ui.dp(22f) else 0f
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = chips.sumOf { chipW(it).toDouble() } + Ui.dp(8f) * maxOf(0, chips.size - 1)
        setMeasuredDimension(w.toInt() + Ui.dp(2), Ui.dp(40))
    }

    override fun onDraw(c: Canvas) {
        val p = Theme.p
        var x = width.toFloat() - Ui.dp(1f)
        val h = height.toFloat()
        hits.clear()
        for (chip in chips.reversed()) {
            val w = chipW(chip)
            r.set(x - w, Ui.dp(1f), x, h - Ui.dp(1f))
            hits += Hit(r.left, r.right, chip.tap)
            val look = if (chip.tap == Tap.STOP_DEMO) p.infoChip else p.look(if (chip.warn) chip.tone else Tone.NONE)
            bg.color = look.fill
            c.drawRoundRect(r, h / 2, h / 2, bg)
            border.color = look.border
            border.strokeWidth = maxOf(1f, Ui.dp(1f))
            c.drawRoundRect(r, h / 2, h / 2, border)
            if (chip.warn) {
                Icons.draw(c, Icon.ALERT, r.left + Ui.dp(20f), h / 2, Ui.dp(19f), look.ink)
            } else {
                bg.color = if (chip.tone == Tone.NONE) p.stale else p.mark(chip.tone)
                c.drawCircle(r.left + Ui.dp(17f), h / 2, Ui.dp(5f), bg)
            }
            text.color = if (chip.warn || chip.tap == Tap.STOP_DEMO) look.ink else p.ink2
            val fm = text.fontMetrics
            c.drawText(chip.text, r.left + lead(chip), h / 2 - (fm.ascent + fm.descent) / 2, text)
            if (chip.tap == Tap.STOP_DEMO) Icons.draw(c, Icon.CLOSE, r.right - Ui.dp(19f), h / 2, Ui.dp(18f), look.ink)
            x = r.left - Ui.dp(8f)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val tap = hits.firstOrNull { e.x >= it.left && e.x <= it.right }?.tap ?: Tap.DIAG
            onTap(tap)
        }
        return true
    }
}

/** One alert banner over the top of the content (ANDROID_UI_SPEC 5.2). Tap to dismiss. */
@SuppressLint("ViewConstructor")
class BannerView(ctx: Context, private val onDismiss: () -> Unit) : View(ctx) {
    /** On Drive it covers the bottom bar and nothing else. */
    var heightDp = 88
        set(v) { if (field != v) { field = v; requestLayout() } }
    private var banner: Banner? = null
    private var dismissed: Banner? = null
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    fun bind(next: Banner?) {
        val b = next?.takeIf { it != dismissed }
        if (b == banner) return
        banner = b
        visibility = if (b == null) GONE else VISIBLE
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Ui.dp(heightDp))

    override fun onDraw(c: Canvas) {
        val b = banner ?: return
        val p = Theme.p
        val rad = Ui.dp(if (heightDp < 80) 12f else 16f)
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        val fg: Int
        val iconColor: Int
        val icon: Icon
        when (b.prio) {
            1 -> {
                bg.color = p.crit
                c.drawRoundRect(r, rad, rad, bg)
                if ((SystemClock.uptimeMillis() / 500) % 2 == 0L) {
                    ring.color = p.onCrit
                    ring.strokeWidth = Ui.dp(2f)
                    r.inset(Ui.dp(3f), Ui.dp(3f))
                    c.drawRoundRect(r, rad - Ui.dp(3f), rad - Ui.dp(3f), ring)
                }
                postInvalidateDelayed(500)
                fg = p.onCrit; iconColor = p.onCrit; icon = Icon.ALERT
                text.textSize = Ui.dp(24f); text.typeface = Ui.bold
            }
            2 -> {
                bg.color = p.warnCard.fill
                c.drawRoundRect(r, rad, rad, bg)
                ring.color = p.warnCard.border
                ring.strokeWidth = Ui.dp(2f)
                r.inset(Ui.dp(1f), Ui.dp(1f))
                c.drawRoundRect(r, rad - Ui.dp(1f), rad - Ui.dp(1f), ring)
                fg = p.warnCard.ink; iconColor = p.warnCard.ink; icon = Icon.ALERT
                text.textSize = Ui.dp(22f); text.typeface = Ui.bold
            }
            else -> {
                bg.color = p.infoTint
                c.drawRoundRect(r, rad, rad, bg)
                bg.color = p.info
                c.drawRect(0f, Ui.dp(12f), Ui.dp(8f), height - Ui.dp(12f), bg)
                fg = p.ink; iconColor = p.info; icon = Icon.INFO
                text.textSize = Ui.dp(22f); text.typeface = Ui.medium
            }
        }
        val cy = height / 2f
        Icons.draw(c, icon, Ui.dp(24f) + Ui.dp(16f), cy, Ui.dp(32f), iconColor)
        Icons.draw(c, Icon.CLOSE, width - Ui.dp(36f), cy, Ui.dp(24f), if (b.prio <= 2) fg else p.ink2)
        text.color = fg
        val left = Ui.dp(72f)
        val max = width - left - Ui.dp(72f)
        val shown = android.text.TextUtils.ellipsize(b.text, text, max, android.text.TextUtils.TruncateAt.END).toString()
        val fm = text.fontMetrics
        c.drawText(shown, left, cy - (fm.ascent + fm.descent) / 2, text)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            dismissed = banner
            banner = null
            visibility = GONE
            onDismiss()
        }
        return true
    }
}
