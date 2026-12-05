package com.lumen.android.playback

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.lumen.android.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Hosts the ExoPlayer in a MediaSessionService so playback keeps running in the
 * background with lockscreen / notification controls. The audio path carries
 * Lumen's volume stage (up to 150%) and the visualizer tap, and the service
 * records listening stats, evens out loudness (Balance volume) and runs the
 * sleep timer.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private var tracker: ListenTracker? = null
    private var balance: BalanceVolume? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("lumen", Context.MODE_PRIVATE)
        Volume.level = prefs.getFloat(KEY_VOLUME, 1f)

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val player = ExoPlayer.Builder(this, LumenRenderersFactory(this))
            .setMediaSourceFactory(DefaultMediaSourceFactory(Mp4LeftoversDataSource.Factory(this)))
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        tracker = ListenTracker(player, AppDatabase.get(this).statsDao(), prefs, scope)
        balance = BalanceVolume(this, player, AppDatabase.get(this).loudnessDao(), prefs, scope)
        player.addListener(SkipBroken(player))
        PlaybackLog.init(this)
        PlaybackLog.add("service started, Lumen volume ${Volume.level}")
        player.addAnalyticsListener(Logger(player, getSystemService(AudioManager::class.java)))
        session = MediaSession.Builder(this, player).build()
        main.launch { runSleepTimer(player) }
    }

    /**
     * Fade out over the sleep timer's last seconds, then pause. The fade is
     * its own factor in Lumen's gain stage, so the volume setting and Balance
     * volume (which uses the player's volume) are left alone.
     */
    private suspend fun runSleepTimer(player: ExoPlayer) {
        SleepTimer.running.collectLatest { r ->
            Volume.fade = 1f
            if (r == null) return@collectLatest
            while (true) {
                val left = SleepTimer.leftMs(r)
                if (left == 0L) {
                    player.pause()
                    // Back to full once the pause has reached the speaker.
                    delay(300)
                    Volume.fade = 1f
                    SleepTimer.finished()
                    return@collectLatest
                }
                if (left <= SleepTimer.FADE_MS) {
                    Volume.fade = SleepTimer.fadeFactor(left)
                    delay(50)
                } else {
                    delay((left - SleepTimer.FADE_MS).coerceAtMost(1000L))
                }
            }
        }
    }

    /**
     * A song that can't be played (gone, half-synced, or a format the phone
     * can't decode) would leave the player stopped with an error. Move on to
     * the next one instead, until every song in the queue has been tried.
     */
    private class SkipBroken(private val player: ExoPlayer) : Player.Listener {
        private var failures = 0

        override fun onPlayerError(error: PlaybackException) {
            lastFailed = player.currentMediaItem?.mediaMetadata?.title?.toString()
            failures++
            if (failures >= player.mediaItemCount || !player.hasNextMediaItem()) {
                // Nothing left to try. Play prepares it again.
                failures = 0
                return
            }
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) failures = 0
        }
    }

    /** Writes what playback is doing to [PlaybackLog]. */
    private class Logger(private val player: ExoPlayer, private val audio: AudioManager?) : AnalyticsListener {
        private fun state(s: Int) = when (s) {
            Player.STATE_IDLE -> "idle"
            Player.STATE_BUFFERING -> "buffering"
            Player.STATE_READY -> "ready"
            Player.STATE_ENDED -> "ended"
            else -> "$s"
        }

        override fun onMediaItemTransition(t: AnalyticsListener.EventTime, item: MediaItem?, reason: Int) {
            PlaybackLog.add("song: ${item?.mediaMetadata?.title} <${item?.localConfiguration?.uri}>")
        }

        override fun onPlaybackStateChanged(t: AnalyticsListener.EventTime, s: Int) {
            PlaybackLog.add("state: ${state(s)}")
        }

        override fun onIsPlayingChanged(t: AnalyticsListener.EventTime, playing: Boolean) {
            if (!playing) {
                PlaybackLog.add("paused (playWhenReady=${player.playWhenReady}, suppressed=${player.playbackSuppressionReason})")
                return
            }
            val media = audio?.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            PlaybackLog.add(
                "playing: phone volume $media/$max, player volume ${player.volume}, " +
                    "Lumen volume ${Volume.level}, boost ${Volume.boost}",
            )
        }

        override fun onPlayerError(t: AnalyticsListener.EventTime, error: PlaybackException) {
            val causes = generateSequence(error.cause) { it.cause }.take(5)
                .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
            PlaybackLog.add("ERROR ${error.errorCodeName}: ${error.message} | $causes")
        }

        override fun onAudioInputFormatChanged(t: AnalyticsListener.EventTime, f: Format, e: DecoderReuseEvaluation?) {
            PlaybackLog.add("format: ${f.sampleMimeType} ${f.sampleRate} Hz, ${f.channelCount} ch, pcm ${f.pcmEncoding}")
        }

        override fun onAudioDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            PlaybackLog.add("decoder: $name")
        }

        override fun onAudioTrackInitialized(t: AnalyticsListener.EventTime, c: AudioSink.AudioTrackConfig) {
            PlaybackLog.add("output: ${c.sampleRate} Hz, encoding ${c.encoding}, offload ${c.offload}")
        }

        override fun onAudioSinkError(t: AnalyticsListener.EventTime, e: Exception) {
            PlaybackLog.add("sink error: ${e.javaClass.simpleName}: ${e.message}")
        }

        override fun onAudioCodecError(t: AnalyticsListener.EventTime, e: Exception) {
            PlaybackLog.add("codec error: ${e.javaClass.simpleName}: ${e.message}")
        }

        override fun onAudioUnderrun(t: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
            PlaybackLog.add("underrun: ${elapsedSinceLastFeedMs} ms since last feed")
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        main.cancel()
        tracker?.release()
        tracker = null
        balance?.release()
        balance = null
        session?.run {
            player.release()
            release()
        }
        session = null
        // The scope isn't cancelled: the last session's save may still be running.
        super.onDestroy()
    }

    companion object {
        const val KEY_VOLUME = "volume"

        /** The title of the last song that couldn't be played, for the app's message. */
        @Volatile var lastFailed: String? = null
    }
}
