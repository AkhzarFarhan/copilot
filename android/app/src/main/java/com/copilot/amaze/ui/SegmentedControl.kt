package com.copilot.amaze.ui

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R

/** Segmented control per spec: sunken track, surface selected segment. */
class SegmentedControl(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private var labels: List<String> = emptyList()
    private val segmentViews = mutableListOf<TextView>()

    var selectedIndex: Int = 0
        private set
    var onSelect: ((Int, String) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        background = Ui.roundedFill(context, R.color.surface_sunken, 14f)
        val pad = Ui.dimen(context, R.dimen.space_4)
        setPadding(pad, pad, pad, pad)
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dimen(context, R.dimen.segment_height))
    }

    fun setItems(items: List<String>, selected: Int = 0) {
        labels = items
        removeAllViews()
        segmentViews.clear()
        items.forEachIndexed { index, label ->
            val tv = TextView(context).apply {
                text = label
                textSize = 15f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                fontFeatureSettings = "tnum"
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    val m = Ui.dimen(context, R.dimen.space_4)
                    setMargins(m, 0, m, 0)
                }
                setOnClickListener { select(index, notify = true) }
            }
            segmentViews += tv
            addView(tv)
        }
        select(selected.coerceIn(0, items.lastIndex.coerceAtLeast(0)), notify = false)
    }

    fun select(index: Int, notify: Boolean = true) {
        selectedIndex = index
        segmentViews.forEachIndexed { i, tv ->
            if (i == index) {
                tv.background = Ui.roundedStroke(context, R.color.surface, R.color.line_strong, 12f)
                tv.setTextColor(Ui.color(context, R.color.ink))
            } else {
                tv.background = null
                tv.setTextColor(Ui.color(context, R.color.ink2))
            }
        }
        if (notify) labels.getOrNull(index)?.let { onSelect?.invoke(index, it) }
    }
}
