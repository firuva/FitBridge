package dev.fitbridge.band

import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.view.KeyEvent
import dev.fitbridge.session.MediaMessages

/**
 * Bridges the band's media requests to the phone's active media session:
 * reads the now-playing state and forwards transport keys and volume.
 */
class MediaBridge(private val context: Context) {

    /** Snapshot of the active player, with empty fields when nothing plays. */
    data class Snapshot(
        val metadata: MediaMessages.Metadata,
        val state: MediaMessages.PlaybackState,
        val volume: Int,
        val volumeMax: Int,
    )

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sessions = context.getSystemService(Context.MEDIA_SESSION_SERVICE)
        as? MediaSessionManager

    /**
     * The most recently active controller, or null. Reading other apps'
     * sessions needs notification access; without it this returns null and
     * the band gets an empty state instead of an error.
     */
    fun controller(): MediaController? = runCatching {
        val manager = sessions ?: return null
        manager.getActiveSessions(null).maxByOrNull { it.playbackState?.lastPositionUpdateTime ?: 0L }
    }.getOrNull()

    fun snapshot(): Snapshot {
        val controller = controller()
        val metadata = controller?.metadata
        val playback = controller?.playbackState
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val volumeMax = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return Snapshot(
            metadata = MediaMessages.Metadata(
                title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
                artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
                album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
                durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0,
                appId = controller?.packageName.orEmpty(),
            ),
            state = MediaMessages.PlaybackState(
                playback = when (playback?.state) {
                    PlaybackState.STATE_PLAYING -> MediaMessages.Playback.PLAYING
                    PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING,
                    PlaybackState.STATE_CONNECTING -> MediaMessages.Playback.PAUSED
                    else -> MediaMessages.Playback.STOPPED
                },
                positionMs = playback?.position ?: 0,
                appId = controller?.packageName.orEmpty(),
            ),
            volume = volume,
            volumeMax = volumeMax,
        )
    }

    fun isPlaying(): Boolean = snapshot().state.playback == MediaMessages.Playback.PLAYING

    /** Runs a band command on the active player; returns a short log line. */
    fun execute(command: MediaMessages.Command): String {
        val controller = controller()
        return when (command) {
            MediaMessages.Command.Play -> {
                controller?.transportControls?.play(); "воспроизведение"
            }
            MediaMessages.Command.Pause -> {
                controller?.transportControls?.pause(); "пауза"
            }
            MediaMessages.Command.Next -> {
                controller?.transportControls?.skipToNext(); "следующий трек"
            }
            MediaMessages.Command.Previous -> {
                controller?.transportControls?.skipToPrevious(); "предыдущий трек"
            }
            MediaMessages.Command.Stop -> {
                controller?.transportControls?.stop(); "стоп"
            }
            MediaMessages.Command.VolumeUp -> {
                audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0,
                )
                "громкость выше"
            }
            MediaMessages.Command.VolumeDown -> {
                audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0,
                )
                "громкость ниже"
            }
            is MediaMessages.Command.VolumeSet -> {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audio.setStreamVolume(
                    AudioManager.STREAM_MUSIC, command.level.coerceIn(0, max), 0,
                )
                "громкость ${command.level}"
            }
        }
    }

    /** Dispatches a raw media key, a fallback when no controller is active. */
    fun dispatchKey(code: Int, playing: Boolean) {
        val key = when {
            code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            code == KeyEvent.KEYCODE_MEDIA_NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            code == KeyEvent.KEYCODE_MEDIA_PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> if (playing) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }
}
