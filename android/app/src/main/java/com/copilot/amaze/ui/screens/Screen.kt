package com.copilot.amaze.ui.screens

import android.annotation.SuppressLint
import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.copilot.amaze.core.Snapshot
import com.copilot.amaze.engine.Engine
import com.copilot.amaze.ui.Icon
import com.copilot.amaze.ui.Theme
import com.copilot.amaze.ui.Ui
import com.copilot.amaze.ui.widgets.ActionButton
import com.copilot.amaze.ui.widgets.Kit
import com.copilot.amaze.ui.widgets.Segmented
import com.copilot.amaze.ui.widgets.Toggle

/** What screens need from the activity. */
interface Host {
    val activity: Activity
    val engine: Engine
    fun toast(msg: String)
    /** Sends a command and shows its feedback on [button]: spinner until [expect] holds, a tick, or "No reply". */
    fun command(button: ActionButton?, cmd: String, expect: ((Snapshot) -> Boolean)? = null): Boolean
    fun open(screen: Int)
    fun reopenOnboarding()
    fun exportText(fileName: String, text: String)
    fun shareText(subject: String, text: String)
    fun exportLog()
    /** Opens the file picker for the welcome sound; [done] gets true when it was saved. */
    fun pickWelcomeSound(done: (Boolean) -> Unit)
    /** Opens the file picker for sounds; [done] gets each picked file with its name, or nothing. */
    fun pickSounds(many: Boolean, done: (List<Pair<android.net.Uri, String>>) -> Unit)
    /** Opens the file picker for an ESP32 firmware `.bin` image. */
    fun pickFirmwareFile(onPicked: (name: String, bytes: ByteArray) -> Unit)
    /** Briefly previews a night screen-brightness percentage even during daytime. */
    fun previewNightBrightness(pct: Int) {}
    fun snapshot(): Snapshot
}

/**
 * Base for the list screens: a scrolling column of cards, a 2-column grid
 * helper, driving-lock handling and command feedback ticking.
 */
@SuppressLint("ViewConstructor")
abstract class Screen(protected val host: Host) : FrameLayout(host.activity) {
    abstract val title: String

    protected val ctx get() = host.activity
    private val feedback = ArrayList<ActionButton>()
    private val lockedViews = ArrayList<Pair<View, TextView?>>()
    private val dynamic = ArrayList<Dynamic>()
    protected var driving = false
        private set

    /** Vertical content inside a ScrollView with the 24 dp screen padding. */
    protected val column: LinearLayout = Kit.col(host.activity).apply {
        val pad = Ui.dp(24)
        setPadding(0, 0, 0, pad)
    }

