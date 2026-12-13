package com.copilot.amaze.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.copilot.amaze.R
import com.copilot.amaze.state.AlertSnapshot
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.Fmt
import com.copilot.amaze.ui.Ui

/** Floating pill over Android Auto (UI spec §5.3). Canvas-drawn, zero alloc in onDraw. */
class PillView(context: Context) : View(context) {
    var compact: Boolean = false
        set(v) { field = v; requestLayout(); invalidate() }
    var snapshot: Snapshot? = null
        set(v) {
            if (field !== v) { field = v; invalidate() }
        }
    var bannerAlert: AlertSnapshot? = null
        set(v) { field = v; invalidate() }

    private val rect = RectF()
    private val bgPaint: Paint = Ui.fillPaint(context, R.color.surface)
    private val critPaint: Paint = Ui.fillPaint(context, R.color.crit)
    private val borderPaint: Paint = Ui.strokePaint(context, R.color.line_strong, 1f)
    private val warnBorderPaint: Paint = Ui.strokePaint(context, R.color.warn, 2f)
    private val dividerPaint: Paint = Ui.fillPaint(context, R.color.line)
    private val gearPaint: Paint = Ui.textPaint(context, 34f, R.color.ink, bold = true)
    private val coolantPaint: Paint = Ui.textPaint(context, 24f, R.color.ink, bold = true)
    private val kmlPaint: Paint = Ui.textPaint(context, 24f, R.color.ink, bold = true)
    private val unitPaint: Paint = Ui.textPaint(context, 15f, R.color.ink3, bold = true)
    private val gradePaint: Paint = Ui.textPaint(context, 20f, R.color.ink2, bold = true)
    private val stalePaint: Paint = Ui.textPaint(context, 20f, R.color.ink3, bold = true)
    private val alertPaint: Paint = Ui.textPaint(context, 20f, R.color.surface, bold = true)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val heightPx = Ui.dimen(context, R.dimen.pill_height)
        val pad = Ui.dp(context, 16f)
        val dividerW = Ui.dp(context, 1f) + Ui.dp(context, 32f)
        val s = snapshot
        val gearW = gearPaint.measureText("5")
        val coolantW = coolantPaint.measureText("104°")
        val kmlW = kmlPaint.measureText(Fmt.oneDecimal(s?.kmPerLitre)) + unitPaint.measureText("km/L")
        val gradeW = gradePaint.measureText(Fmt.signedOne(s?.grade) + "°")
        val alertW = alertPaint.measureText(shortAlertText())
        val contentWidth = when {
            bannerAlert?.priority == 1 -> alertW
            compact -> gearW + coolantW + dividerW
            s == null || !s.esp32Connected -> stalePaint.measureText("ESP32 –")
            !s.obdConnected -> stalePaint.measureText("OBD –")
            else -> gearW + coolantW + kmlW + gradeW + dividerW * 3
        }
        val desiredW = (contentWidth + pad * 2).toInt().coerceAtLeast(Ui.dimen(context, R.dimen.space_48))
        setMeasuredDimension(desiredW, heightPx)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = h / 2f
        rect.set(0f, 0f, w, h)

        val alert = bannerAlert
        if (alert?.priority == 1) {
            canvas.drawRoundRect(rect, radius, radius, critPaint)
            val text = shortAlertText()
            val tw = alertPaint.measureText(text)
            canvas.drawText(text, (w - tw) / 2f, h / 2f + alertPaint.textSize * 0.35f, alertPaint)
            return
        }

        canvas.drawRoundRect(rect, radius, radius, bgPaint)
        val border = if (alert?.priority == 2) warnBorderPaint else borderPaint
        canvas.drawRoundRect(rect, radius, radius, border)

        val s = snapshot
        val pad = Ui.dp(context, 16f)
        var x = pad
        val midY = h / 2f
        if (s == null || !s.esp32Connected) {
            canvas.drawText("ESP32 –", x, midY + stalePaint.textSize * 0.35f, stalePaint)
            return
        }
        if (!s.obdConnected) {
            canvas.drawText("OBD –", x, midY + stalePaint.textSize * 0.35f, stalePaint)
            return
        }
        val gearText = Fmt.gearText(s.gear)
        canvas.drawText(gearText, x, midY + gearPaint.textSize * 0.35f, gearPaint)
        x += gearPaint.measureText(gearText) + Ui.dp(context, 16f)
        drawDivider(canvas, x, midY)
        x += Ui.dp(context, 17f)

        coolantPaint.color = Ui.color(context, Fmt.coolantColorRes(s.coolant))
        val coolantText = if (s.coolant == null) "--°" else "${s.coolant.toInt()}°"
        canvas.drawText(coolantText, x, midY + coolantPaint.textSize * 0.35f, coolantPaint)
        x += coolantPaint.measureText(coolantText)

        if (!compact) {
            x += Ui.dp(context, 16f)
            drawDivider(canvas, x, midY)
            x += Ui.dp(context, 17f)
            val kmlText = Fmt.oneDecimal(s.kmPerLitre)
            kmlPaint.color = Ui.color(context, if (s.kmPerLitre == null) R.color.stale else R.color.ink)
            canvas.drawText(kmlText, x, midY + kmlPaint.textSize * 0.35f, kmlPaint)
            x += kmlPaint.measureText(kmlText) + Ui.dp(context, 4f)
            canvas.drawText("km/L", x, midY + unitPaint.textSize * 0.35f, unitPaint)
            x += unitPaint.measureText("km/L") + Ui.dp(context, 16f)
            drawDivider(canvas, x, midY)
            x += Ui.dp(context, 17f)
            val gradeText = if (s.grade == null) "--" else "${Fmt.signedOne(s.grade)}°"
            gradePaint.color = Ui.color(context, if (s.grade == null) R.color.stale else R.color.ink2)
            canvas.drawText(gradeText, x, midY + gradePaint.textSize * 0.35f, gradePaint)
        }
    }

    private fun drawDivider(canvas: Canvas, x: Float, midY: Float) {
        val half = Ui.dp(context, 16f)
        canvas.drawRect(x, midY - half, x + Ui.dp(context, 1f), midY + half, dividerPaint)
    }

    private fun shortAlertText(): String {
        val alert = bannerAlert ?: return ""
        return alert.message.take(22).uppercase()
    }
}

