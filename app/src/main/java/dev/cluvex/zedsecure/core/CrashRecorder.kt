package dev.cluvex.zedsecure.core

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object CrashRecorder {
    private const val CRASH_FILE_NAME = "last_crash.txt"
    private const val MAX_BYTES = 16_384

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writeCrash(appContext, thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun writeCrash(context: Context, thread: Thread, throwable: Throwable) {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val text = buildString {
            append("Time: ").append(timestamp).append('\n')
            append("Thread: ").append(thread.name).append('\n')
            append("Type: ").append(throwable.javaClass.name).append('\n')
            append("Message: ").append(throwable.message.orEmpty()).append("\n\n")
            append(sw.toString())
        }.take(MAX_BYTES)
        File(context.filesDir, CRASH_FILE_NAME).writeText(text, Charsets.UTF_8)
    }
}
