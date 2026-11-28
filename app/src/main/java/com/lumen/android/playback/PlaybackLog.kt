package com.lumen.android.playback

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A short log of what playback did, kept in the app's files so it survives
 * restarts. Settings → About shows it and can share it, since Android only
 * hands out the system log over adb.
 */
object PlaybackLog {
    private const val KEEP = 400
    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private var file: File? = null
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(context: Context): Unit = synchronized(lock) {
        if (file != null) return
        val f = File(context.filesDir, "playback.log")
        file = f
        if (f.exists()) runCatching { f.readLines().takeLast(KEEP).forEach { lines.addLast(it) } }
        // Note crashes too, then let Android handle them as usual.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            add("CRASH on ${thread.name}: ${e.stackTraceToString().lines().take(12).joinToString(" / ")}")
            previous?.uncaughtException(thread, e)
        }
    }

    fun add(message: String): Unit = synchronized(lock) {
        lines.addLast("${time.format(Date())}  $message")
        while (lines.size > KEEP) lines.removeFirst()
        runCatching { file?.writeText(lines.joinToString("\n", postfix = "\n")) }
        Unit
    }

    fun text(): String = synchronized(lock) { lines.joinToString("\n") }

    fun clear(): Unit = synchronized(lock) {
        lines.clear()
        runCatching { file?.delete() }
        Unit
    }
}
