package com.copilot.amaze.ui

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R

class MainActivity : Activity() {
    private var shell: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shell = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(getColor(R.color.bg))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val rail = TextView(this).apply {
            text = "Drive\nTrip\nHealth\nTools\nSettings\nDiag"
            textSize = 13f
            setTextColor(getColor(R.color.ink2))
            setBackgroundColor(getColor(R.color.surface))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                resources.getDimensionPixelSize(R.dimen.rail_width),
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val content = TextView(this).apply {
            text = "Amaze Co-Pilot\nWaiting for ESP32…"
            textSize = 24f
            setTextColor(getColor(R.color.ink))
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        shell?.addView(rail)
        shell?.addView(content)
        setContentView(shell)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Recolor in place instead of recreating the activity at night-mode changes.
        shell?.setBackgroundColor(getColor(R.color.bg))
        shell?.invalidate()
    }

    override fun onDestroy() {
        shell = null
        super.onDestroy()
    }
}
