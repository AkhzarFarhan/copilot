package com.copilot.amaze.service

import android.app.Service
import android.content.Intent
import android.os.IBinder

class CopilotService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Replaced by the full foreground-service implementation in the service step.
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
