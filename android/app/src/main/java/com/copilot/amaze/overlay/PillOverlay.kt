package com.copilot.amaze.overlay

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.copilot.amaze.R
import com.copilot.amaze.data.AppPrefs
import com.copilot.amaze.state.AlertSnapshot
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.MainActivity
import com.copilot.amaze.ui.ThemeManager
import com.copilot.amaze.ui.Ui
import kotlin.math.abs

/**
 * The floating pill over Android Auto (UI spec §5.3). Owned by the background
 * service, not the dashboard: it shows whenever the dashboard is not on screen
 * (including at key-on, when only the service starts) and goes away with the
 * service, so it can never show old numbers after the service has stopped.
 * All calls on the main thread.
 */
class PillOverlay(private val service: Context, private val prefs: AppPrefs) {
    companion object {
        fun canDraw(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

        private const val REDRAW_EVERY_MS = 500L // spec: pill ≤ 2 Hz
    }

    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: PillView? = null
    private var params: WindowManager.LayoutParams? = null
    private var lastDrawMs = 0L
    private var lastAlertKey: Long = Long.MIN_VALUE

    val isShowing: Boolean get() = view != null

    /** Show (or keep showing) the pill, if it is turned on and allowed. */
    fun show(snapshot: Snapshot?, alert: AlertSnapshot?) {
        if (!prefs.pillEnabled || !canDraw(service)) {
            hide()
            return
        }
        if (view != null) return
        val themed = ThemeManager.themedContext(service, prefs)
        val pill = PillView(themed).apply {
            compact = prefs.pillCompactDefault
            this.snapshot = snapshot
            bannerAlert = alert
        }
        val margin = Ui.dimen(themed, R.dimen.space_16)
        val metrics = service.resources.displayMetrics
        val estimatedWidth = Ui.dimen(themed, R.dimen.pill_height) * 5
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (prefs.pillXPx != Int.MIN_VALUE) prefs.pillXPx
                else PillMath.defaultX(estimatedWidth, metrics.widthPixels, margin)
            y = if (prefs.pillYPx != Int.MIN_VALUE) prefs.pillYPx else margin
        }
        pill.setOnTouchListener(DragListener(themed, lp))
        val added = runCatching { windowManager.addView(pill, lp) }.isSuccess
        if (added) {
            view = pill
            params = lp
            lastDrawMs = SystemClock.elapsedRealtime()
        }
    }

    fun hide() {
        val v = view ?: return
        runCatching { windowManager.removeView(v) }
        view = null
        params = null
    }

    /** New data: redraw at most twice a second, but at once when the alert state changes. */
    fun update(snapshot: Snapshot?, alert: AlertSnapshot?) {
        val v = view ?: return
        val now = SystemClock.elapsedRealtime()
        val alertKey = alert?.receivedElapsedMs ?: -1L
        val alertChanged = alertKey != lastAlertKey
        if (!alertChanged && now - lastDrawMs < REDRAW_EVERY_MS) return
        lastAlertKey = alertKey
        lastDrawMs = now
        v.snapshot = snapshot
        v.bannerAlert = alert
        v.requestLayout()
        v.invalidate()
    }

    /** Theme or size setting changed: build the pill again with the new colors. */
    fun rebuild(snapshot: Snapshot?, alert: AlertSnapshot?) {
        if (view == null) return
        hide()
        show(snapshot, alert)
    }

    fun resetPosition() {
        prefs.pillXPx = Int.MIN_VALUE
        prefs.pillYPx = Int.MIN_VALUE
        val v = view ?: return
        val lp = params ?: return
        val margin = Ui.dimen(v.context, R.dimen.space_16)
        val width = v.width.takeIf { it > 0 } ?: (Ui.dimen(v.context, R.dimen.pill_height) * 5)
        lp.x = PillMath.defaultX(width, service.resources.displayMetrics.widthPixels, margin)
        lp.y = margin
        runCatching { windowManager.updateViewLayout(v, lp) }
    }

    private inner class DragListener(
        private val ctx: Context,
        private val lp: WindowManager.LayoutParams
    ) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var downTime = 0L
        private var moved = false

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    downTime = SystemClock.elapsedRealtime()
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    val slop = Ui.dp(ctx, 8f)
                    if (abs(dx) > slop || abs(dy) > slop) moved = true
                    if (moved) {
                        // Gravity is TOP|START, so x grows to the right: the pill follows the finger.
                        lp.x = startX + dx
                        lp.y = startY + dy
                        runCatching { windowManager.updateViewLayout(v, lp) }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val heldMs = SystemClock.elapsedRealtime() - downTime
                        if (heldMs >= 600L) {
                            val pill = v as PillView
                            pill.compact = !pill.compact
                            prefs.pillCompactDefault = pill.compact
                        } else {
                            val intent = Intent(service, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            }
                            runCatching { service.startActivity(intent) }
                        }
                        return true
                    }
                    snapToEdge(v)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (moved) snapToEdge(v)
                    return true
                }
            }
            return false
        }

        private fun snapToEdge(v: View) {
            val metrics = service.resources.displayMetrics
            val margin = Ui.dimen(ctx, R.dimen.space_16)
            val width = v.width.takeIf { it > 0 } ?: (Ui.dimen(ctx, R.dimen.pill_height) * 5)
            val height = v.height.takeIf { it > 0 } ?: Ui.dimen(ctx, R.dimen.pill_height)
            lp.x = PillMath.snapX(lp.x, width, metrics.widthPixels, margin)
            lp.y = PillMath.clampY(lp.y, height, metrics.heightPixels, margin)
            prefs.pillXPx = lp.x
            prefs.pillYPx = lp.y
            runCatching { windowManager.updateViewLayout(v, lp) }
        }
    }
}
