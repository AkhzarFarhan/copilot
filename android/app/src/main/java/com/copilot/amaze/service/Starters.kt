package com.copilot.amaze.service

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle

/** Invisible activity started by Android when the ESP32 is plugged in (device_filter.xml). */
class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.copilot.amaze.core.Trace.log("LIFE", "USB attach activity (Android saw a matching device)")
        CopilotService.start(this, CopilotService.ACTION_USB)
        finish()
    }
}

/** Starts the service after the head unit boots. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        com.copilot.amaze.core.Trace.log("LIFE", "broadcast ${intent?.action}")
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) CopilotService.start(context, CopilotService.ACTION_BOOT)
    }
}
