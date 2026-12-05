package com.lumen.android.playback

import android.os.SystemClock
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The sleep timer: pause after a set time, fading out over the last few
 * seconds. It counts real time, playing or not, like a phone's timer. The UI
 * sets it here and PlaybackService (same process) does the fading and pausing.
 */
object SleepTimer {
    const val FADE_MS = 15_000L

    /** The quick choices, in minutes. */
    val PRESETS = listOf(15 to "15 min", 30 to "30 min", 60 to "1 hour")

    data class Running(val endsAt: Long, val minutes: Int)

    private val _running = MutableStateFlow<Running?>(null)
    val running: StateFlow<Running?> = _running

    fun start(minutes: Int) {
        _running.value = Running(SystemClock.elapsedRealtime() + minutes * 60_000L, minutes)
        PlaybackLog.add("sleep timer: $minutes min")
    }

    fun stop() {
        if (_running.value != null) PlaybackLog.add("sleep timer: off")
        _running.value = null
    }

    /** Called by the service once it has paused. */
    internal fun finished() {
        _running.value = null
        PlaybackLog.add("sleep timer: paused")
    }

    fun leftMs(r: Running): Long = (r.endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    /**
     * How loud to play with [leftMs] to go: full until the fade, then down to 0.
     * Squared, because hearing is logarithmic: a straight line would sound
     * like nothing happens for a while and then a sudden drop at the end.
     */
    fun fadeFactor(leftMs: Long): Float = (leftMs.toFloat() / FADE_MS).coerceIn(0f, 1f).let { it * it }

    /**
     * Minutes from what someone typed: "45", "45m", "1h", "1h30", "1:30" or
     * "1.5h". Null for anything else, or for nothing at all.
     */
    fun parseMinutes(input: String): Int? {
        val s = input.trim().lowercase().replace(" ", "")
            .removeSuffix("mins").removeSuffix("min").removeSuffix("m")
        val minutes = when {
            ':' in s -> s.split(':', limit = 2).let { (h, m) -> (h.toDoubleOrNull() ?: return null) * 60 + (m.toDoubleOrNull() ?: return null) }
            'h' in s -> s.split('h', limit = 2).let { (h, m) ->
                (h.toDoubleOrNull() ?: return null) * 60 + if (m.isEmpty()) 0.0 else (m.toDoubleOrNull() ?: return null)
            }
            else -> s.toDoubleOrNull() ?: return null
        }.roundToInt()
        return minutes.takeIf { it in 1..24 * 60 }
    }

    /** "12:34", or "1:02:03" past an hour. */
    fun formatLeft(ms: Long): String {
        val s = ceil(ms / 1000.0).toLong()
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }
}
