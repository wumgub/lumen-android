package com.lumen.android

import androidx.media3.common.C
import com.lumen.android.library.fold
import com.lumen.android.playback.AudioTap
import com.lumen.android.playback.Mp4Leftovers
import com.lumen.android.playback.R128
import com.lumen.android.playback.SleepTimer
import com.lumen.android.playback.Volume
import com.lumen.android.ui.cpuPercent
import com.lumen.android.ui.formatKb
import com.lumen.android.ui.seekSettled
import com.lumen.android.viz.demoSignal
import com.lumen.android.theme.APP_ICONS
import com.lumen.android.theme.IconSwitcher
import com.lumen.android.theme.PRESET_TOKENS
import com.lumen.android.playback.gainFor
import com.lumen.android.theme.exportTokens
import com.lumen.android.theme.parseTokens
import com.lumen.android.update.compareVersions
import com.lumen.android.viz.BINS
import com.lumen.android.viz.FFT_SIZE
import com.lumen.android.viz.Spectrum
import com.lumen.android.viz.AudioFrame
import com.lumen.android.viz.BarBrushes
import com.lumen.android.viz.VizState
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LogicTest {
    @Test
    fun foldMatchesAcrossCaseAndAccents() {
        assertEquals("кино", fold("Кино"))
        assertEquals("елка", fold("Ёлка"))
        assertEquals("beyonce", fold("Beyoncé"))
        assertEquals("rob co chcesz", fold("Rób Co Chcesz"))
    }

    @Test
    fun r128MeasuresASine() {
        // A stereo 1 kHz sine at −20 dBFS measures about −20 LUFS, like on desktop.
        val rate = 44_100
        val meter = R128(rate, 2)
        val buf = FloatArray(rate * 2)
        for (second in 0 until 5) {
            for (i in 0 until rate) {
                val v = (0.1 * sin((second * rate + i) * 1000.0 * 2 * PI / rate)).toFloat()
                buf[2 * i] = v
                buf[2 * i + 1] = v
            }
            meter.add(buf, buf.size)
        }
        assertEquals(-20.0, meter.integrated()!!, 0.5)
        assertEquals(0.1, meter.peak, 0.001)
        assertEquals(null, R128(rate, 2).also { it.add(FloatArray(rate * 2), rate * 2) }.integrated())
    }

    @Test
    fun balanceGainTurnsLoudDownAndQuietUpWithoutClipping() {
        fun db(g: Double) = 20 * kotlin.math.log10(g)
        assertEquals(-6.0, db(gainFor(-10.0, 1.0)), 1e-9)
        assertEquals(6.0, db(gainFor(-22.0, 0.2)), 1e-9)
        assertEquals(12.0, db(gainFor(-40.0, 0.01)), 1e-9)
        assertEquals(0.89 / 0.6, gainFor(-22.0, 0.6), 1e-9)
        assertEquals(1.0, gainFor(-22.0, 1.0), 1e-9)
    }

    @Test
    fun foldKeepsLettersWholeOutsideLatin() {
        assertEquals(fold("が"), fold("ガ"))
        assertNotEquals(fold("か"), fold("が"))
        assertEquals(fold("ガル"), fold("ｶﾞﾙ"))
        assertEquals("ひかる", fold("ヒカル"))
        assertEquals("米津玄師", fold("米津玄師"))
        assertEquals("아이유", fold("아이유"))
        assertNotEquals(fold("शकर"), fold("शंकर"))
    }

    @Test
    fun versionsCompareNumerically() {
        assertTrue(compareVersions("0.10.0", "0.9.2") > 0)
        assertEquals(0, compareVersions("v0.4.0", "0.4"))
        assertTrue(compareVersions("0.3.2", "0.4.0") < 0)
    }

    @Test
    fun visualizerRestsOnceTheMusicStops() {
        val spectrum = Spectrum()
        // Something playing: not silent.
        for (i in spectrum.samples.indices) spectrum.samples[i] = sin(2 * PI * 440 * i / 44_100).toFloat() * 0.5f
        spectrum.analyse(1 / 30f)
        assertTrue(!spectrum.frame.silent())
        // Then silence: the smoothing lets it fall for a moment, then it's quiet.
        spectrum.samples.fill(0f)
        spectrum.analyse(1 / 30f)
        assertTrue(!spectrum.frame.silent())
        repeat(200) { spectrum.analyse(1 / 30f) }
        assertTrue(spectrum.frame.silent())
        assertTrue(AudioFrame().silent())

        val state = VizState()
        assertTrue(state.settled())
        state.peaks[10] = 0.3f
        assertTrue(!state.settled())
    }

    @Test
    fun barGradientsAreMadeOnce() {
        val b = BarBrushes(Color.Red, Color.Blue, 500f)
        // Same height and colour: the very same brush, not a new one each frame.
        assertTrue(b.get(false, 200f) === b.get(false, 200f))
        assertTrue(b.get(false, 200f) === b.get(false, 200.6f))
        assertTrue(b.get(false, 200f) !== b.get(false, 201f))
        assertTrue(b.get(false, 200f) !== b.get(true, 200f))
        assertTrue(b.get(false, 50f) !== b.get(false, 400f))
        // Anything from nothing to past the top is fine.
        b.get(true, 0f)
        b.get(true, 9999f)
    }

    @Test
    fun seekBarWaitsForThePlayerToCatchUp() {
        // Right after dropping the bar at 1:30 the player still says 0:20: keep waiting.
        assertTrue(!seekSettled(now = 20_000, target = 90_000, sinceMs = 100))
        // It got there, maybe a little past from playing on.
        assertTrue(seekSettled(now = 90_000, target = 90_000, sinceMs = 100))
        assertTrue(seekSettled(now = 90_400, target = 90_000, sinceMs = 300))
        // Seeking backwards works the same way.
        assertTrue(!seekSettled(now = 120_000, target = 30_000, sinceMs = 200))
        assertTrue(seekSettled(now = 30_050, target = 30_000, sinceMs = 200))
        // Never stuck: after two seconds trust the player whatever it says.
        assertTrue(seekSettled(now = 20_000, target = 90_000, sinceMs = 2_000))
    }

    @Test
    fun aBetaComesBeforeItsRelease() {
        assertTrue(compareVersions("0.4.6-beta.1", "0.4.6") < 0)
        assertTrue(compareVersions("v0.4.6", "0.4.6-beta.1") > 0)
        assertTrue(compareVersions("0.4.6-beta.1", "0.4.5") > 0)
        assertTrue(compareVersions("0.4.6-beta.2", "0.4.6-beta.10") < 0)
        assertEquals(0, compareVersions("v0.4.6-beta.1", "0.4.6-beta.1"))
        assertTrue(compareVersions("0.4.6-beta.1", "0.4.7") < 0)
    }

    @Test
    fun plainIconsAreFlat() {
        // Black and White are single solid colours, like Nothing OS's icons.
        for (id in listOf("black", "white")) {
            for (part in listOf("bg", "fg")) {
                val xml = java.io.File("src/main/res/drawable/ic_launcher_${part}_$id.xml").readText()
                assertTrue("$part $id has a gradient", "gradient" !in xml)
                assertEquals("$part $id", 1, Regex("fillColor=\"(#[0-9a-f]{8})\"").findAll(xml).map { it.groupValues[1] }.toSet().size)
            }
        }
        assertEquals(0x000000, APP_ICONS.first { it.id == "white" }.color)
        assertEquals(0xFFFFFF, APP_ICONS.first { it.id == "black" }.color)
    }

    @Test
    fun themesRoundTrip() {
        val tokens = mapOf("bg" to "#000000", "accent" to "#22d3ee")
        assertEquals(tokens, parseTokens(exportTokens(tokens)))
        assertEquals("#000000", parseTokens("```json\n{\"tokens\":{\"bg\":\"#000000\"}}\n```")?.get("bg"))
    }

    @Test
    fun aSineLandsInTheRightBin() {
        val s = Spectrum()
        val rate = 48_000f
        val hz = 1_000f
        for (i in 0 until FFT_SIZE) s.samples[i] = (sin(2 * PI * hz * i / rate) * 0.5).toFloat()
        repeat(30) { s.analyse(1 / 60f) }
        val peak = (0 until BINS).maxByOrNull { s.frame.freq[it] }!!
        val expected = (hz / (rate / FFT_SIZE)).roundToInt()
        assertTrue("peak $peak, expected ~$expected", abs(peak - expected) <= 1)
        assertTrue(s.frame.freq[peak] > 200)
        assertTrue(s.frame.level > 0.3f)
    }

    @Test
    fun silenceIsZero() {
        val s = Spectrum()
        s.analyse(1 / 60f)
        assertTrue(s.frame.freq.all { it == 0 })
        assertTrue(s.frame.wave.all { it == 128 })
    }

    @Test
    fun theTapReads24BitAudio() {
        // A 24-bit WAV: stereo frames of +half and -quarter scale.
        val b = ByteBuffer.allocate(4 * 6).order(ByteOrder.LITTLE_ENDIAN)
        repeat(4) {
            for (v in intArrayOf(4_194_304, -2_097_152)) {
                b.put((v and 0xff).toByte()).put((v shr 8 and 0xff).toByte()).put((v shr 16).toByte())
            }
        }
        b.flip()
        AudioTap.enabled = true
        AudioTap.configure(48_000, 2, C.ENCODING_PCM_24BIT)
        AudioTap.write(b, 0)
        AudioTap.clock(1_000_000)
        AudioTap.setPlaying(true)
        val out = FloatArray(4)
        assertTrue(AudioTap.read(out))
        out.forEach { assertEquals(0.125f, it, 1e-4f) }
        AudioTap.setPlaying(false)
        AudioTap.enabled = false
    }

    @Test
    fun everyThemeHasAnIcon() {
        val ids = APP_ICONS.map { it.id }
        for (theme in PRESET_TOKENS.keys + "blackout") assertTrue(theme, theme in ids)
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(1, APP_ICONS.count { it.alias == ".MainActivity" })
    }

    @Test
    fun customPicksTheClosestIcon() {
        assertEquals("red", IconSwitcher.nearest(0xF04040))
        assertEquals("green", IconSwitcher.nearest(0x30E890))
    }

    private fun box(type: String, vararg body: ByteArray): ByteArray {
        val content = body.fold(ByteArray(0)) { a, b -> a + b }
        return ByteBuffer.allocate(8 + content.size).putInt(8 + content.size).put(type.toByteArray()).put(content).array()
    }

    // Like the real files: a plain mp4a entry that still holds its sinf.
    private fun fragmentedMp4(sampleEntry: String): ByteArray = box("ftyp", ByteArray(8)) +
        box("moov", box("trak", box("stsd", box(sampleEntry, ByteArray(20), box("sinf", box("frma", "mp4a".toByteArray())))))) +
        box("moof", box("mfhd", ByteArray(8)), box("traf", box("tfhd", ByteArray(8)), box("senc", ByteArray(12)),
            box("saiz", ByteArray(9)), box("saio", ByteArray(12)), box("trun", ByteArray(12)))) +
        box("mdat", ByteArray(32))

    private fun leftovers(file: ByteArray) = Mp4Leftovers.find(file.size.toLong()) { at, buf, len ->
        val n = minOf(len, file.size - at.toInt()).coerceAtLeast(0)
        System.arraycopy(file, at.toInt(), buf, 0, n)
        n
    }

    @Test
    fun leftoverEncryptionBoxesAreHidden() {
        val file = fragmentedMp4("mp4a")
        val types = leftovers(file)
        assertEquals(3, types.size)
        // Patch it in uneven reads, as the player does.
        val out = file.copyOf()
        var pos = 0
        for (chunk in listOf(7, 50, 3, 1000)) {
            val n = minOf(chunk, out.size - pos)
            if (n <= 0) break
            Mp4Leftovers.patch(out, pos, n, pos.toLong(), types)
            pos += n
        }
        val text = String(out, Charsets.ISO_8859_1)
        assertTrue("senc" !in text && "saiz" !in text && "saio" !in text)
        assertTrue("trun" in text && "tfhd" in text)
        assertEquals(file.size, out.size)
        assertEquals(3, Regex("free").findAll(text).count())
    }

    @Test
    fun realEncryptionAndOtherFilesAreLeftAlone() {
        assertEquals(0, leftovers(fragmentedMp4("enca")).size)
        assertEquals(0, leftovers("ID3".toByteArray() + ByteArray(200)).size)
        assertEquals(0, leftovers(ByteArray(0)).size)
    }

    @Test
    fun sleepTimerReadsTypedTimes() {
        assertEquals(45, SleepTimer.parseMinutes("45"))
        assertEquals(45, SleepTimer.parseMinutes(" 45 min "))
        assertEquals(45, SleepTimer.parseMinutes("45mins"))
        assertEquals(45, SleepTimer.parseMinutes("45m"))
        assertEquals(60, SleepTimer.parseMinutes("1h"))
        assertEquals(90, SleepTimer.parseMinutes("1h30"))
        assertEquals(90, SleepTimer.parseMinutes("1h30m"))
        assertEquals(90, SleepTimer.parseMinutes("1:30"))
        assertEquals(90, SleepTimer.parseMinutes("1.5h"))
        assertNull(SleepTimer.parseMinutes(""))
        assertNull(SleepTimer.parseMinutes("0"))
        assertNull(SleepTimer.parseMinutes("soon"))
        assertNull(SleepTimer.parseMinutes("-5"))
        assertNull(SleepTimer.parseMinutes("h"))
        assertNull(SleepTimer.parseMinutes("2000"))
    }

    @Test
    fun sleepTimerFadesOverItsLastFifteenSeconds() {
        assertEquals(15_000L, SleepTimer.FADE_MS)
        assertEquals(1f, SleepTimer.fadeFactor(60_000), 0f)
        assertEquals(1f, SleepTimer.fadeFactor(SleepTimer.FADE_MS), 0f)
        assertEquals(0.25f, SleepTimer.fadeFactor(SleepTimer.FADE_MS / 2), 1e-6f)
        assertEquals(0f, SleepTimer.fadeFactor(0), 0f)
        // Always getting quieter as the end nears.
        var last = 2f
        for (ms in SleepTimer.FADE_MS downTo 0 step 500) {
            val f = SleepTimer.fadeFactor(ms)
            assertTrue(f < last)
            last = f
        }
        assertEquals("12:34", SleepTimer.formatLeft(754_000))
        assertEquals("1:00", SleepTimer.formatLeft(59_200))
        assertEquals("1:02:03", SleepTimer.formatLeft(3_723_000))
    }

    @Test
    fun fadeIsPartOfLumensGain() {
        Volume.level = 1.2f
        Volume.boost = 1.1f
        Volume.fade = 0.5f
        assertEquals(1.2f * 1.1f * 0.5f, Volume.gain, 1e-6f)
        Volume.level = 1f
        Volume.boost = 1f
        Volume.fade = 1f
        assertEquals(1f, Volume.gain, 0f)
    }

    @Test
    fun debugOverlayNumbers() {
        assertEquals(50f, cpuPercent(500, 1000), 1e-4f)
        assertEquals(150f, cpuPercent(1500, 1000), 1e-4f)
        assertEquals(0f, cpuPercent(0, 0), 0f)
        assertEquals("120 MB", formatKb(120 * 1024))
        assertEquals("1.50 GB", formatKb(1536 * 1024))
    }

    @Test
    fun demoSignalLooksLikeMusic() {
        val spectrum = Spectrum()
        for (frame in 0 until 30) {
            demoSignal(spectrum.samples, 0.2f + frame / 60f)
            spectrum.analyse(1 / 60f)
        }
        val f = spectrum.frame
        assertTrue(spectrum.samples.all { it in -1f..1f })
        assertTrue(f.level > 0.05f)
        assertTrue(f.bass > 0f && f.mid > 0f && f.treble > 0f)
        // Not silence in the waveform either.
        assertTrue(f.wave.any { it != 128 })
    }
}
