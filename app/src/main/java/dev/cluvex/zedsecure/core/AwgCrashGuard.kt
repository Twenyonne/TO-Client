package dev.cluvex.zedsecure.core

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object AwgCrashGuard {
    private const val PREFS = "to_awg_guard"
    private const val KEY_IN_FLIGHT = "in_flight"
    private const val KEY_LAST_CRASH_TS = "last_crash_ts"
    private const val STEP_FILE = "last_awg_step.txt"

    fun markStep(context: Context, step: String, markInFlight: Boolean? = null) {
        val app = context.applicationContext
        if (markInFlight != null) {
            runCatching {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_IN_FLIGHT, markInFlight)
                    .commit()
            }
        }
        runCatching {
            val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
            File(app.filesDir, STEP_FILE).writeText("$ts $step", Charsets.UTF_8)
        }
    }

    fun markHealthy(context: Context) {
        val app = context.applicationContext
        runCatching {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_IN_FLIGHT, false)
                .commit()
        }
        runCatching {
            val f = File(app.filesDir, STEP_FILE)
            if (f.exists()) f.delete()
        }
    }

    fun checkAndConsumeUncleanPreviousRun(context: Context): Boolean {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val wasInFlight = prefs.getBoolean(KEY_IN_FLIGHT, false)
        if (wasInFlight) {
            prefs.edit()
                .putBoolean(KEY_IN_FLIGHT, false)
                .putLong(KEY_LAST_CRASH_TS, System.currentTimeMillis())
                .commit()
        }
        return wasInFlight
    }
}
