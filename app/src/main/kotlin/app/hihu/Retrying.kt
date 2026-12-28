package app.hihu

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import app.hihu.state.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.session.MediaSession
import app.hihu.music.LiveStreamEndedException
import app.hihu.music.LiveStreamException
import app.hihu.music.LiveStreams
import app.hihu.music.StreamsRefusedException
import app.hihu.state.EXTRA_LIVE
import app.hihu.state.EXTRA_TROUBLE
import app.hihu.state.Trouble
import app.hihu.state.TroubleLog

/**
 * Looks after a song that will not load. A stream that fails on the network is tried again a few
 * times with a growing wait, or once the phone is online again if it is offline. One song that
 * keeps failing gives way to the next; when that one fails too, with nothing played in between,
 * it is not the song, so the player stays on it, waits longer between tries and at last pauses.
 * A [StreamsRefusedException] is not the song's fault from the start: it is stayed on at once, as
 * the next song would fare no better. Such a refusal often passes on the next try, so those begin
 * soon and grow to minutes apart.
 *
 * A song whose data is damaged or cannot be decoded is fetched anew and tried twice more, then
 * passed over; a file gone from the phone is passed over at once. Songs are not passed over
 * without end. Any other failure, like one of the audio output, is not the song's: it is stayed
 * on for a few tries, then the player pauses.
 *
 * While a try waits, the phone is kept awake, as ExoPlayer lets go of its own wake lock on an
 * error. Controllers are told what goes on through the session extras ([EXTRA_TROUBLE]), and each
 * failure is noted in [record] for a bug report.
 *
 * Follows the player the session holds, and drives it through [session]. Main thread only.
 */
