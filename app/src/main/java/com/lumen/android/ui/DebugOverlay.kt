package com.lumen.android.ui

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The prefs key for Settings → Debug overlay. */
internal const val KEY_DEBUG_OVERLAY = "debugOverlay"

/**
 * Settings → Debug overlay: how much CPU and memory Lumen is using, like the
 * desktop app's. The playback service runs in the same process, so decoding
 * and the visualizer are counted too. Sampled once a second, only while shown.
 */
@Composable
internal fun DebugOverlay(modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf("CPU -  MEM -") }
    LaunchedEffect(Unit) {
        var last = SystemClock.elapsedRealtime() to Process.getElapsedCpuTime()
        while (true) {
            delay(1000)
            val now = SystemClock.elapsedRealtime() to Process.getElapsedCpuTime()
            val cpu = cpuPercent(now.second - last.second, now.first - last.first)
            // getPss walks the process's memory maps, so keep it off the main thread.
            val pssKb = withContext(Dispatchers.Default) { Debug.getPss() }
            text = String.format(Locale.ROOT, "CPU %.1f%%  MEM %s", cpu, formatKb(pssKb))
            last = now
        }
    }
    Text(
        text,
        color = Color(0xFFE1E1E1),
        fontSize = 11.sp,
        fontFamily = FontFamily.Monospace,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .border(1.dp, LumenBg3, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** Percent of one core, like the desktop app and top (so it can pass 100). */
internal fun cpuPercent(cpuMs: Long, wallMs: Long): Float = cpuMs * 100f / wallMs.coerceAtLeast(1L)

internal fun formatKb(kb: Long): String =
    if (kb >= 1024 * 1024) String.format(Locale.ROOT, "%.2f GB", kb / 1048576.0)
    else String.format(Locale.ROOT, "%.0f MB", kb / 1024.0)
