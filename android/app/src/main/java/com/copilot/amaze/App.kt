package com.copilot.amaze

import android.app.Application
import com.copilot.amaze.core.Trace
import com.copilot.amaze.engine.Engine
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * No work at process start; the engine is created on first use. Only a crash
 * handler is installed: it writes the stack trace where the engine finds it at
 * the next start (Diagnostics → Console), then lets Android handle the crash.
 */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Trace.app.init(File(filesDir, "copilot"))
        Trace.log("LIFE", "process start (pid ${android.os.Process.myPid()})")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
                File(File(filesDir, "copilot").apply { mkdirs() }, Engine.CRASH_FILE)
                    .writeText("$stamp on thread ${thread.name}\n$sw")
                Trace.log("LIFE", "CRASH on thread ${thread.name}: $error")
                Trace.app.flush()
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Trace.log("LIFE", "trim memory level $level")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Trace.log("LIFE", "low memory")
    }
}
