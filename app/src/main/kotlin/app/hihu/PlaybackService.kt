package app.hihu

import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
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
import androidx.media3.common.ForwardingPlayer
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

    private val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    // Downloaded songs come from the cache with no network; the rest stream.
    private val sources by lazy { DefaultMediaSourceFactory((application as HihuApplication).offline.playerSource) }

    /** The player the session holds: the song shown everywhere, and the one controllers drive. */
    private lateinit var active: ExoPlayer

    /** The other player, which takes the next song over in a crossfade; only while crossfade is on. */
    private var standby: ExoPlayer? = null

    /** Both players as they are now, for what every player must follow. */
    private fun players(): List<ExoPlayer> = listOfNotNull(active, standby)

    /**
     * Builds a player as Hihu plays music. Only the [main] one holds the audio focus and pauses
     * for unplugging; the other gets both when it takes over. Listeners that follow the song
     * shown are added to each, and pass events on only while it is [active].
     */
    @OptIn(UnstableApi::class)
    private fun buildPlayer(main: Boolean): ExoPlayer {
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(sources)
            .setAudioAttributes(attributes, main)
            .setHandleAudioBecomingNoisy(main)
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
        // A streamed song also holds a Wi-Fi lock, so Wi-Fi does not doze off under it with the
        // screen off; a downloaded or local song needs no network and leaves Wi-Fi alone.
        player.addListener(object : Player.Listener {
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
        following.forEach { player.addListener(ActiveOnly(player, it)) }
        return player
    }

    /** Passes [inner]'s events on only while [player] is the one the session holds. */
    private inner class ActiveOnly(private val player: Player, private val inner: Player.Listener) : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (player === active) inner.onPlayWhenReadyChanged(playWhenReady, reason)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (player === active) inner.onMediaItemTransition(mediaItem, reason)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (player === active) inner.onPlayerError(error)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (player === active) inner.onAudioSessionIdChanged(audioSessionId)
        }
    }

    /** The listeners that follow the song shown, on whichever player is [active]. */
    private val following = mutableListOf<Player.Listener>()

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Playing started from the notification, a headset or Bluetooth while the app was closed:
        // state.Playback binds again, so the radio and the history follow it.
        following += object : Player.Listener {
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
        }
        following += retrying
        val app = application as HihuApplication
        following += object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    app.state.sleepTimer.ended()
                }
            }
        }
        following += object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = showHeart()
        }
        following += object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                // Both players share one sound session, so the equalizer on it holds for both.
                standby?.setAudioSessionId(audioSessionId)
                audioSession.value = audioSessionId
            }
        }
        val player = buildPlayer(main = true)
        active = player
        audioSession.value = player.audioSessionId
        // A service before this one may have ended part way through a fade.
        normalizer.resetFades()
        normalizer.attach(player)
        // Followed for as long as the service runs; the player reads it as it plays.
        skipping = app.scope.launch {
            app.state.preferences.skipSilence.collect { on -> players().forEach { it.skipSilenceEnabled = on } }
        }
        tuning = app.scope.launch {
            // A broadcast plays as it happens, at its own pace; the setting holds for the next song.
            combine(
                app.state.preferences.speed,
                app.state.preferences.semitones,
                app.state.playback.state.map { it.live }.distinctUntilChanged(),
                app.state.soundEffects.on,
                app.state.preferences.crossfadeSeconds.map { it > 0 }.distinctUntilChanged(),
                ::Tuning,
            ).collect { (wantedSpeed, wantedSemitones, live, equalized, crossfading) ->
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
                // Nor does it run the equalizer, which needs the music decoded on the CPU, nor mix
                // two songs for a crossfade.
                val offload = speed == 1f && semitones == 0 && !equalized && !crossfading
                players().forEach { player ->
                    if (!offload) setOffload(player, false)
                    player.playbackParameters = PlaybackParameters(speed, pitch)
                    if (offload) setOffload(player, true)
                }
            }
        }
        followEqualizer()
        // The sleep timer's "end of the song": the player stops there by itself, then the timer is spent.
        sleeping = app.scope.launch {
            app.state.sleepTimer.atEndOfSong.collect { active.pauseAtEndOfMediaItems = it }
        }
        fading = app.scope.launch { fadeForSleep() }
        val crossfade = Crossfade(
            players = decks,
            normalizer = normalizer,
            seconds = app.state.preferences.crossfadeSeconds,
            sleepTimer = app.state.sleepTimer,
            resumeAt = app.state.playback::resumePosition,
        )
        crossfading = app.scope.launch { crossfade.run() }
        // The heart shows filled for a song in Favorites, and follows it changing anywhere.
        hearts = app.scope.launch { app.state.favorites.ids.collect { showHeart() } }
        connectivity.registerDefaultNetworkCallback(network)
        session = MediaSession.Builder(this, Softened(player))
            .setSessionActivity(open)
            .setCallback(Callback(application as HihuApplication))
            .build()
        audio.registerAudioDeviceCallback(headphones, null)
        contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volume)
        showHeart()
    }

    private var skipping: Job? = null

    /** What a crossfade needs of the service: the player playing, the other one, and handing over. */
    private val decks = object : Crossfade.Players {
        override val active: ExoPlayer get() = this@PlaybackService.active

        @OptIn(UnstableApi::class)
        override fun standby(): ExoPlayer = standby ?: buildPlayer(main = false).also { player ->
            // One sound session for both, so the equalizer on it holds whichever plays.
            player.setAudioSessionId(active.audioSessionId)
            player.playbackParameters = active.playbackParameters
            player.skipSilenceEnabled = active.skipSilenceEnabled
            player.trackSelectionParameters = active.trackSelectionParameters
            standby = player
        }

        override fun releaseStandby() {
            standby?.release()
            standby = null
        }

        @OptIn(UnstableApi::class)
        override fun takeOver(next: ExoPlayer) {
            val old = active
            if (next === old || next !== standby) return
            // The focus moves before the new one plays, or the old one would take its loss as a call.
            old.setAudioAttributes(attributes, false)
            old.setHandleAudioBecomingNoisy(false)
            old.pauseAtEndOfMediaItems = false
            next.setAudioAttributes(attributes, true)
            next.setHandleAudioBecomingNoisy(true)
            next.pauseAtEndOfMediaItems = (application as HihuApplication).state.sleepTimer.atEndOfSong.value
            normalizer.detach()
            this@PlaybackService.active = next
            standby = old
            normalizer.attach(next)
            session?.setPlayer(Softened(next))
            showHeart()
        }
    }

    /**
     * The player as the session hands it to controllers: the app, the notification, a headset or a
     * watch. Their pause turns the music down over [PAUSE_FADE_MS] before it stops, and their play
     * brings it up as long, so neither cuts in. A pause the player makes itself (unplugging, a call)
     * stays at once.
     */
    @OptIn(UnstableApi::class)
    private inner class Softened(private val inner: ExoPlayer) : ForwardingPlayer(inner) {
        override fun play() = soften(true)

        override fun pause() = soften(false)

        override fun setPlayWhenReady(playWhenReady: Boolean) = soften(playWhenReady)

        private fun soften(play: Boolean) {
            pauseRamp?.cancel()
            val scope = (application as HihuApplication).scope
            when (play) {
                true -> {
                    if (!inner.playWhenReady) normalizer.setFade(Normalizer.Fade.Pause, 0f)
                    inner.play()
                    pauseRamp = scope.launch { rampPause(to = 1f) }
                }
                false -> {
                    if (!inner.isPlaying) {
                        inner.pause()
                        normalizer.setFade(Normalizer.Fade.Pause, 1f)
                        return
                    }
                    pauseRamp = scope.launch {
                        rampPause(to = 0f)
                        // The player playing now: a crossfade may have handed the song over meanwhile.
                        active.pause()
                        normalizer.setFade(Normalizer.Fade.Pause, 1f)
                    }
                }
            }
        }
    }

    /**
     * The pause or play [Softened] is turning the volume for, kept by the service rather than by
     * each wrapper, so one that a crossfade hands over part way still ends on the player playing.
     */
    private var pauseRamp: Job? = null

    /** Moves the pause fade from where it is to [to] over the part of [PAUSE_FADE_MS] left. */
    private suspend fun rampPause(to: Float) {
        val from = normalizer.fade(Normalizer.Fade.Pause)
        val steps = (kotlin.math.abs(to - from) * PAUSE_FADE_MS / PAUSE_STEP_MS).toInt()
        for (step in 1..steps) {
            delay(PAUSE_STEP_MS)
            normalizer.setFade(Normalizer.Fade.Pause, from + (to - from) * step / steps)
        }
        normalizer.setFade(Normalizer.Fade.Pause, to)
    }

    private var sleeping: Job? = null
    private var fading: Job? = null
    private var crossfading: Job? = null

    /**
     * Fades the music out before the sleep timer pauses it: over the last [SLEEP_FADE_MS] of a
     * timed one, or the last [SONG_FADE_MS] of the song for "end of the song" or of the chapter for
     * "end of the chapter", which it also pauses at, since the player cannot. Spent, the volume
     * stays down until the player has paused, then comes back for the next time it plays; a timer
     * turned off part way brings it back at once.
     */
    private suspend fun fadeForSleep() {
        val timer = (application as HihuApplication).state.sleepTimer
        // When the timed sleep timer last set would run out; passed, it ran out rather than being turned off.
        var lastEndsAt: Long? = null
        combine(timer.endsAt, timer.atEndOfSong, timer.atChapterEnd) { endsAt, atEnd, chapter -> Triple(endsAt, atEnd, chapter) }.collectLatest { (endsAt, atEnd, chapter) ->
            val ranOut = lastEndsAt?.let { SystemClock.elapsedRealtime() >= it } == true
            lastEndsAt = endsAt
            if (chapter != null) {
                while (true) {
                    // Another song playing first lets the stop go; that chapter is not reached.
                    if (active.currentMediaItem?.mediaId != chapter.songId) {
                        applyFade(1f)
                        timer.cancel()
                        return@collectLatest
                    }
                    // Moved well past the stop by hand, the listener has gone on; it is let go too.
                    if (active.currentPosition - chapter.positionMs > CHAPTER_PASSED_MS) {
                        applyFade(1f)
                        timer.cancel()
                        return@collectLatest
                    }
                    val left = ((chapter.positionMs - active.currentPosition) / active.playbackParameters.speed).toLong()
                    if (left <= 0) {
                        active.pause()
                        timer.ended()
                        return@collectLatest
                    }
                    applyFade((left.toFloat() / SONG_FADE_MS).coerceIn(0f, 1f))
                    delay(FADE_STEP_MS)
                }
            }
            when (endsAt == null && !atEnd) {
                true -> {
                    // Ran out: the music stays down until the pause that follows has come. "End of
                    // the song" pauses before it is spent, and a timer turned off comes back at once.
                    if (ranOut) {
                        var waited = 0L
                        while (active.playWhenReady && waited < PAUSE_WAIT_MS) {
                            delay(FADE_STEP_MS)
                            waited += FADE_STEP_MS
                        }
                    }
                    applyFade(1f)
                }
                false -> while (true) {
                    val left = when (endsAt) {
                        null -> active.duration.takeIf { it != C.TIME_UNSET }?.let { it - active.currentPosition }
                        else -> endsAt - SystemClock.elapsedRealtime()
                    }
                    val span = if (endsAt == null) SONG_FADE_MS else SLEEP_FADE_MS
                    applyFade(left?.let { (it.toFloat() / span).coerceIn(0f, 1f) } ?: 1f)
                    delay(FADE_STEP_MS)
                }
            }
        }
    }

    private var lastFade = 1f

    private fun applyFade(value: Float) {
        if (value == lastFade) return
        lastFade = value
        normalizer.setFade(Normalizer.Fade.Sleep, value)
    }
    private var equalizing: Job? = null
    private var equalizer: Equalizer? = null
    private var equalizerSession = 0

    /** The sound session both players play into, which the equalizer runs on. */
    private val audioSession = MutableStateFlow(0)

    /**
     * The speed, pitch, whether a broadcast plays, whether the equalizer is on and whether songs
     * crossfade, as the player is tuned.
     */
    private data class Tuning(
        val speed: Float,
        val semitones: Int,
        val live: Boolean,
        val equalized: Boolean,
        val crossfading: Boolean,
    )

    /**
     * Runs the phone's equalizer on the player's audio session while the setting is on, and lets go
     * of it while off, so it costs nothing then.
     */
    private fun followEqualizer() {
        val app = application as HihuApplication
        val effects = app.state.soundEffects
        val session = audioSession
        equalizing = app.scope.launch {
            // The phone's equalizer may be read after the service starts, as when a headset button
            // starts it; it is followed too, so the equalizer still comes on then.
            combine(effects.on, effects.preset, effects.customLevels, session, effects.info) { on, preset, custom, id, info ->
                EqualizerWish(on, preset, custom, id) to info
            }.collect { (wish, info) ->
                if (!wish.on || info == null) {
                    equalizer?.release()
                    equalizer = null
                    return@collect
                }
                runCatching {
                    val eq = equalizer?.takeIf { wish.session == equalizerSession } ?: run {
                        equalizer?.release()
                        // Let go before the new one is made, so one that cannot be made is tried again.
                        equalizer = null
                        Equalizer(0, wish.session).also {
                            equalizer = it
                            equalizerSession = wish.session
                        }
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
            // At once, not through Softened's fade, and the session let go of here and now: the
            // system ends the process soon after, and a session it ends for us leaves a stale
            // player card in the media panel instead of "Play last song".
            pauseRamp?.cancel()
            normalizer.setFade(Normalizer.Fade.Pause, 1f)
            players().forEach { it.pause() }
            (application as HihuApplication).state.playback.flush()
            session?.release()
            session = null
            stopSelf()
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
        fading?.cancel()
        crossfading?.cancel()
        pauseRamp?.cancel()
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
        session?.release()
        runCatching { standby?.release() }
        standby = null
        active.release()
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

        /** How long the music fades out before a timed sleep pauses it. */
        const val SLEEP_FADE_MS = 30_000f

        /** How long the end of a song fades out when the sleep timer stops there. */
        const val SONG_FADE_MS = 10_000f

        /** How often the fade steps down. */
        const val FADE_STEP_MS = 250L
        /** How far past a chapter's end a seek must land for its sleep stop to be let go. */
        const val CHAPTER_PASSED_MS = 2_000L


        /** How long a spent fade waits for the pause before the volume comes back anyway. */
        const val PAUSE_WAIT_MS = 3_000L
        // How long a pause or a play from a controller takes to turn the music down or up.
        const val PAUSE_FADE_MS = 300f
        const val PAUSE_STEP_MS = 15L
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
