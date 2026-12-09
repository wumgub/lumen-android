package com.lumen.android.viz

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.lumen.android.playback.AudioTap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay

/** How many visualizers are on screen; the tap only runs while there's one. */
private val users = AtomicInteger()

private class Clock {
    val startNs = System.nanoTime()
    var lastNs = 0L
    var dt = 1 / 60f
}

/**
 * A live visualizer. It pulls audio from [AudioTap] each frame (capped at
 * [fps]), runs the analyser and redraws. With [glow], on Android 12 and newer,
 * a blurred copy underneath gives the neon glow the desktop gets from canvas
 * shadows. With [demo] it plays a made-up signal while nothing is playing (for
 * previews).
 *
 * It only works while it can be seen: [active] false (something covers it) or
 * scrolled off screen, it stops analysing and drawing and lets the audio tap
 * rest. Once the music stops and the bars have fallen, it stops redrawing too.
 */
@Composable
fun Visualizer(
    kind: VizKind,
    colors: VizColors,
    fps: Int,
    modifier: Modifier = Modifier,
    demo: Boolean = false,
    glow: Boolean = true,
    active: Boolean = true,
) {
    val spectrum = remember { Spectrum() }
    val state = remember { VizState() }
    val clock = remember { Clock() }
    var frameNs by remember { mutableLongStateOf(0L) }
    var onScreen by remember { mutableStateOf(true) }
    val running = active && onScreen

    DisposableEffect(running) {
        if (running) AudioTap.enabled = users.incrementAndGet() > 0
        onDispose { if (running) AudioTap.enabled = users.decrementAndGet() > 0 }
    }
    LaunchedEffect(kind) { state.reset() }
    LaunchedEffect(fps, running) {
        if (!running) return@LaunchedEffect
        clock.lastNs = 0L
        val minGap = 1_000_000_000L / fps.coerceIn(10, 120)
        while (true) {
            if (!demo && !AudioTap.hasAudio() && spectrum.frame.silent() && state.settled()) {
                // Nothing to show and nothing left falling: check back now and then.
                clock.lastNs = 0L
                delay(200)
                continue
            }
            withFrameNanos { now ->
                // A little slack so a 60 fps cap on a 60 Hz screen doesn't skip frames.
                if (now - clock.lastNs >= minGap - 2_000_000L) {
                    clock.dt = if (clock.lastNs == 0L) 1 / 60f else ((now - clock.lastNs) / 1e9f).coerceAtMost(0.25f)
                    clock.lastNs = now
                    if (!AudioTap.read(spectrum.samples)) {
                        if (demo) demoSignal(spectrum.samples, (now - clock.startNs) / 1e9f) else spectrum.samples.fill(0f)
                    }
                    spectrum.analyse(clock.dt)
                    frameNs = now
                }
            }
        }
    }

    val blur = with(LocalDensity.current) { 10.dp.toPx() }
    Box(
        modifier.onGloballyPositioned {
            // Clipped to the screen and any scrolling parent: empty once scrolled away.
            val b = it.boundsInWindow()
            onScreen = b.width > 0f && b.height > 0f
        },
    ) {
        if (!running) return@Box
        if (glow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Canvas(
                Modifier.fillMaxSize().graphicsLayer {
                    renderEffect = BlurEffect(blur, blur, TileMode.Decal)
                    alpha = 0.9f
                },
            ) {
                val t = (frameNs - clock.startNs) / 1e9f
                drawVisualizer(kind, spectrum.frame, colors, state, t, clock.dt, glowPass = true)
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val t = (frameNs - clock.startNs) / 1e9f
            drawVisualizer(kind, spectrum.frame, colors, state, t, clock.dt, glowPass = false)
        }
    }
}

/**
 * A stand-in for music: a kick-like low thump on a beat, a mid chord that
 * swells, a little shimmer and a hi-hat-ish tick, so a preview has something
 * in every band to draw. It peaks below full scale (0.4 + 3 × 0.12 + 3 × 0.05 + 2 × 0.03 + 0.1).
 */
internal fun demoSignal(out: FloatArray, t: Float) {
    val rate = 44_100f
    val beat = (t * 2f) % 1f
    val kick = 0.4f * (1f - beat).let { it * it * it }
    val swell = 0.5f + 0.5f * sin(t * 0.9f)
    val shimmer = 0.5f + 0.5f * sin(t * 2.3f + 1f)
    // A noisy snare on the off-beat, which fills the bands the way real music does.
    val snare = 0.1f * ((beat + 0.5f) % 1f).let { 1f - it }.let { it * it * it * it }
    val noise = Random(t.toBits())
    val start = t - out.size / rate
    for (i in out.indices) {
        val x = start + i / rate
        val w = 2f * PI.toFloat() * x
        out[i] = kick * sin(w * 55f) +
            0.12f * swell * (sin(w * 220f) + sin(w * 277f) + sin(w * 330f)) +
            0.05f * shimmer * (sin(w * 1760f) + sin(w * 3520f) + sin(w * 5274f)) +
            // Hi-hat territory: the treble band starts near 9 kHz.
            0.03f * (1f - beat) * (sin(w * 9600f) + sin(w * 12_500f)) +
            snare * (noise.nextFloat() * 2f - 1f)
    }
}
