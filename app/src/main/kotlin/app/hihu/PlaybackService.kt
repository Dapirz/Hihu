package app.hihu

import android.app.PendingIntent
import android.media.audiofx.Equalizer
import kotlinx.coroutines.flow.MutableStateFlow
import android.database.ContentObserver
import android.provider.Settings
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import app.hihu.music.LiveStreamEndedException
import app.hihu.music.LiveStreamException
import app.hihu.music.LiveStreams
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.common.PlaybackParameters
import android.os.Bundle
import app.hihu.state.EXTRA_LIVE
import app.hihu.state.toSong
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.pow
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
        val app = application as HihuApplication
        // Followed for as long as the service runs; the player reads it as it plays.
        skipping = app.scope.launch {
            app.state.preferences.skipSilence.collect { player.skipSilenceEnabled = it }
        }
        tuning = app.scope.launch {
            // A broadcast plays as it happens, at its own pace; the setting holds for the next song.
            combine(
                app.state.preferences.speed,
                app.state.preferences.semitones,
                app.state.playback.state.map { it.live }.distinctUntilChanged(),
                app.state.preferences.equalizerOn,
                ::Tuning,
            ).collect { (wantedSpeed, wantedSemitones, live, equalized) ->
                val speed = when (live) {
                    true -> 1f
                    false -> wantedSpeed
                }
                val semitones = when (live) {
                    true -> 0
                    false -> wantedSemitones
                }
                val pitch = 2.0.pow(semitones / SEMITONES_PER_OCTAVE).toFloat()
                // The audio DSP plays at the recorded speed and pitch only, so a changed one plays on
                // the CPU: offload goes off before the change reaches the sink, and on again after.
                // Nor does it run the equalizer, which needs the music decoded on the CPU.
                val offload = speed == 1f && semitones == 0 && !equalized
                if (!offload) setOffload(player, false)
                player.playbackParameters = PlaybackParameters(speed, pitch)
                if (offload) setOffload(player, true)
            }
        }
        followEqualizer(player)
        // The sleep timer's "end of the song": the player stops there by itself, then the timer is spent.
        sleeping = app.scope.launch {
            app.state.sleepTimer.atEndOfSong.collect { player.pauseAtEndOfMediaItems = it }
        }
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    app.state.sleepTimer.ended()
                }
            }
        })
        // The heart shows filled for a song in Favorites, and follows it changing anywhere.
        hearts = app.scope.launch { app.state.favorites.ids.collect { showHeart() } }
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = showHeart()
        })
        connectivity.registerDefaultNetworkCallback(network)
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setCallback(Callback(application as HihuApplication))
            .build()
        audio.registerAudioDeviceCallback(headphones, null)
        contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volume)
        showHeart()
    }

    private var skipping: Job? = null
    private var sleeping: Job? = null
    private var equalizing: Job? = null
    private var equalizer: Equalizer? = null
    private var equalizerSession = 0

    /** The speed, pitch, whether a broadcast plays and whether the equalizer is on, as the player is tuned. */
    private data class Tuning(val speed: Float, val semitones: Int, val live: Boolean, val equalized: Boolean)

    /**
     * Runs the phone's equalizer on the player's audio session while the setting is on, and lets go
     * of it while off, so it costs nothing then.
     */
    private fun followEqualizer(player: ExoPlayer) {
        val app = application as HihuApplication
        val effects = app.state.soundEffects
        val session = MutableStateFlow(player.audioSessionId)
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                session.value = audioSessionId
            }
        })
        equalizing = app.scope.launch {
            combine(effects.on, effects.preset, effects.customLevels, session) { on, preset, custom, id ->
                EqualizerWish(on, preset, custom, id)
            }.collect { wish ->
                val info = effects.info.value
                if (!wish.on || info == null) {
                    equalizer?.release()
                    equalizer = null
                    return@collect
                }
                runCatching {
                    val eq = equalizer?.takeIf { wish.session == equalizerSession } ?: run {
                        equalizer?.release()
                        equalizerSession = wish.session
                        Equalizer(0, wish.session).also { equalizer = it }
                    }
                    effects.levels(info, wish.preset, wish.custom).forEachIndexed { band, level ->
                        eq.setBandLevel(band.toShort(), level.toShort())
                    }
                    eq.enabled = true
                }.onFailure { Log.w(TAG, "playback: cannot run the equalizer", it) }
            }
        }
    }

    private data class EqualizerWish(val on: Boolean, val preset: Int, val custom: List<Int>, val session: Int)

    private var tuning: Job? = null
    private var hearts: Job? = null

    /**
     * Puts the heart on the notification and the phone's media controls, filled when the song
     * playing is in Favorites. Tapping it is [HEART], handled by [Callback.onCustomCommand].
     */
    @OptIn(UnstableApi::class)
    private fun showHeart() {
        val session = session ?: return
        val id = session.player.currentMediaItem?.mediaId
        val liked = id != null && id in (application as HihuApplication).state.favorites.ids.value
        val button = CommandButton.Builder(
            when (liked) {
                true -> CommandButton.ICON_HEART_FILLED
                false -> CommandButton.ICON_HEART_UNFILLED
            },
        )
            .setDisplayName(
                getString(
                    when (liked) {
                        true -> app.hihu.views.R.string.favorite_remove
                        false -> app.hihu.views.R.string.favorite_add
                    },
                ),
            )
            .setSessionCommand(HEART)
            .build()
        session.setMediaButtonPreferences(listOf(button))
    }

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
            if (liveEnded(player, error)) return
            // A file gone from the phone will not come back by trying again: the next song plays.
            if (error.errorCode in MISSING_ERRORS) {
                Log.w(TAG, "playback: a file cannot be opened (${error.errorCodeName}), playing the next")
                giveUp(player)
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
                giveUp(player)
                return
            }
            val wait = FIRST_RETRY_MS shl retries
            retries++
            Log.w(TAG, "playback: stream failed (${error.errorCodeName}), trying again in $wait ms")
            main.postDelayed({ retry(player, id) }, wait)
        }
    }

    /**
     * Leaves a song that will not play: the next one plays, or, at the end of the queue, the
     * player pauses, so the notification can be dismissed and closing Hihu stops the service.
     */
    private fun giveUp(player: Player) {
        when (player.hasNextMediaItem()) {
            true -> {
                player.seekToNextMediaItem()
                player.prepare()
            }
            false -> player.pause()
        }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = retryWaiting()

        // The same network can reach the internet only later: a Wi-Fi sign-in page passed, or a
        // router back online. That comes as a change, with no new network.
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) retryWaiting()
        }
    }

    /** Opens the song that waited for the network again, once. */
    private fun retryWaiting() {
        main.post {
            if (!online()) return@post
            val id = waitingFor ?: return@post
            waitingFor = null
            session?.player?.let { retry(it, id) }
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
        // Marked in its metadata too, so the queue shows it as live, not only the player.
        val extras = Bundle(item.mediaMetadata.extras ?: Bundle.EMPTY).apply { putBoolean(EXTRA_LIVE, true) }
        val live = item.buildUpon()
            .setUri(LiveStreams.uriOf(uri))
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build())
            .build()
        player.replaceMediaItem(player.currentMediaItemIndex, live)
        player.prepare()
        return true
    }

    /**
     * Opens a broadcast that has ended as the recording it leaves, under the song's own URI, when
     * [error] says so; whether it did. Asked again as live, it would only fail the same way.
     */
    private fun liveEnded(player: Player, error: PlaybackException): Boolean {
        if (generateSequence<Throwable>(error) { it.cause }.none { it is LiveStreamEndedException }) return false
        val item = player.currentMediaItem ?: return false
        val uri = item.localConfiguration?.uri?.toString() ?: return false
        Log.i(TAG, "playback: the live broadcast has ended, playing its recording")
        val extras = Bundle(item.mediaMetadata.extras ?: Bundle.EMPTY).apply { putBoolean(EXTRA_LIVE, false) }
        val plain = item.buildUpon()
            .setUri(LiveStreams.plain(uri))
            .setMimeType(null)
            .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build())
            .build()
        player.replaceMediaItem(player.currentMediaItemIndex, plain)
        player.prepare()
        return true
    }

    /** Opens the failed song [id] again where it stopped, if it is still the one playing and still failed. */
    private fun retry(player: Player, id: String?) {
        if (player.playerError == null || player.currentMediaItem?.mediaId != id) return
        player.prepare()
    }

    /**
     * Whether the network in use reaches the internet, as Android has checked: a Wi-Fi with no
     * internet behind it, or one that wants a sign-in, is joined but not online.
     */
    private fun online(): Boolean {
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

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
                    if (SystemClock.elapsedRealtime() - since > RESUME_WINDOW_MS) {
                        mutedAt = null
                        return
                    }
                    // Kept while sound still plays, like Hihu's own just after pausing, so a later step still plays on.
                    if (player.playWhenReady || audio.isMusicActive) return
                    mutedAt = null
                    Log.i(TAG, "playback: media volume is up again, playing on")
                    player.play()
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Lets [player] hand decoding to the audio DSP, or not; a no-op when it already does as asked. */
    private fun setOffload(player: Player, on: Boolean) {
        val mode = when (on) {
            true -> AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
            false -> AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        }
        if (player.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode == mode) return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setAudioOffloadPreferences(
                AudioOffloadPreferences.Builder().setAudioOffloadMode(mode).setIsGaplessSupportRequired(true).build(),
            )
            .build()
    }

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
        sleeping?.cancel()
        equalizing?.cancel()
        runCatching { equalizer?.release() }
        equalizer = null
        tuning?.cancel()
        hearts?.cancel()
        runCatching { connectivity.unregisterNetworkCallback(network) }
        // Nothing here may stop the player below from being released.
        runCatching { audio.unregisterAudioDeviceCallback(headphones) }
        runCatching { contentResolver.unregisterContentObserver(volume) }
        runCatching { normalizer.detach() }
        // Where playback is, for the next start; a process ended without a pause has no other save.
        runCatching { (application as HihuApplication).state.playback.flush() }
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
        /**
         * Every controller may tap the heart: the notification, the phone's media controls, a watch.
         * Only trusted ones, like the system's, may also change the queue, speed and modes; another
         * app connecting gets the read-only commands, as without this override.
         */
        @OptIn(UnstableApi::class)
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val commands = when (controller.isTrusted) {
                true -> MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                false -> MediaSession.ConnectionResult.DEFAULT_UNTRUSTED_SESSION_COMMANDS
            }
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(commands.buildUpon().add(HEART).build())
                .build()
        }

        /** The heart: the song playing goes into Favorites, or out if it was there. */
        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction != HEART_ACTION) return super.onCustomCommand(session, controller, customCommand, args)
            session.player.currentMediaItem?.let { app.state.favorites.toggle(toSong(it)) }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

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
        const val HEART_ACTION = "app.hihu.HEART"
        val HEART = SessionCommand(HEART_ACTION, Bundle.EMPTY)
        const val SEMITONES_PER_OCTAVE = 12.0
        const val MAX_RETRIES = 3
        const val FIRST_RETRY_MS = 2_000L
        /** How long after unplugging, plugging back in still carries the song on. */
        const val RESUME_WINDOW_MS = 30 * 60 * 1000L

        /** Failures of a file that is not there any more, which trying again will not mend. */
        val MISSING_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        )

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
