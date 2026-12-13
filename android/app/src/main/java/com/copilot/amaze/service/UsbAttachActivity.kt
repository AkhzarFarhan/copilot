package com.copilot.amaze.service

import android.app.Activity
import android.os.Bundle

class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CopilotServiceStarter.start(this, intent)
        finish()
    }
}