    init {
        val scroll = ScrollView(host.activity).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = OVER_SCROLL_NEVER
            isFillViewport = true
            addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** Called a few times per second with fresh data. */
    open fun bind(s: Snapshot) {
        driving = s.isDriving
        for (b in feedback) b.check(s)
        for ((v, hint) in lockedViews) {
            if (v is ActionButton) v.locked = driving
            if (v is Segmented) v.locked = driving
            if (v is LockRow) v.locked = driving
            hint?.visibility = if (driving) View.VISIBLE else View.GONE
        }
        for (d in dynamic) d.refresh(s)
    }

    protected fun addCard(card: View, topDp: Int = 16) = column.addView(card, Kit.lp(topDp = if (column.childCount == 0) 0 else topDp))

    /** Two equal columns side by side (wide screens) or stacked (narrow). */
    protected fun twoColumns(left: View, right: View): LinearLayout {
        val wide = contentWidthDesign() >= 720
        val row = LinearLayout(ctx).apply { orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        if (wide) {
            row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            row.addView(right, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = Ui.dp(16) })
        } else {
            row.addView(left, Kit.lp())
            row.addView(right, Kit.lp(topDp = 16))
        }
        return row
    }

    /** Grid of equal cells, [cols] per row, 16 dp gutters. */
    protected fun grid(views: List<View>, cols: Int): LinearLayout {
        val outer = Kit.col(ctx)
        views.chunked(cols).forEachIndexed { i, rowViews ->
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for ((j, v) in rowViews.withIndex()) {
                row.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (j > 0) leftMargin = Ui.dp(16) })
            }
            repeat(cols - rowViews.size) { row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = Ui.dp(16) }) }
            outer.addView(row, Kit.lp(topDp = if (i == 0) 0 else 16))
        }
        return outer
    }

    protected open fun contentWidthDesign(): Float {
        val dm = ctx.resources.displayMetrics
        val px = dm.widthPixels - Ui.dp(96) - 2 * Ui.dp(24)
        return px / (Ui.density * Ui.scale)
    }

    protected fun cardWithTitle(title: String, action: View? = null): LinearLayout {
        val card = Kit.card(ctx)
        val head = Kit.row(ctx)
        head.addView(Kit.title(ctx, title), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (action != null) head.addView(action)
        card.addView(head)
        return card
    }

    /** A plain action button; [lock] = disabled while driving (with the helper line). */
    protected fun button(label: String, style: ActionButton.Style = ActionButton.Style.SECONDARY, lock: Boolean = false, icon: Icon? = null, onTap: (ActionButton) -> Unit): ActionButton {
        val b = ActionButton(ctx, label, style)
        b.icon = icon
        b.onTap = { onTap(b) }
        b.onLockedTap = { host.toast("Available when parked") }
        feedback += b
        if (lock) lockedViews += b to null
        return b
    }

    /** A button that sends [cmd] and waits for [expect]. */
    protected fun commandButton(label: String, cmd: String, style: ActionButton.Style = ActionButton.Style.SECONDARY, lock: Boolean = false, expect: ((Snapshot) -> Boolean)? = null): ActionButton =
        button(label, style, lock) { host.command(it, cmd, expect) }

    /** Wraps a lockable control with the "Available when parked" line under it. */
    protected fun lockable(v: View): LinearLayout {
        val box = Kit.col(ctx)
        box.addView(v, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT))
        val hint = Kit.caption(ctx, "Available when parked").apply { visibility = View.GONE }
        box.addView(hint, Kit.lp(topDp = 6))
        lockedViews.removeAll { it.first === v }
        lockedViews += v to hint
        if (v is Segmented) v.onLockedTap = { host.toast("Available when parked") }
        return box
    }

    protected fun buttonRow(vararg views: View): LinearLayout {
        val row = Kit.row(ctx).apply { gravity = Gravity.CENTER_VERTICAL or Gravity.START }
        views.forEachIndexed { i, v -> row.addView(v, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = if (i == 0) 0 else 16)) }
        return row
    }

    /** List row: label (+ optional secondary line) and a value on the right. */
    protected fun listRow(label: String, value: String = "", sub: String? = null): Pair<LinearLayout, TextView> {
        val row = Kit.row(ctx).apply { minimumHeight = Ui.dp(64) }
        val left = Kit.col(ctx)
        left.addView(Kit.text(ctx, label, 20f, Theme.p.ink))
        if (sub != null) left.addView(Kit.caption(ctx, sub), Kit.lp(topDp = 2))
        row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val v = Kit.text(ctx, value, 20f, Theme.p.ink2, Ui.medium).apply { gravity = Gravity.END }
        row.addView(v, Kit.lp(ViewGroup.LayoutParams.WRAP_CONTENT, startDp = 16))
        return row to v
    }

    protected fun toggleRow(label: String, sub: String?, lock: Boolean, initial: Boolean, onChange: (Boolean) -> Unit): LockRow {
        val r = LockRow(ctx, label, sub, initial) { on -> onChange(on) }
        r.onLockedTap = { host.toast("Available when parked") }
        if (lock) lockedViews += r to null
        return r
    }

    /** A card section rebuilt only when [key] changes. */
    protected fun dynamic(container: LinearLayout, key: (Snapshot) -> Any?, build: (Snapshot, LinearLayout) -> Unit) {
        dynamic += Dynamic(container, key, build)
    }

    private class Dynamic(val container: LinearLayout, val key: (Snapshot) -> Any?, val build: (Snapshot, LinearLayout) -> Unit) {
        private var last: Any? = Unit
        fun refresh(s: Snapshot) {
            val k = key(s)
            if (k == last) return
            last = k
            container.removeAllViews()
            build(s, container)
        }
    }
}

/** A ≥ 72 dp row with a label and a toggle; the whole row is the touch target. */
@SuppressLint("ViewConstructor")
class LockRow(ctx: android.content.Context, label: String, sub: String?, initial: Boolean, private val onChange: (Boolean) -> Unit) : LinearLayout(ctx) {
    private val toggle = Toggle(ctx).apply { checked = initial }
    var locked = false
        set(v) { field = v; alpha = if (v) 0.4f else 1f }
    var onLockedTap: (() -> Unit)? = null

    var checked: Boolean
        get() = toggle.checked
        set(v) { toggle.checked = v }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = Ui.dp(72)
        val left = Kit.col(ctx)
        left.addView(Kit.text(ctx, label, 20f, Theme.p.ink))
        if (sub != null) left.addView(Kit.caption(ctx, sub), Kit.lp(topDp = 2))
        addView(left, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(toggle, Kit.lp(LayoutParams.WRAP_CONTENT, startDp = 16))
        isClickable = true
        setOnClickListener {
            if (locked) {
                onLockedTap?.invoke()
            } else {
                toggle.checked = !toggle.checked
                onChange(toggle.checked)
            }
        }
    }
}
