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
        c.drawRect(width - maxOf(1f, Ui.dp(1f)), 0f, width.toFloat(), height.toFloat(), bg)
        val ih = itemH()
        val top = Ui.dp(8f)
        text.textSize = Ui.dp(13f)
        items.forEachIndexed { i, (icon, label) ->
            val y0 = top + i * ih
            val sel = i == selected
            if (sel || i == pressedIndex) {
                r.set(Ui.dp(8f), y0 + Ui.dp(4f), width - Ui.dp(8f), y0 + ih - Ui.dp(4f))
                bg.color = if (sel) p.accentTint else p.surfaceSunken
                c.drawRoundRect(r, Ui.dp(16f), Ui.dp(16f), bg)
            }
            val color = if (sel) p.accent else p.ink2
            val iconSize = minOf(Ui.dp(28f), ih * 0.36f)
            val cy = y0 + ih * 0.40f
            Icons.draw(c, icon, width / 2f, cy, iconSize, color)
            if (i == 4 && settingsBadge) {
                bg.color = p.accent
                c.drawCircle(width / 2f + iconSize * 0.55f, cy - iconSize * 0.40f, Ui.dp(4.5f), bg)
            }
            text.color = color
            text.textSize = minOf(Ui.dp(13f), ih * 0.17f)
            c.drawText(label, width / 2f, y0 + ih * 0.78f, text)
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

/** Status chips: ESP32, OBD x Hz, IMU, PHONE, REC (+ DEMO while the demo plays). Tap → Diag / Settings / stop demo. */
@SuppressLint("ViewConstructor")
class StatusCluster(ctx: Context, private val onTap: (Tap) -> Unit) : View(ctx) {
    enum class Tap { DIAG, STOP_DEMO, PHONE }
    private class C(val text: String, val dot: Int, val tap: Tap)
    private class Hit(val left: Float, val right: Float, val tap: Tap)

    private var chips: List<C> = emptyList()
    private val hits = ArrayList<Hit>()
    private var key = ""
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Ui.medium; fontFeatureSettings = "tnum" }
    private val r = RectF()

    fun bind(s: Snapshot) {
        val p = Theme.p
        val list = ArrayList<C>()
        if (s.demo) list += C("DEMO ✕", p.info, Tap.STOP_DEMO)
        list += C("ESP32", when {
            s.espConnected -> p.good
            s.link == com.copilot.amaze.core.LinkState.OPEN || s.espEverSeen -> p.crit
            else -> p.stale
        }, Tap.DIAG)
        list += C(if (s.obdHz != null && s.obdConnected) "OBD ${Fmt.one(s.obdHz)} Hz" else "OBD", when {
            !s.espConnected -> p.stale
            !s.obdConnected -> p.crit
            (s.obdHz ?: 0.0) < 3.0 -> p.warn
            else -> p.good
        }, Tap.DIAG)
        list += C("IMU", when (s.imuState) {
            CarState.IMU_OK -> p.good
            CarState.IMU_LOST -> p.crit
            else -> p.stale
        }, Tap.DIAG)
        val (phoneLabel, phoneDot) = when {
            s.app.phoneLive -> "PHONE LIVE" to p.good
            s.app.phoneConnected > 0 -> "PHONE" to p.good
            s.app.phonePaired > 0 -> "PHONE" to p.warn
            else -> "PAIR PHONE" to p.stale
        }
        list += C(phoneLabel, phoneDot, Tap.PHONE)
        list += C("REC", if (s.recording) p.crit else p.stale, Tap.DIAG)
        val k = list.joinToString("|") { it.text + it.dot } + p.night
        if (k != key) {
            key = k
            chips = list
            requestLayout()
            invalidate()
        }
    }

    private fun chipW(c: C): Float {
        text.textSize = Ui.dp(15f)
        return Ui.dp(12f) + Ui.dp(8f) + Ui.dp(8f) + text.measureText(c.text) + Ui.dp(12f)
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
            bg.color = if (chip.tap == Tap.STOP_DEMO) p.infoTint else p.surface
            c.drawRoundRect(r, h / 2, h / 2, bg)
            border.color = p.line
            border.strokeWidth = maxOf(1f, Ui.dp(1f))
            c.drawRoundRect(r, h / 2, h / 2, border)
            bg.color = chip.dot
            c.drawCircle(r.left + Ui.dp(12f) + Ui.dp(4f), h / 2, Ui.dp(4f), bg)
            text.color = if (chip.tap == Tap.STOP_DEMO) p.info else p.ink2
            val fm = text.fontMetrics
            c.drawText(chip.text, r.left + Ui.dp(28f), h / 2 - (fm.ascent + fm.descent) / 2, text)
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
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Ui.dp(88))

    override fun onDraw(c: Canvas) {
        val b = banner ?: return
        val p = Theme.p
        val rad = Ui.dp(16f)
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
                bg.color = p.warnTint
                c.drawRoundRect(r, rad, rad, bg)
                bg.color = p.warn
                c.drawRect(0f, Ui.dp(12f), Ui.dp(8f), height - Ui.dp(12f), bg)
                fg = p.ink; iconColor = p.warnText; icon = Icon.ALERT
                text.textSize = Ui.dp(22f); text.typeface = Ui.medium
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
        Icons.draw(c, Icon.CLOSE, width - Ui.dp(36f), cy, Ui.dp(24f), if (b.prio == 1) p.onCrit else p.ink2)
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
