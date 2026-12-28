package com.copilot.amaze.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.ui.MainActivity
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import kotlin.math.abs

/**
 * Owns the floating pill window. Lives in the service (not the activity), so it
 * works from key-on with no app opened. Refreshes at 2 Hz on the main thread.
 *
 * Shown when: the pill is enabled, overlay permission is granted, the app's own
 * dashboard is not in front, and the ESP32 is plugged in (or the demo runs).
 */
class PillOverlay(service: Context, private val engine: Engine) {
    private val ctx: Context = windowContext(service)
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var view: PillView? = null
    private var params: WindowManager.LayoutParams? = null
    private var running = false

    private val refresh = object : Runnable {
        override fun run() {
            if (!running) return
            update()
            main.postDelayed(this, 500)
        }
    }

    fun start() {
        if (running) return
        running = true
        main.post(refresh)
    }

    fun stop() {
        running = false
        main.removeCallbacks(refresh)
        hide()
    }

    private fun wanted(): Boolean {
        val prefs = engine.prefs
        if (!prefs.pillOn || engine.dashboardVisible) return false
        if (!Settings.canDrawOverlays(ctx)) return false
        return engine.isLinkOpen || engine.isDemo
    }

    private fun update() {
        if (!wanted()) {
            hide()
            return
        }
        val s = engine.snapshot()
        Theme.refresh(ctx, engine.prefs, engine.clock.read(), s.t?.illOn)
        val v = view ?: show() ?: return
        v.compact = engine.prefs.pillCompact
        v.bind(s)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show(): PillView? {
        val v = PillView(ctx)
        v.compact = engine.prefs.pillCompact
        v.bind(engine.snapshot())
        v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val dm = ctx.resources.displayMetrics
        val margin = Ui.raw(16f).toInt()
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = engine.prefs.pillX ?: (dm.widthPixels - v.measuredWidth - margin)
            y = engine.prefs.pillY ?: margin
            x = x.coerceIn(0, (dm.widthPixels - v.measuredWidth).coerceAtLeast(0))
            y = y.coerceIn(0, (dm.heightPixels - v.measuredHeight).coerceAtLeast(0))
        }
        v.setOnTouchListener(Drag(v, p))
        return try {
            wm.addView(v, p)
            view = v
            params = p
            v
        } catch (_: Exception) {
            null
        }
    }

    private fun hide() {
        val v = view ?: return
        try { wm.removeView(v) } catch (_: Exception) { }
        view = null
        params = null
    }

    private inner class Drag(private val v: PillView, private val p: WindowManager.LayoutParams) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false
        private var longPressed = false
        private val longPress = Runnable {
            longPressed = true
            engine.prefs.setPillCompact(!engine.prefs.pillCompact)
            v.compact = engine.prefs.pillCompact
            v.bind(engine.snapshot())
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = p.x; startY = p.y
                    moved = false; longPressed = false
                    main.postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > Ui.raw(8f) || abs(dy) > Ui.raw(8f))) {
                        moved = true
                        main.removeCallbacks(longPress)
                    }
                    if (moved) {
                        p.x = startX + dx.toInt()
                        p.y = startY + dy.toInt()
                        try { wm.updateViewLayout(v, p) } catch (_: Exception) { }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    if (moved) {
                        val dm = ctx.resources.displayMetrics
                        val margin = Ui.raw(16f).toInt()
                        val center = p.x + v.width / 2
                        p.x = if (center < dm.widthPixels / 2) margin else dm.widthPixels - v.width - margin
                        p.y = p.y.coerceIn(0, (dm.heightPixels - v.height).coerceAtLeast(0))
                        try { wm.updateViewLayout(v, p) } catch (_: Exception) { }
                        engine.prefs.pillX = p.x
                        engine.prefs.pillY = p.y
                    } else if (!longPressed && e.actionMasked == MotionEvent.ACTION_UP) {
                        openApp()
                    }
                }
            }
            return true
        }
    }

    private fun openApp() {
        val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        try { ctx.startActivity(i) } catch (_: Exception) { }
    }

    fun resetPosition() {
        engine.prefs.pillX = null
        engine.prefs.pillY = null
        hide()
    }

    private companion object {
        fun windowContext(base: Context): Context {
            if (Build.VERSION.SDK_INT < 30) return base
            return try {
                val dm = base.getSystemService(DisplayManager::class.java)
                val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
                base.createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } catch (_: Exception) {
                base
            }
        }
    }
}
