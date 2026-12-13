package com.copilot.amaze

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Preferences are initialized lazily by their owners; no heavy work at process start.
    }
}
