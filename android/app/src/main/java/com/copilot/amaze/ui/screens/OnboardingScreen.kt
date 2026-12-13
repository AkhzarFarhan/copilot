package com.copilot.amaze.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.copilot.amaze.R
import com.copilot.amaze.overlay.PillOverlay
import com.copilot.amaze.service.CopilotService
import com.copilot.amaze.state.Snapshot
import com.copilot.amaze.ui.Ui

/** Onboarding checklist (§9.10): each row = status + sentence + Fix button. */
class OnboardingScreen(context: Context) : ScreenHost(context, "Set up Co-Pilot") {
    var onDone: (() -> Unit)? = null
    var onOpenDiag: (() -> Unit)? = null

    private val rows = mutableListOf<RowViews>()
    private val doneButton: TextView

    private data class RowViews(val icon: ImageView, val fix: TextView)

    private data class Check(
        val id: String,
        val sentence: String,
        val required: Boolean,
        val fixLabel: String?,
        val isDone: (Snapshot?, CopilotService?) -> Boolean,
        val onFix: () -> Unit
    )

    init {
        val card = Ui.card(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                Ui.dimen(context, R.dimen.space_48) * 16,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        card.addView(Ui.text(context, "Set up Co-Pilot", 24f, R.color.ink, bold = true))
        card.addView(
            Ui.text(context, "A few permissions keep alerts and logging alive in the car.", 20f, R.color.ink2)
        )
        card.addView(ScreenKit.vSpace(context, Ui.dimen(context, R.dimen.space_16)))
        checks().forEach { check ->
            card.addView(checkRow(check))
            card.addView(Ui.divider(context))
        }
        doneButton = Ui.button(context, "Done", primary = true).apply {
            layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = Ui.dimen(context, R.dimen.space_24)
                width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            }
            setOnClickListener { onDone?.invoke() }
        }
        card.addView(doneButton)
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(card)
        }
        body.addView(wrap)
    }

    private fun checks(): List<Check> = listOf(
        Check(
            id = "overlay",
            sentence = "Display over other apps (floating pill)",
            required = true,
            fixLabel = "Fix",
            isDone = { _, _ -> PillOverlay.canDraw(context) },
            onFix = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }
        ),
        Check(
            id = "location",
            sentence = "Location for GPS logging and road memory",
            required = true,
            fixLabel = "Fix",
            isDone = { _, _ -> hasFineLocation() },
            onFix = { requestLocationPermission() }
        ),
        Check(
            id = "location_always",
            sentence = "Location “Allow all the time”, so GPS keeps working with the screen off",
            required = false,
            fixLabel = "Fix",
            isDone = { _, _ -> hasBackgroundLocation() },
            onFix = { requestBackgroundLocation() }
        ),
        Check(
            id = "notifications",
            sentence = "Notifications for the running service",
            required = false,
            fixLabel = "Fix",
            isDone = { _, _ ->
                Build.VERSION.SDK_INT < 33 ||
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            },
            onFix = { requestNotificationPermission() }
        ),
        Check(
            id = "battery",
            sentence = "Ignore battery optimisation so the service survives",
            required = true,
            fixLabel = "Fix",
            isDone = { _, _ ->
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.isIgnoringBatteryOptimizations(context.packageName)
            },
            onFix = {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:${context.packageName}"))
                )
            }
        ),
        Check(
            id = "whitelist",
            sentence = "Head-unit app whitelist / keep alive / auto-start (Settings → Apps / Factory)",
            required = false,
            fixLabel = null,
            isDone = { _, _ -> false },
            onFix = {}
        ),
        Check(
            id = "usb",
            sentence = "When asked, tick “Use by default” for the ESP32 USB serial",
            required = false,
            fixLabel = null,
            isDone = { snapshot, _ -> snapshot?.esp32Connected == true },
            onFix = {}
        ),
        Check(
            id = "speech",
            sentence = "Speech engine present — test the voice",
            required = false,
            fixLabel = "Test",
            isDone = { _, service -> service != null },
            onFix = { CopilotService.instance?.testSpeech() }
        ),
        Check(
            id = "esp32",
            sentence = "ESP32 connected (CONFIG received)",
            required = true,
            fixLabel = "Diag",
            isDone = { snapshot, _ -> snapshot?.config != null },
            onFix = { onOpenDiag?.invoke() }
        )
    )


    private fun checkRow(check: Check): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dimen(context, R.dimen.touch_min)
        }
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.ic_alert)
            val s = Ui.dimen(context, R.dimen.space_32)
            layoutParams = LinearLayout.LayoutParams(s, s).apply {
                rightMargin = Ui.dimen(context, R.dimen.space_16)
            }
        }
        val text = Ui.text(context, check.sentence, 20f, R.color.ink).apply {
            layoutParams = LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(icon)
        row.addView(text)
        var fixView: TextView? = null
        check.fixLabel?.let { label ->
            fixView = Ui.button(context, label, primary = false).apply {
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply {
                    width = Ui.dimen(context, R.dimen.space_48) * 2
                }
                setOnClickListener { check.onFix() }
            }
            row.addView(fixView)
        }
        rows += RowViews(icon, fixView ?: TextView(context))
        return row
    }

    fun bind(snapshot: Snapshot?, service: CopilotService?) {
        updateStatus(snapshot)
        val list = checks()
        rows.forEachIndexed { index, views ->
            val check = list.getOrNull(index) ?: return@forEachIndexed
            val done = runCatching { check.isDone(snapshot, service) }.getOrDefault(false)
            views.icon.setImageResource(if (done) R.drawable.ic_check else R.drawable.ic_alert)
            views.icon.setColorFilter(Ui.color(context, if (done) R.color.good else R.color.warn_text))
            views.fix.visibility = if (done) View.GONE else View.VISIBLE
        }
        val requiredDone = list.filter { it.required }.all { check ->
            runCatching { check.isDone(snapshot, service) }.getOrDefault(false)
        }
        doneButton.alpha = if (requiredDone) 1f else 0.4f
        doneButton.isEnabled = requiredDone
    }

    private fun hasFineLocation(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasBackgroundLocation(): Boolean =
        Build.VERSION.SDK_INT < 29 ||
            context.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Foreground location first, on its own. Android 11+ ignores a request that asks for
     * background location in the same breath and grants neither, which left "Done" disabled.
     * Android 12+ also wants COARSE alongside FINE.
     */
    private fun requestLocationPermission() {
        val activity = context as? android.app.Activity ?: return
        activity.requestPermissions(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            REQUEST_LOCATION
        )
    }

    /** "All the time" is a separate, second step (Android 11+ shows it as a settings page). */
    private fun requestBackgroundLocation() {
        if (Build.VERSION.SDK_INT < 29) return
        if (!hasFineLocation()) {
            requestLocationPermission()
            return
        }
        val activity = context as? android.app.Activity ?: return
        activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQUEST_BACKGROUND_LOCATION)
    }

    companion object {
        const val REQUEST_LOCATION = 4101
        const val REQUEST_BACKGROUND_LOCATION = 4103
        const val REQUEST_NOTIFICATIONS = 4102
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        val activity = context as? android.app.Activity ?: return
        activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }
}

