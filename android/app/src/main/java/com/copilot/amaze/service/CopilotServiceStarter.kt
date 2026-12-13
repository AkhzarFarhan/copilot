package com.copilot.amaze.service

import android.content.Context
import android.content.Intent
import android.os.Build

object CopilotServiceStarter {
    fun start(context: Context, sourceIntent: Intent? = null) {
        val intent = Intent(context, CopilotService::class.java).apply {
            sourceIntent?.let { putExtras(it) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.startForegroundService(intent) }
                .onFailure { context.startService(intent) }
        } else {
            context.startService(intent)
        }
    }
}
