package com.copilot.amaze.service

import android.content.Context
import android.content.Intent
import android.os.Build

object CopilotServiceStarter {
    fun start(context: Context, sourceIntent: Intent? = null) {
        val intent = Intent(context, CopilotService::class.java).apply {
            sourceIntent?.let { source ->
                putExtras(source)
                // Keep our own actions (SEND); system actions like USB_DEVICE_ATTACHED mean "just start".
                source.action?.takeIf { it.startsWith("com.copilot.amaze.") }?.let { action = it }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.startForegroundService(intent) }
                .onFailure { runCatching { context.startService(intent) } }
        } else {
            context.startService(intent)
        }
    }
}
