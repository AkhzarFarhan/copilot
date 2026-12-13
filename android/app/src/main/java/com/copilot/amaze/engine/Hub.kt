package com.copilot.amaze.engine

import android.content.Context

/** Process-wide access to the one [Engine]. Created on first use. */
object Hub {
    @Volatile private var instance: Engine? = null

    fun engine(context: Context): Engine =
        instance ?: synchronized(this) {
            instance ?: Engine(context.applicationContext).also { instance = it }
        }

    /** Tests only: forget the engine so the next call builds one for a new context. */
    internal fun resetForTest() {
        instance = null
    }
}