internal class Retrying(
    context: Context,
    private val session: () -> MediaSession?,
    private val record: TroubleLog,
    /**
     * Has the song with this URI read from its source again at its next open, whatever was kept of
     * it; false when it has no source to be fetched from.
     */
    private val fetchAnew: (uri: String) -> Boolean,
) : Player.Listener {
    private val main = Handler(Looper.getMainLooper())
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_TAG).apply { setReferenceCounted(false) }

    /** What controllers were last told. */
    private var trouble = Trouble.None

    /** The one try waiting for its time, or null. */
    private var pending: Runnable? = null

    /** The song whose failed stream waits for the phone to be online again, or null. */
    private var waitingFor: String? = null

    /** The song [turns] and [tries] count for. */
    private var songId: String? = null

    /** How many waits this song has used up. A try made ahead of its time gives its wait back. */
    private var turns = 0

    /** The same for the waits after a refusal, counted apart, as they have a list of their own. */
    private var refusals = 0

    /** The tries this song has had for damaged data, and for a failure that is not the song's. */
    private var damaged = 0
    private var faults = 0

    /** Which count of waits the one in [pending], or the last one, was taken from. */
    private var waitsOn = Wait.Stream

    /** How many songs were passed over, as damaged or gone, since one last played. */
    private var passed = 0

    /**
     * Run once a song has played for a moment, which starts [damaged], [faults] and [passed] afresh.
     * Not at once: an audio output about to fail counts as playing for an instant, every try.
     */
    private val settled = Runnable {
        damaged = 0
        faults = 0
        passed = 0
    }

    /** How many times this song has failed, and how many failures there were since something played. */
    private var tries = 0
    private var failures = 0

    /** Whether a song was left for the next one and nothing has played since. */
    private var skipped = false

    /** Whether the next one failed too, so it is stayed on, with longer waits. */
    private var staying = false

    /** The song this class itself is moving to or opening again, whose transition is not the user's. */
    private var ownMove: String? = null

    /** The network last seen reaching the internet, so only a change to that tries at once. */
    private var onlineNetwork: Network? = null

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = networkBack(fresh = false)

        // The same network can reach the internet only later: a Wi-Fi sign-in page passed, or a
        // router back online. That comes as a change, with no new network. Changes of signal come
        // the same way, so only a network newly reaching the internet cuts a wait short.
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val fresh = validated && network != onlineNetwork
            when {
                validated -> onlineNetwork = network
                network == onlineNetwork -> onlineNetwork = null
            }
            if (validated) networkBack(fresh)
        }

        override fun onLost(network: Network) {
            if (network == onlineNetwork) onlineNetwork = null
        }
    }

    init {
        connectivity.registerDefaultNetworkCallback(network, main)
    }

    /** Lets go of the wait, the wake lock and the network; for the service ending. */
    fun release() {
        drop()
        main.removeCallbacks(settled)
        runCatching { connectivity.unregisterNetworkCallback(network) }
    }

    /** A controller set another queue: whatever failed before is of no concern to it. */
    fun newQueue() {
        drop()
        forget()
        newSong(null)
        failures = 0
        passed = 0
        ownMove = null
        tell(Trouble.None)
    }

    // Another song, picked or come next: what waited to be tried again is moot, and a song that
    // failed before gets its full share of tries when it comes round again.
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val id = mediaItem?.mediaId
        val own = id != null && id == ownMove
        ownMove = null
        if (own) return
        if (id == songId && reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) return
        val troubled = trouble == Trouble.Retrying || trouble == Trouble.Waiting || trouble == Trouble.Refused
        drop()
        newSong(id)
        // Picked by hand, it is owed the same chances as the first song was.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
            skipped = false
            failures = 0
            passed = 0
        }
        tell(Trouble.None)
        val player = session()?.player ?: return
        // Moved on while a try waited, by a button that only moves: the new song is tried at once.
        if (troubled && player.playWhenReady && player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) {
            player.prepare()
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        val player = session()?.player ?: return
        if (!playWhenReady) {
            // Paused, by anyone: no more tries and no wake lock. Played again, it starts afresh.
            drop()
            forget()
            damaged = 0
            faults = 0
            if (!gaveUp()) tell(Trouble.None)
            return
        }
        if (gaveUp()) {
            passed = 0
            tell(Trouble.None)
        }
        // Played again by something that only says play, like a notification after giving up.
        if (pending == null && waitingFor == null && player.playbackState == Player.STATE_IDLE && player.playerError != null) {
            player.prepare()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState != Player.STATE_BUFFERING && playbackState != Player.STATE_READY) return
        // Opened by someone else while a try waited, like a tap on play: it does not use up a turn,
        // so taps do not hurry the song out.
        if (pending != null) giveBackWait()
        drop()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        main.removeCallbacks(settled)
        if (!isPlaying) return
        main.postDelayed(settled, SETTLED_MS)
        if (failures > 0) note("playing again after $failures failed tries")
        drop()
        forget()
        failures = 0
        ownMove = null
        tell(Trouble.None)
    }

    override fun onPlayerError(error: PlaybackException) {
        val player = session()?.player ?: return
        if (openAsLive(player, error)) return
        // Paused long enough on a broadcast, what was kept of it is gone: join it where it is now.
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            Log.i(TAG, "playback: fell behind the live broadcast, joining it again")
            player.seekToDefaultPosition()
            player.prepare()
            return
        }
        if (liveEnded(player, error)) return
        drop()
        val id = player.currentMediaItem?.mediaId
        if (id != songId) newSong(id)
        tries++
        failures++
        val attempt = when (tries) {
            1 -> "first try"
            else -> "retry ${tries - 1}"
        }
        note("$attempt failed: ${describe(error)}", player)
        val code = error.errorCode
        when (code) {
            in MISSING_ERRORS -> onMissing(player, error)
            in DAMAGED_ERRORS -> onDamaged(player, id, error)
            in NETWORK_ERRORS -> onNetworkFailure(player, id, error)
            else -> onFault(player, id, error)
        }
    }

    /** A file gone from the phone will not come back by trying again: the next song plays. */
    private fun onMissing(player: Player, error: PlaybackException) {
        Log.w(TAG, "playback: a file cannot be opened (${error.errorCodeName})")
        // As many as the queue holds, and none played: with repeat on, it would go round for ever.
        passOver(player, limit = player.mediaItemCount, why = "passed over, the file cannot be opened")
    }

    /**
     * The song's data is wrong, or cannot be decoded: a copy kept of it may be at fault, so it is
     * fetched anew and tried again, and when that does not help either, passed over.
     */
    private fun onDamaged(player: Player, id: String?, error: PlaybackException) {
        // Asked even while paused, so playing it later reads it anew.
        val anew = player.currentMediaItem?.localConfiguration?.uri?.toString()?.let(fetchAnew) == true
        if (anew) note("fetching the song anew", player)
        if (!player.playWhenReady) {
            tell(Trouble.None)
            return
        }
        if (anew && damaged < DAMAGED_TRIES) {
            tryLater(SHORT_WAITS[damaged++], id, error, Wait.Damaged)
            return
        }
        Log.w(TAG, "playback: a song cannot be played (${error.errorCodeName})")
        passOver(player, limit = MOST_DAMAGED_PASSED, why = "passed over, the song is damaged")
    }

    /**
     * A failure of the phone or the player rather than the song, like the audio output's: the song
     * is tried a few times more, and then the player pauses. The next song would fare no better.
     */
    private fun onFault(player: Player, id: String?, error: PlaybackException) {
        if (!player.playWhenReady) {
            tell(Trouble.None)
            return
        }
        if (faults < SHORT_WAITS.size) {
            tryLater(SHORT_WAITS[faults++], id, error, Wait.Fault)
            return
        }
        Log.w(TAG, "playback: playing keeps failing (${error.errorCodeName}), pausing")
        stop(player)
    }

    /** A stream that failed on the network: tried again, waited for, or at last given up. */
    private fun onNetworkFailure(player: Player, id: String?, error: PlaybackException) {
        // Nobody is waiting for it: left as it is.
        if (!player.playWhenReady) {
            tell(Trouble.None)
            return
        }
        if (!online()) {
            Log.w(TAG, "playback: offline, waiting for the network to try again")
            note("waiting for the network", player)
            waitingFor = id
            tell(Trouble.Waiting)
            return
        }
        if (generateSequence<Throwable>(error) { it.cause }.any { it is StreamsRefusedException }) {
            waitOutRefusal(player, id, error)
            return
        }
        val waits = when (staying) {
            true -> LONG_WAITS
            false -> SHORT_WAITS
        }
        if (turns < waits.size) {
            tryLater(waits[turns++], id, error, Wait.Stream)
            return
        }
        if (staying) {
            Log.w(TAG, "playback: songs keep failing (${error.errorCodeName}), pausing")
            stop(player)
            return
        }
        turns = 0
        val next = player.nextMediaItemIndex
        val another = player.hasNextMediaItem() && next != player.currentMediaItemIndex
        if (!skipped && another) {
            Log.w(TAG, "playback: a song kept failing (${error.errorCodeName}), playing the next")
            note("skipped to the next song", player)
            skipped = true
            moveOn(player, next, Trouble.Retrying)
            return
        }
        // The next one failed as well, or there is none to go to.
        staying = true
        note("staying on this song", player)
        tryLater(LONG_WAITS[turns++], id, error, Wait.Stream)
    }

    /**
     * Leaves a song that will not play for the next one. Once [limit] songs were left in a row
     * with nothing played, or with no other song to go to, the player pauses instead.
     */
    private fun passOver(player: Player, limit: Int, why: String) {
        val next = player.nextMediaItemIndex
        val another = player.hasNextMediaItem() && next != player.currentMediaItemIndex
        if (!another || passed >= limit) {
            stop(player)
            return
        }
        passed++
        note(why, player)
        moveOn(player, next, Trouble.None)
    }

    /** Opens the song at [next], which counts as this class's own move, telling controllers [now]. */
    private fun moveOn(player: Player, next: Int, now: Trouble) {
        val id = player.getMediaItemAt(next).mediaId
        newSong(id)
        ownMove = id
        tell(now)
        player.seekToNextMediaItem()
        player.prepare()
    }

    /**
     * Gives up and pauses, saying so, so the notification can be dismissed and closing Hihu stops
     * the service.
     */
    private fun stop(player: Player) {
        note("gave up and paused", player)
        // Told first, so the pause that follows is known to be this one.
        tell(Trouble.Stopped)
        player.pause()
    }

    /** Starts the counts that are kept per song, for [id]. */
    private fun newSong(id: String?) {
        songId = id
        turns = 0
        refusals = 0
        tries = 0
        damaged = 0
        faults = 0
        staying = false
    }

    /**
     * YouTube turns this network away, so the next song would likely fail as this one did: the
     * song is stayed on, tried a few times, further apart each time, and at last the player pauses.
     */
    private fun waitOutRefusal(player: Player, id: String?, error: PlaybackException) {
        if (refusals < REFUSED_WAITS.size) {
            tryLater(REFUSED_WAITS[refusals++], id, error, Wait.Refusal)
            return
        }
        Log.w(TAG, "playback: still refused, pausing")
        note("still refused, gave up and paused", player)
        // Told first, so the pause that follows is known to be this one.
        tell(Trouble.RefusedStopped)
        player.pause()
    }

    /** Whether tries were given up and controllers were told so, which a pause leaves standing. */
    private fun gaveUp() = trouble == Trouble.Stopped || trouble == Trouble.RefusedStopped

    /** Returns the wait a try made ahead of its time had used up. */
    private fun giveBackWait() {
        when (waitsOn) {
            Wait.Stream -> turns = (turns - 1).coerceAtLeast(0)
            Wait.Refusal -> refusals = (refusals - 1).coerceAtLeast(0)
            Wait.Damaged -> damaged = (damaged - 1).coerceAtLeast(0)
            Wait.Fault -> faults = (faults - 1).coerceAtLeast(0)
        }
    }

    /** Waits [wait], the phone kept awake, then opens the song [id] again. */
    private fun tryLater(wait: Long, id: String?, error: PlaybackException, kind: Wait) {
        val why = when (kind) {
            Wait.Stream -> "stream failed"
            Wait.Refusal -> "streams refused"
            Wait.Damaged -> "the song's data is damaged"
            Wait.Fault -> "playing failed"
        }
        Log.w(TAG, "playback: $why (${error.errorCodeName}), trying again in $wait ms")
        waitsOn = kind
        val refused = kind == Wait.Refusal
        if (refused) note("refused, waiting ${wait / 1000} s")
        val run = Runnable {
            pending = null
            session()?.player?.let { retry(it, id) }
            letSleep()
        }
        pending = run
        wake.acquire(wait + WAKE_MARGIN_MS)
        main.postDelayed(run, wait)
        // A first refusal often passes on the next try, so it is not yet worth telling apart.
        tell(
            when (refused && refusals > 1) {
                true -> Trouble.Refused
                false -> Trouble.Retrying
            },
        )
    }

    /** Opens the failed song [id] again where it stopped, if it is still the one playing, failed and wanted. */
    private fun retry(player: Player, id: String?) {
        if (!player.playWhenReady || player.playerError == null || player.currentMediaItem?.mediaId != id) return
        player.prepare()
    }

    /**
     * The network reaches the internet: a song that waited for it is opened again, and when the
     * network is [fresh], a try waiting for its time is made at once.
     */
    private fun networkBack(fresh: Boolean) {
        if (!online()) return
        waitingFor?.let { id ->
            waitingFor = null
            tell(Trouble.Retrying)
            session()?.player?.let { retry(it, id) }
            return
        }
        val run = pending ?: return
        if (!fresh) return
        main.removeCallbacks(run)
        giveBackWait()
        run.run()
    }

    /** Calls off what waits, on time or on the network. */
    private fun drop() {
        pending?.let(main::removeCallbacks)
        pending = null
        waitingFor = null
        letSleep()
    }

    /** Forgets how far the trouble had gone, so the next failure starts from the beginning. */
    private fun forget() {
        turns = 0
        refusals = 0
        tries = 0
        skipped = false
        staying = false
    }

    private fun letSleep() {
        if (wake.isHeld) wake.release()
    }

    /** Tells every controller what goes on, when that changed. */
    private fun tell(now: Trouble) {
        if (now == trouble) return
        trouble = now
        session()?.setSessionExtras(Bundle().apply { putString(EXTRA_TROUBLE, now.name) })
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
        ownMove = item.mediaId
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
        ownMove = item.mediaId
        player.replaceMediaItem(player.currentMediaItemIndex, plain)
        player.prepare()
        return true
    }

    /**
     * Whether the network in use reaches the internet, as Android has checked: a Wi-Fi with no
     * internet behind it, or one that wants a sign-in, is joined but not online.
     */
    private fun online(): Boolean {
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Notes [what] happened, with the network and the screen as they are, for a bug report. */
    private fun note(what: String, player: Player? = session()?.player) {
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        val kind = when {
            capabilities == null -> "no network"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
            else -> "other network"
        }
        val checked = when (online()) {
            true -> "validated"
            false -> "not validated"
        }
        val screen = when (power.isInteractive) {
            true -> "screen on"
            false -> "screen off"
        }
        // An error may name the song by its id, which the record leaves out.
        val item = player?.currentMediaItem
        val ids = listOfNotNull(item?.mediaId?.substringAfter(':'), item?.localConfiguration?.uri?.authority)
        record.add("$kind, $checked, $screen: $what", hide = ids)
    }

    /** [error]'s name and the chain of causes behind it, with the server's answer where there is one. */
    @OptIn(UnstableApi::class)
    private fun describe(error: PlaybackException): String {
        val causes = generateSequence(error.cause) { it.cause }.take(CAUSES).joinToString(" <- ") { cause ->
            val status = (cause as? HttpDataSource.InvalidResponseCodeException)?.let { " HTTP ${it.responseCode}" }.orEmpty()
            val message = cause.message?.let { ": " + it.take(MESSAGE_LENGTH) }.orEmpty()
            cause.javaClass.simpleName + status + message
        }
        return "${error.errorCodeName}; $causes"
    }

    /** What a wait follows, each with its own count of them. */
    private enum class Wait { Stream, Refusal, Damaged, Fault }

    private companion object {
        const val TAG = "Hihu"
        const val WAKE_TAG = "Hihu:retry"

        /** The waits before a song is tried again, and after that before the one stayed on. */
        val SHORT_WAITS = longArrayOf(2_000L, 4_000L, 8_000L)
        val LONG_WAITS = longArrayOf(15_000L, 15_000L, 30_000L, 30_000L, 60_000L, 60_000L, 60_000L)

        /** The waits while YouTube refuses the network, each try two requests to its player at most. */
        val REFUSED_WAITS = longArrayOf(5_000L, 10_000L, 20_000L, 40_000L, 60_000L, 120_000L)

        /** How often a damaged song is fetched anew and tried, and how many in a row are passed over. */
        const val DAMAGED_TRIES = 2
        const val MOST_DAMAGED_PASSED = 3

        /** How long a song has to play to count as playing again. */
        const val SETTLED_MS = 3_000L

        /** How much longer than the wait the phone may be kept awake, should the try never run. */
        const val WAKE_MARGIN_MS = 5_000L

        /** How much of the chain of causes, and of each message, goes into the record. */
        const val CAUSES = 6
        const val MESSAGE_LENGTH = 120

        /** Failures of a file that is not there any more, which trying again will not mend. */
        val MISSING_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        )

        /** Failures of this song's data: wrong, cut off, or nothing the phone can decode. */
        val DAMAGED_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )

        /** Failures the network may get over: a dropped or slow connection, or a refused URL. */
        val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )
    }
}
