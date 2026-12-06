package app.hihu

import android.app.PendingIntent
import android.database.ContentObserver
import android.provider.Settings
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.PlaybackException
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import app.hihu.music.LiveStreamException
import app.hihu.music.LiveStreams
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Owns the one ExoPlayer and its MediaSession, which gives the notification, lockscreen and
 * headset controls. The UI reaches it only through state.Playback's MediaController.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val normalizer get() = (application as HihuApplication).normalizer

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val player = ExoPlayer.Builder(this)
            // Downloaded songs come from the cache with no network; the rest stream.
            .setMediaSourceFactory(DefaultMediaSourceFactory((application as HihuApplication).offline.playerSource))
            .setAudioAttributes(attributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        // Hand decoding to the audio DSP when the device supports it, so the CPU can sleep while
        // the screen is off. ExoPlayer falls back to normal playback when it cannot. Only where
        // the DSP also handles one song running straight into the next, so no device that lacks
        // it changes songs in the middle of the audio it was handed.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            // Only sound is fetched: a live broadcast also offers its picture, which stays unloaded.
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .setAudioOffloadPreferences(
                AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED)
                    .setIsGaplessSupportRequired(true)
                    .build(),
            )
            .build()

        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        normalizer.attach(player)
        // Playing started from the notification, a headset or Bluetooth while the app was closed:
        // state.Playback binds again, so the radio and the history follow it.
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) (application as HihuApplication).state.playback.connect()
                // Played again, by anyone: a pause for zero volume is over.
                if (playWhenReady) mutedAt = null
                // Remember a pause that came from unplugging, the only one plugging back in undoes.
                // The player reports unplugging even when the user had already paused, so it only
                // counts when the song was playing up to then.
                val wasPlaying = playing
                playing = playWhenReady
                unpluggedAt = when (wasPlaying && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    true -> SystemClock.elapsedRealtime()
                    false -> null
                }
            }

            // A streamed song also holds a Wi-Fi lock, so Wi-Fi does not doze off under it with the
            // screen off; a downloaded or local song needs no network and leaves Wi-Fi alone.
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val streams = mediaItem != null && (application as HihuApplication).offline.streams(mediaItem)
                player.setWakeMode(
                    when (streams) {
                        true -> C.WAKE_MODE_NETWORK
                        false -> C.WAKE_MODE_LOCAL
                    },
                )
            }
        })
        player.addListener(retrying)
        // Followed for as long as the service runs; the player reads it as it plays.
        skipping = (application as HihuApplication).scope.launch {
            (application as HihuApplication).state.preferences.skipSilence.collect { player.skipSilenceEnabled = it }
        }
        connectivity.registerDefaultNetworkCallback(network)
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(Callback(application as HihuApplication))
            .build()
        audio.registerAudioDeviceCallback(headphones, null)
        contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volume)
    }

    private var skipping: Job? = null

    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val main = Handler(Looper.getMainLooper())

    /** How many times the song [retriedId] has been tried again since it last failed for good. */
    private var retries = 0
    private var retriedId: String? = null

    /** The song whose failed stream waits for the phone to be online again, or null. */
    private var waitingFor: String? = null

    /**
     * Tries a stream again when it fails on the network: a few times with a growing wait, or once
     * the phone is online again if it is offline. A song that keeps failing gives way to the next,
     * so the music does not stop over one bad song.
     */
    private val retrying = object : Player.Listener {
        // Another song, picked or come next: what waited to be tried again is moot, and a song that
        // failed before gets its full share of tries when it comes round again.
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (mediaItem?.mediaId == retriedId) return
            waitingFor = null
            retriedId = null
            retries = 0
        }

        override fun onPlayerError(error: PlaybackException) {
            val player = session?.player ?: return
            if (openAsLive(player, error)) return
            // Paused long enough on a broadcast, what was kept of it is gone: join it where it is now.
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                Log.i(TAG, "playback: fell behind the live broadcast, joining it again")
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            if (error.errorCode !in NETWORK_ERRORS) return
            val id = player.currentMediaItem?.mediaId
            if (!online()) {
                Log.w(TAG, "playback: offline, waiting for the network to try again")
                waitingFor = id
                return
            }
            if (id != retriedId) {
                retriedId = id
                retries = 0
            }
            if (retries >= MAX_RETRIES) {
                Log.w(TAG, "playback: a song kept failing (${error.errorCodeName}), playing the next")
                retries = 0
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.prepare()
                }
                return
            }
            val wait = FIRST_RETRY_MS shl retries
            retries++
            Log.w(TAG, "playback: stream failed (${error.errorCodeName}), trying again in $wait ms")
            main.postDelayed({ retry(player, id) }, wait)
        }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            main.post {
                val id = waitingFor ?: return@post
                waitingFor = null
                session?.player?.let { retry(it, id) }
            }
        }
    }

    /**
     * Opens the playing song again as a live broadcast when [error] says it is one, which only
     * the resolver can tell; whether it did. The queue keeps the song's own URI.
     */
    private fun openAsLive(player: Player, error: PlaybackException): Boolean {
        if (generateSequence<Throwable>(error) { it.cause }.none { it is LiveStreamException }) return false
        val item = player.currentMediaItem ?: return false
        val uri = item.localConfiguration?.uri?.toString() ?: return false
        if (LiveStreams.isLive(uri)) return false
        Log.i(TAG, "playback: the song is a live broadcast, opening it as one")
        val live = item.buildUpon().setUri(LiveStreams.uriOf(uri)).setMimeType(MimeTypes.APPLICATION_M3U8).build()
        player.replaceMediaItem(player.currentMediaItemIndex, live)
        player.prepare()
        return true
    }

    /** Opens the failed song [id] again where it stopped, if it is still the one playing and still failed. */
    private fun retry(player: Player, id: String?) {
        if (player.playerError == null || player.currentMediaItem?.mediaId != id) return
        player.prepare()
    }

    private fun online(): Boolean = connectivity.activeNetwork != null

    /** When the song was paused by the headphones coming out; null after any other pause or play. */
    private var unpluggedAt: Long? = null

    /** Whether the player was set to play, as of its last change; the service starts paused. */
    private var playing = false

    /**
     * Plays on when headphones connect, if the user turned that on and the song was paused by
     * unplugging them a little while ago. Not when the user paused it, and not while another app,
     * like a video app, is playing sound: plugging in for that app must not start Hihu. Only while
     * this service runs: Android does not let a closed app start playing on its own.
     */
    private val headphones = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            val app = application as HihuApplication
            if (!app.state.preferences.resumeOnConnect.value) return
            if (addedDevices.none { it.isSink && it.type in HEADPHONES }) return
            val since = unpluggedAt ?: return
            if (SystemClock.elapsedRealtime() - since > RESUME_WINDOW_MS) return
            if (audio.isMusicActive) return
            val player = session?.player ?: return
            if (player.playWhenReady || player.mediaItemCount == 0) return
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            Log.i(TAG, "playback: headphones are back, playing on")
            player.play()
        }
    }

    /** When the song was paused for the media volume going down to zero; null after any play. */
    private var mutedAt: Long? = null

    /**
     * Pauses when the media volume is turned all the way down, and plays on when it comes up
     * again, if the user turned that on. Only a pause it made itself is undone, within a while,
     * and not while another app is playing sound. The system settings change with every volume
     * step, which is how Android tells an app the volume moved.
     */
    private val volume = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            val app = application as HihuApplication
            if (!app.state.preferences.pauseOnMute.value) return
            val player = session?.player ?: return
            val silent = audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
            when (silent) {
                true -> if (player.playWhenReady) {
                    Log.i(TAG, "playback: media volume at zero, pausing")
                    player.pause()
                    mutedAt = SystemClock.elapsedRealtime()
                }
                false -> {
                    val since = mutedAt ?: return
                    mutedAt = null
                    if (SystemClock.elapsedRealtime() - since > RESUME_WINDOW_MS) return
                    if (player.playWhenReady || audio.isMusicActive) return
                    Log.i(TAG, "playback: media volume is up again, playing on")
                    player.play()
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * Stops the service when the app is swiped away while nothing is playing, or always when the
     * user asked for the music to stop with the app.
     */
    @OptIn(UnstableApi::class)
    override fun onTaskRemoved(rootIntent: Intent?) {
        if ((application as HihuApplication).state.preferences.stopOnClose.value) {
            Log.i(TAG, "playback: the app was closed, stopping the music")
            pauseAllPlayersAndStopSelf()
            return
        }
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        skipping?.cancel()
        runCatching { connectivity.unregisterNetworkCallback(network) }
        // Nothing here may stop the player below from being released.
        runCatching { audio.unregisterAudioDeviceCallback(headphones) }
        runCatching { contentResolver.unregisterContentObserver(volume) }
        runCatching { normalizer.detach() }
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    /**
     * Turns the items a controller sends back into playable ones. A controller strips the URI
     * from a MediaItem, so state.Playback carries it in requestMetadata instead. It also hands
     * back the saved queue when playing is resumed after Hihu was closed.
     */
    private class Callback(private val app: HihuApplication) : MediaSession.Callback {
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            app.scope.launch {
                when (val saved = app.state.playback.resumable()) {
                    null -> future.setException(UnsupportedOperationException("playback: nothing to resume"))
                    else -> {
                        // The items carry no modes; the saved shuffle and repeat go on the player itself.
                        mediaSession.player.shuffleModeEnabled = saved.shuffle
                        mediaSession.player.repeatMode = saved.repeatMode
                        future.set(saved.items)
                    }
                }
            }
            return future
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(
                mediaItems.mapTo(mutableListOf()) { item ->
                    item.requestMetadata.mediaUri?.let { item.buildUpon().setUri(it).build() } ?: item
                },
            )
    }

    private companion object {
        const val TAG = "Hihu"
        const val MAX_RETRIES = 3
        const val FIRST_RETRY_MS = 2_000L
        /** How long after unplugging, plugging back in still carries the song on. */
        const val RESUME_WINDOW_MS = 30 * 60 * 1000L

        /** Failures the network may get over: a dropped or slow connection, or a refused URL. */
        val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )

        /** The outputs that count as headphones: Bluetooth, wired, and USB headsets or dongles. */
        val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            // A USB-C dongle for wired earphones often reports itself as a plain USB device.
            AudioDeviceInfo.TYPE_USB_DEVICE,
        )
    }
}
