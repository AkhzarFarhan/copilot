package com.copilot.amaze.overlay

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import com.copilot.amaze.R
import com.copilot.amaze.data.AppPrefs
import com.copilot.amaze.state.AlertSnapshot
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.MainActivity
import com.copilot.amaze.ui.Ui
import kotlin.math.abs

/** Owns the floating pill window (spec §5.3). Hidden while the dashboard is foreground. */
object OverlayController {
    private var pillView: PillView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var windowManager: WindowManager? = null

    fun canDraw(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun maybeShowPill(activity: Activity, prefs: AppPrefs) {
        if (!prefs.pillEnabled) {
            hidePill(activity)
            return
        }
        if (!canDraw(activity)) return
        if (pillView != null) {
            showIfNeeded(activity)
            return
        }
        val wm = activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm
        val view = PillView(activity).apply {
            compact = prefs.pillCompactDefault
            setOnTouchListener(DragListener(activity, prefs))
        }
        pillView = view
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            val margin = Ui.dimen(activity, R.dimen.space_16)
            x = if (prefs.pillXPx != Int.MIN_VALUE) prefs.pillXPx else margin
            y = if (prefs.pillYPx != Int.MIN_VALUE) prefs.pillYPx else margin
        }
        layoutParams = params
        runCatching { wm.addView(view, params) }
            .onFailure { pillView = null; layoutParams = null }
    }

    fun hidePill(context: Context) {
        val view = pillView ?: return
        runCatching { windowManager?.removeView(view) }
        pillView = null
        layoutParams = null
    }

    fun updatePill(context: Context, snapshot: Snapshot?, bannerAlert: AlertSnapshot?) {
        val view = pillView ?: return
        view.snapshot = snapshot
        view.bannerAlert = bannerAlert
        view.requestLayout()
    }

    fun resetPosition(context: Context, prefs: AppPrefs) {
        prefs.pillXPx = Int.MIN_VALUE
        prefs.pillYPx = Int.MIN_VALUE
        val params = layoutParams ?: return
        val margin = Ui.dimen(context, R.dimen.space_16)
        params.x = margin
        params.y = margin
        runCatching { windowManager?.updateViewLayout(pillView, params) }
    }

    private fun showIfNeeded(activity: Activity) {
        val view = pillView ?: return
        if (view.parent == null) {
            runCatching { windowManager?.addView(view, layoutParams) }
        }
    }

    private class DragListener(
        private val activity: Activity,
        private val prefs: AppPrefs
    ) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var downTime = 0L
        private var moved = false

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            val params = layoutParams ?: return false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    downTime = System.currentTimeMillis()
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > Ui.dp(activity, 8f) || abs(dy) > Ui.dp(activity, 8f)) moved = true
                    params.x = startX + dx
                    params.y = startY + dy
                    runCatching { windowManager?.updateViewLayout(view, params) }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val heldMs = System.currentTimeMillis() - downTime
                    if (!moved) {
                        if (heldMs >= 600L) {
                            (view as? PillView)?.let { it.compact = !it.compact }
                            val label = if ((view as PillView).compact) "Compact pill" else "Full pill"
                            Toast.makeText(activity, label, Toast.LENGTH_SHORT).show()
                        } else {
                            val intent = Intent(activity, MainActivity::class.java).apply {
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            }
                            activity.startActivity(intent)
                        }
                        return true
                    }
                    snapToEdge(prefs, params, view)
                    return true
                }
            }
            return false
        }

        private fun snapToEdge(prefs: AppPrefs, params: WindowManager.LayoutParams, view: View) {
            val metrics = activity.resources.displayMetrics
            val pillW = view.width.takeIf { it > 0 } ?: (Ui.dimen(activity, R.dimen.pill_height) * 5)
            val margin = Ui.dimen(activity, R.dimen.space_16)
            val centerX = metrics.widthPixels / 2
            params.x = if (params.x + pillW / 2 < centerX) margin else -margin
            params.y = params.y.coerceIn(0, metrics.heightPixels)
            prefs.pillXPx = params.x
            prefs.pillYPx = params.y
            runCatching { windowManager?.updateViewLayout(view, params) }
        }
    }
}

