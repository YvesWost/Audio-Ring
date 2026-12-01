package io.github.mkckr0.audio_share_app.service

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug helper: logcat is unreachable on some ROMs over adb, so mirror the
 * capture pipeline into files/as.log that can be pulled with `run-as`.
 */
object AppLog {

    @Volatile
    private var file: File? = null

    fun init(context: Context) {
        if (file == null) {
            file = File(context.filesDir, "as.log")
        }
    }

    fun d(tag: String, message: String) {
        Log.d(tag, message)
        write(tag, message, null)
    }

    fun w(tag: String, message: String) {
        Log.w(tag, message)
        write(tag, message, null)
    }

    fun e(tag: String, message: String, t: Throwable? = null) {
        Log.e(tag, message, t)
        write(tag, message, t)
    }

    @Synchronized
    private fun write(tag: String, message: String, t: Throwable?) {
        try {
            val target = file ?: return
            if (target.length() > 512_000) {
                target.delete()
            }
            val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
            val text = buildString {
                append(stamp).append(" [").append(tag).append("] ").append(message).append('\n')
                if (t != null) {
                    append(t.stackTraceToString()).append('\n')
                }
            }
            target.appendText(text)
        } catch (_: Exception) {
        }
    }
}
