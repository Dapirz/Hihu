package app.hihu.state

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import app.hihu.music.MusicVersions
import app.hihu.music.Song
import app.hihu.music.Versions
import androidx.media3.common.C
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A snapshot of the player for the UI. [song] is null when nothing is loaded. */
data class NowPlaying(
    val song: Song? = null,
    val index: Int = -1,
    val isPlaying: Boolean = false,
    /**
     * Whether the play button offers a pause: playing, or about to once it has loaded, as the
     * notification decides. [isPlaying] is false while a song still buffers.
     */
    val showsPause: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Repeat = Repeat.Off,
    /** The song and the music video of what plays, when both are known, so the player can switch. */
    val versions: Versions? = null,
    /** Whether what plays is a live broadcast, which has no length and no end. */
    val live: Boolean = false,
    /** How what plays is coded, once the player has opened it. */
    val format: StreamFormat? = null,
    /** How fast the song plays, 1 at its recorded speed. */
    val speed: Float = 1f,
    /** What keeps the song from loading, if anything. */
    val trouble: Trouble = Trouble.None,
) {
    /**
     * Whether what plays is a long track, like a recitation or a mix: it carries on where it was
     * left, and the player offers to jump back and ahead by a few seconds.
     */
    val isLong: Boolean get() = !live && durationMs >= LONG_TRACK_MS

    /** Whether what plays is the music video of a pair, as opposed to its album version. */
    val isVideo: Boolean get() = song != null && versions?.isVideo(song.id) == true

    val songId: String? get() = song?.id
    val title: String get() = song?.title.orEmpty()
    val artist: String? get() = song?.artist
    val artworkUri: String? get() = song?.artworkUri
}

/** Tracks at least this long carry on where they were left, and get the jump buttons. */
private const val LONG_TRACK_MS = 20 * 60_000L

/**
 * What keeps songs from loading: nothing, a try that failed and is made again, no network to try
 * on, or tries given up with the player paused. [Refused] is the provider turning the network away
 * while a try waits, and [RefusedStopped] the same with tries given up.
 */
enum class Trouble { None, Retrying, Waiting, Stopped, Refused, RefusedStopped }

/** In the session extras: the name of the [Trouble] the service is in. */
const val EXTRA_TROUBLE = "hihu.trouble"

private fun troubleOf(extras: Bundle): Trouble {
    val name = extras.getString(EXTRA_TROUBLE)
    return Trouble.entries.firstOrNull { it.name == name } ?: Trouble.None
}

/** The coding of what plays, as the player reads it: [codec] like "Opus", and [kbps] when known. */
data class StreamFormat(val codec: String, val kbps: Int?)

/** How the queue repeats: not at all, the whole queue, or the current song. */
enum class Repeat { Off, All, One }

/**
 * The one way the UI drives playback. It talks to the playback service through a
 * [MediaController], so views never touch the player, and the service keeps playing after the
 * activity goes away. Tell it when the UI shows and hides with [setVisible]. The binding is
 * kept while something plays even with the UI hidden, so the radio keeps filling the queue and
 * the history keeps every song; the service calls [connect] when playback starts without it.
 *
 * The queue is saved through [saved] whenever it changes, and put back when the app starts with
 * nothing loaded. [onSongStarted] hears about every song that begins, for the history.
 *
 * A music video the listener did not pick as one plays as its album version, found through
 * [versions] before it starts, while [albumVersions] is on and the video is not [downloaded].
 * Every track from such a provider is paired with its other version as it plays, so the player
 * can switch with [switchVersion].
 */
class Playback(
    private val context: Context,
    private val service: ComponentName,
    private val scope: CoroutineScope,
    private val saved: SavedQueue,
    private val onSongStarted: (Song) -> Unit,
    private val versions: MusicVersions,
    private val albumVersions: StateFlow<Boolean>,
    private val downloaded: (Song) -> Boolean,
) {
    private val _state = MutableStateFlow(NowPlaying())
    val state: StateFlow<NowPlaying> = _state.asStateFlow()

    private val _queue = MutableStateFlow<List<Song>>(emptyList())

    /** The play queue in its play order when shuffle is off; [NowPlaying.index] points into it. */
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    private var pending: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var ticker: Job? = null

    /** Saves the position every so often while something plays, on screen or not. */
    private var keeping: Job? = null
    private var saving: Job? = null
    private var restoring: Job? = null

    /** The last tap that came while the controller was still connecting, and when; run once it is there. */
    private var waiting: (() -> Unit)? = null
    private var waitingSince = 0L
    private var lastStarted: String? = null
    private var visible = false

    /** The pairs found this run, under both of their ids. Read and written on the main thread only. */
    private val pairs = HashMap<String, Versions>()

    /** How many player screens show the version switch; read and written on the main thread only. */
    private var versionWatchers = 0

    /** Music videos to play as videos for the rest of the run: picked as one, or switched to. */
    private val keptVideos = HashSet<String>()

    /** Looks up the album version of a track before it plays; [startingId] is that track. */
    private var starting: Job? = null
    private var startingId: String? = null

    /** What to do once [starting] is done, carried over when a newer lookup cancels it. */
    private var onChecked: ((MediaController) -> Unit)? = null

    /** Looks up the album version of the next track while this one plays; [aheadId] is that track. */
    private var ahead: Job? = null
    private var aheadId: String? = null

    /** Looks up the other version of the track that plays, for the switch. */
    private var pairing: Job? = null
    private var pairingId: String? = null

    /** Where each long track was left, by song id; read once at start, written as it changes. */
    private val resumeAt = HashMap<String, Long>()

    /** The length of the track the player knows best, as (song id, milliseconds). */
    private var knownLength: Pair<String, Long>? = null

    init {
        scope.launch {
            val kept = runCatching { saved.resumePositions() }.getOrDefault(emptyMap())
            kept.forEach { (id, at) -> resumeAt.putIfAbsent(id, at) }
        }
    }

    /** Where the long track [id] was left, to pick it up there, or null when it starts from the top. */
    fun resumePosition(id: String): Long? = resumeAt[id]

    /**
     * Keeps where the track [id] was left at [positionMs], if it is longer than [LONG_TRACK_MS]
     * and was left past its start and before its end; at its end it is forgotten instead.
     */
    private fun rememberResume(id: String, positionMs: Long) {
        val length = knownLength?.takeIf { it.first == id }?.second ?: return
        if (length < LONG_TRACK_MS) return
        if (positionMs >= length - RESUME_MARGIN_MS) return forgetResume(id)
        // Left near its start: it starts over next time, not at a place from before.
        if (positionMs < RESUME_MARGIN_MS) return forgetResume(id)
        resumeAt[id] = positionMs
        scope.launch {
            runCatching { saved.keepResume(id, positionMs, RESUME_KEEP) }
                .onFailure { Log.w(TAG, "playback: cannot keep where a long track was left", it) }
        }
    }

    private fun forgetResume(id: String) {
        if (resumeAt.remove(id) == null) return
        scope.launch {
            runCatching { saved.forgetResume(id) }
        }
    }

    /** Counts the times the queue was replaced, so a radio can tell when it is no longer playing. */
    var generation: Int = 0
        private set

    private val listener = object : Player.Listener {
        // Every new start of a song counts as a play, a repeat or the same song queued twice too;
        // a swap of the same item for its album version does not.
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) lastStarted = null
            // A long track picked up again carries on where it was left. Not on a repeat, and not
            // when the queue itself was set, which brings its own position.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT || reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
            val id = mediaItem?.mediaId ?: return
            val at = resumeAt[id] ?: return
            context.mainExecutor.execute {
                val c = controller ?: return@execute
                if (c.currentMediaItem?.mediaId == id && c.currentPosition < at) c.seekTo(at)
            }
        }

        // The track left behind: kept where it was if it is long, forgotten if it played to its end.
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            val id = oldPosition.mediaItem?.mediaId ?: return
            // Played to its end, looped by repeat one too, which stays on the same item.
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return forgetResume(id)
            if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) return
            rememberResume(id, oldPosition.positionMs)
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                readQueue()
                saveQueue()
            }
            // Run outside the listener, since replacing an item calls it again.
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                context.mainExecutor.execute(::follow)
            }
            sync()
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                savePosition()
            }
            if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) && !player.isPlaying) {
                player.currentMediaItem?.mediaId?.let { rememberResume(it, player.currentPosition) }
            }
            if (events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) || events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) {
                saveModes()
            }
            // Released from outside the listener, since the controller is still calling it.
            if (!visible && !keepsPlaying(player)) context.mainExecutor.execute(::releaseIfIdle)
        }
    }

    private val connection = object : MediaController.Listener {
        override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
            if (controller === this@Playback.controller) sync()
        }

        override fun onDisconnected(controller: MediaController) {
            if (controller !== this@Playback.controller) return
            forget()
            // The session is gone, so nothing plays: the widget must not keep offering a pause.
            _state.value = _state.value.copy(isPlaying = false, showsPause = false, trouble = Trouble.None)
            if (visible) connect()
        }
    }

    /** Tells whether the UI is on screen. The service stays bound while it is and while something plays. */
    fun setVisible(shown: Boolean) {
        visible = shown
        when (shown) {
            true -> {
                connect()
                sync()
            }
            false -> {
                ticker?.cancel()
                ticker = null
                releaseIfIdle()
            }
        }
    }

    /** Binds to the playback service. Safe to call more than once. */
    fun connect() {
        if (pending != null) return
        val future = MediaController.Builder(context, SessionToken(context, service))
            .setListener(connection)
            .buildAsync()
        pending = future
        future.addListener({
            val built = runCatching { future.get() }
                .onFailure { Log.w(TAG, "playback: cannot connect to service", it) }
                .getOrNull()
            if (built == null) {
                // Cleared so the next call tries again, and tried again soon while on screen.
                if (pending === future) pending = null
                scope.launch {
                    delay(RECONNECT_MS)
                    if (visible && controller == null) connect()
                }
                return@addListener
            }
            if (pending !== future) {
                // Released while it was connecting.
                built.release()
                return@addListener
            }
            controller = built
            built.addListener(listener)
            readQueue()
            sync()
            if (built.mediaItemCount == 0) restore()
            runWaiting()
            // Bound only to read or to pass on a tap: let go again, unless the queue is still being put back.
            if (restoring?.isActive != true) releaseIfIdle()
        }, context.mainExecutor)
    }

    /**
     * Keeps [action], asked for while the controller is still connecting, to run once it is there,
     * so a tap right after Hihu opens is not lost. A later one replaces it.
     */
    private fun later(action: () -> Unit) {
        waiting = action
        waitingSince = SystemClock.elapsedRealtime()
        connect()
    }

    /**
     * Runs the tap kept by [later], after a saved queue being put back, so Play has a song. One
     * older than [WAIT_MS] is dropped: the moment for it has passed.
     */
    private fun runWaiting() {
        val run = waiting ?: return
        waiting = null
        if (SystemClock.elapsedRealtime() - waitingSince > WAIT_MS) return
        val putBack = restoring
        when (putBack?.isActive == true) {
            true -> putBack.invokeOnCompletion { context.mainExecutor.execute { if (controller != null) run() } }
            false -> run()
        }
    }

    /** Releases the binding once the UI is hidden and nothing is playing any more. */
    private fun releaseIfIdle() {
        if (visible) return
        val c = controller
        if (c != null && keepsPlaying(c)) return
        // A tap still waiting on a lookup, like Play from the widget, would go with the controller;
        // looked at again once the lookup is done.
        val lookup = starting
        if (c != null && lookup?.isActive == true) {
            lookup.invokeOnCompletion { cause -> if (cause == null) context.mainExecutor.execute(::releaseIfIdle) }
            return
        }
        // The last word for whatever reads [state] while unbound, like the widget.
        sync()
        saveQueueNow()
        savePosition()
        c?.currentMediaItem?.mediaId?.let { rememberResume(it, c.currentPosition) }
        restoring?.cancel()
        c?.removeListener(listener)
        pending?.let(MediaController::releaseFuture)
        forget()
    }

    private fun forget() {
        // A lookup left running would act on the next controller, long after the tap it came from.
        starting?.cancel()
        starting = null
        startingId = null
        onChecked = null
        ahead?.cancel()
        ahead = null
        aheadId = null
        pairing?.cancel()
        pairing = null
        pairingId = null
        waiting = null
        ticker?.cancel()
        ticker = null
        keeping?.cancel()
        keeping = null
        pending = null
        controller = null
    }

    /** Whether [player] is playing or about to, as opposed to paused, stopped or at the end. */
    private fun keepsPlaying(player: Player) = player.playWhenReady && player.playbackState != Player.STATE_ENDED

    /**
     * Whether [player] is playing or loading to play, so its button offers a pause: the rule of
     * Media3's notification, and while a failed song is still being tried, so a tap stops that.
     * Stopped by an error, held back by a call, or at the end, it offers play.
     */
    private fun showsPause(player: MediaController): Boolean {
        if (!player.playWhenReady || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return false
        return when (player.playbackState) {
            Player.STATE_ENDED -> false
            Player.STATE_IDLE -> troubleOf(player.sessionExtras).let {
                it == Trouble.Retrying || it == Trouble.Waiting || it == Trouble.Refused
            }
            else -> true
        }
    }

    /**
     * Replaces the queue with [songs] and starts playing at [start], turning shuffle on or off if
     * [shuffle] says. [onSet] runs once the queue is replaced, with its [generation]: later than this
     * returns when the player is still connecting.
     */
    fun play(songs: List<Song>, start: Int, shuffle: Boolean? = null, onSet: () -> Unit = {}) {
        val c = controller ?: return later { play(songs, start, shuffle, onSet) }
        restoring?.cancel()
        shuffle?.let { c.shuffleModeEnabled = it }
        generation++
        c.setMediaItems(songs.map(::toMediaItem), start, 0)
        onSet()
        // Nothing is fetched until the first track is the recording it should play as.
        val first = songs.getOrNull(start) ?: return
        whenChecked(first) {
            it.prepare()
            it.play()
        }
    }

    /**
     * Adds [songs] to the end of the queue while it is still the one [generation] counted, as the
     * rest of a list that started playing before all of it was loaded; otherwise does nothing.
     */
    fun extend(generation: Int, songs: List<Song>) {
        val c = controller ?: return
        if (generation != this.generation || songs.isEmpty()) return
        c.addMediaItems(songs.map(::toMediaItem))
    }

    /** Plays the whole of [songs], from the top or in a random order. */
    fun playAll(songs: List<Song>, shuffle: Boolean) {
        val c = controller ?: return later { playAll(songs, shuffle) }
        if (songs.isEmpty()) return
        c.shuffleModeEnabled = shuffle
        play(songs, if (shuffle) songs.indices.random() else 0)
    }

    /**
     * Puts [songs] right after the current song, or starts them when nothing is loaded. A song
     * already in the queue moves there instead of coming twice; the one playing stays where it is.
     */
    fun playNext(songs: List<Song>) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(songs, 0)
        val fresh = withoutQueued(c, songs)
        if (fresh.isEmpty()) return
        c.addMediaItems(c.currentMediaItemIndex + 1, fresh.map(::toMediaItem))
    }

    /**
     * [songs] once each, without the one playing, after taking every other copy of them out of
     * the queue, so adding them again moves them.
     */
    private fun withoutQueued(c: MediaController, songs: List<Song>): List<Song> {
        val playing = c.currentMediaItem?.mediaId
        val fresh = songs.distinctBy { it.id }.filter { it.id != playing }
        val ids = fresh.mapTo(HashSet()) { it.id }
        // From the end, so the indexes still to look at do not move.
        for (i in c.mediaItemCount - 1 downTo 0) {
            if (i != c.currentMediaItemIndex && c.getMediaItemAt(i).mediaId in ids) c.removeMediaItem(i)
        }
        return fresh
    }

    /**
     * Adds [songs] to the end of the queue, or starts them when nothing is loaded; a song already
     * queued moves to the end instead of coming twice. With [resume],
     * a queue that already played to its end goes on with the first of them.
     */
    fun enqueue(songs: List<Song>, resume: Boolean = false) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(songs, 0)
        val ended = c.playbackState == Player.STATE_ENDED
        val fresh = withoutQueued(c, songs)
        if (fresh.isEmpty()) return
        val first = c.mediaItemCount
        c.addMediaItems(fresh.map(::toMediaItem))
        if (resume && ended) {
            c.seekTo(first, 0)
            c.play()
        }
    }

    /** Jumps to the song at [index] in [queue] and plays it. */
    fun skipTo(index: Int) {
        val c = controller ?: return later { skipTo(index) }
        if (index !in 0 until c.mediaItemCount) return
        val target = toSong(c.getMediaItemAt(index))
        // What plays goes on until the target is the recording it should play as.
        whenChecked(target) { now ->
            val swapped = pairs[target.id]?.takeIf { it.isVideo(target.id) && swappable(target) }?.song
            val at = indexOf(now, swapped?.id ?: target.id, index)
            if (at < 0) return@whenChecked
            now.seekTo(at, 0)
            if (now.playbackState == Player.STATE_IDLE) now.prepare()
            now.play()
        }
    }

    fun removeAt(index: Int) {
        val c = controller ?: return
        if (index in 0 until c.mediaItemCount) c.removeMediaItem(index)
    }

    /** Puts [song] back at [index] in the queue, or at its end when the queue got shorter; undoes [removeAt]. */
    fun insertAt(index: Int, song: Song) {
        val c = controller ?: return
        c.addMediaItem(index.coerceIn(0, c.mediaItemCount), toMediaItem(song))
    }

    /**
     * The saved queue as the service needs it to start again after Hihu was closed, from a
     * headset's play button or the system's resume card; null when nothing was saved.
     */
    suspend fun resumable(): Resumable? {
        val snapshot = runCatching { saved.load() }.getOrNull() ?: return null
        if (snapshot.songs.isEmpty()) return null
        return Resumable(
            MediaSession.MediaItemsWithStartPosition(snapshot.songs.map(::toMediaItem), snapshot.index, snapshot.positionMs),
            snapshot.shuffle,
            playerRepeat(snapshot.repeat),
        )
    }

    /** A saved queue read once: its items where it stopped, and the modes to set on the player. */
    class Resumable(val items: MediaSession.MediaItemsWithStartPosition, val shuffle: Boolean, val repeatMode: Int)

    /** Takes every copy of the song [songId] out of the queue; if it is playing, the next one plays. */
    fun drop(songId: String) {
        val c = controller ?: return
        for (i in c.mediaItemCount - 1 downTo 0) {
            if (c.getMediaItemAt(i).mediaId == songId) c.removeMediaItem(i)
        }
    }

    /** Takes every song [test] matches out of what is still to come; the one playing plays on. */
    fun dropUpcoming(test: (Song) -> Boolean) {
        val c = controller ?: return
        for (i in c.mediaItemCount - 1 downTo 0) {
            if (i != c.currentMediaItemIndex && test(toSong(c.getMediaItemAt(i)))) c.removeMediaItem(i)
        }
    }

    /**
     * Takes out the songs before the one playing. Not while shuffling: then the songs before it in
     * the list are not the ones that played.
     */
    fun removePlayed() {
        val c = controller ?: return
        if (c.shuffleModeEnabled) return
        val playing = c.currentMediaItemIndex
        if (playing > 0) c.removeMediaItems(0, playing)
    }

    /**
     * Takes out the songs after the one playing. This also ends a radio, which would otherwise
     * fill the queue straight back up.
     */
    fun clearUpcoming() {
        val c = controller ?: return
        val from = c.currentMediaItemIndex + 1
        if (from >= c.mediaItemCount) return
        generation++
        c.removeMediaItems(from, c.mediaItemCount)
    }

    fun move(from: Int, to: Int) {
        val c = controller ?: return
        if (from in 0 until c.mediaItemCount && to in 0 until c.mediaItemCount) c.moveMediaItem(from, to)
    }

    fun toggleShuffle() {
        val c = controller ?: return
        c.shuffleModeEnabled = !c.shuffleModeEnabled
    }

    /** Steps the repeat mode off → all → one → off. */
    fun cycleRepeat() {
        val c = controller ?: return
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Pauses the music, if it plays; a sleep timer ends this way. */
    fun pause() {
        val c = controller ?: return
        c.pause()
    }

    fun toggle() {
        val c = controller ?: return later(::toggle)
        // A song still loading stops too: the button shows a pause for it.
        if (showsPause(c)) return c.pause()
        // At the end of the queue, Play plays its last song again rather than nothing.
        if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
        // A restored queue is not prepared until it is played, so opening the app costs no data.
        if (c.playbackState != Player.STATE_IDLE) return c.play()
        val current = c.currentMediaItem?.let(::toSong) ?: return
        whenChecked(current) {
            it.prepare()
            it.play()
        }
    }

    /** Keeps [song] a music video when it plays, as one picked from a search for videos is. */
    fun keepAsVideo(song: Song) {
        keptVideos += song.id
    }

    /**
     * Plays the other recording of what plays from where this one stands. Going to the video
     * keeps it a video for the rest of the run; going to the song lets the swap happen again.
     */
    fun switchVersion() {
        val c = controller ?: return
        val current = c.currentMediaItem?.let(::toSong) ?: return
        val pair = pairs[current.id] ?: return
        val target = when (pair.isVideo(current.id)) {
            true -> {
                keptVideos -= pair.video.id
                pair.song
            }
            false -> {
                keptVideos += pair.video.id
                pair.video
            }
        }
        val index = c.currentMediaItemIndex
        val position = c.currentPosition
        c.replaceMediaItem(index, toMediaItem(target))
        c.seekTo(index, target.durationMs.takeIf { it > 0 }?.let { position.coerceAtMost(it) } ?: position)
    }

    /**
     * Whether [song] may play as its album version: the setting is on, its provider pairs it,
     * and it is neither kept a video nor downloaded, which would make it stream again.
     */
    private fun swappable(song: Song) =
        albumVersions.value && versions.hasVersions(song) && song.id !in keptVideos && !downloaded(song)

    /** [song]'s album version when it is a music video that should play as one and the pair is known. */
    private fun knownAlbum(song: Song): Song? =
        pairs[song.id]?.takeIf { it.isVideo(song.id) && swappable(song) }?.song

    /** Whether [song] should play as its album version, as far as is known or still to be looked up. */
    private fun needsCheck(song: Song) = knownAlbum(song) != null || (swappable(song) && pairs[song.id] == null)

    /**
     * Runs [then] once [song], somewhere in the queue, is the recording it should play as: at
     * once when nothing needs looking up, or after a lookup that waits [SWAP_PATIENCE_MS] at
     * most. A newer call cancels the lookup but still runs this [then] after its own.
     */
    private fun whenChecked(song: Song, then: (MediaController) -> Unit) {
        val c = controller ?: return
        val carried = onChecked
        val both: (MediaController) -> Unit = { now ->
            carried?.invoke(now)
            then(now)
        }
        starting?.cancel()
        starting = null
        startingId = null
        onChecked = null
        knownAlbum(song)?.let { album -> replace(c, song.id, album) }
        if (!swappable(song) || pairs[song.id] != null) return both(c)
        onChecked = both
        startingId = song.id
        starting = scope.launch {
            withTimeoutOrNull(SWAP_PATIENCE_MS) { lookUp(song) }
            val now = controller ?: return@launch
            knownAlbum(song)?.let { album -> replace(now, song.id, album) }
            val run = onChecked
            onChecked = null
            startingId = null
            run?.invoke(now)
            // A video that stays a video is heard from now on, for the history.
            sync()
        }
    }

    /**
     * Follows the track that plays: plays it as its album version when it should, pairs it for
     * the switch, and looks up the next track ahead, so it is swapped before it starts.
     */
    private fun follow() {
        val c = controller ?: return
        val current = c.currentMediaItem?.let(::toSong) ?: return
        if (current.id != startingId && needsCheck(current)) whenChecked(current) {}
        // Each lookup is a search; with the swap off it is only for the switch, so only while it shows.
        if (albumVersions.value || versionWatchers > 0) pair(current)
        lookAhead(c)
    }

    /**
     * Marks the version switch as shown, so the playing track's other version is looked up even
     * with the swap off; call the returned function when it no longer shows. Main thread only.
     */
    fun watchVersions(): () -> Unit {
        versionWatchers++
        if (versionWatchers == 1) controller?.currentMediaItem?.let(::toSong)?.let(::pair)
        var stopped = false
        return {
            if (!stopped) versionWatchers--
            stopped = true
        }
    }

    /** Looks up the other version of [song] without changing what plays, so the switch shows for songs too. */
    private fun pair(song: Song) {
        if (pairs[song.id] != null || !versions.hasVersions(song)) return
        if (pairing?.isActive == true && pairingId == song.id) return
        pairing?.cancel()
        pairingId = song.id
        pairing = scope.launch { lookUp(song) }
    }

    /** Swaps the track after the one playing for its album version before it starts. */
    private fun lookAhead(c: MediaController) {
        val next = c.nextMediaItemIndex.takeIf { it != C.INDEX_UNSET && it != c.currentMediaItemIndex } ?: return
        val song = toSong(c.getMediaItemAt(next))
        knownAlbum(song)?.let { album -> return replace(c, song.id, album) }
        if (!swappable(song) || pairs[song.id] != null) return
        if (ahead?.isActive == true && aheadId == song.id) return
        ahead?.cancel()
        aheadId = song.id
        ahead = scope.launch {
            lookUp(song)
            val now = controller ?: return@launch
            // A track that started meanwhile is left to its own lookup, so it does not start over.
            if (now.currentMediaItem?.mediaId == song.id) return@launch
            knownAlbum(song)?.let { album -> replace(now, song.id, album) }
        }
    }

    /** Asks the provider for [song]'s pair and keeps it under both ids; null when it has none or the lookup failed. */
    private suspend fun lookUp(song: Song): Versions? {
        val found = try {
            versions.versions(song)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "playback: cannot look up the other version of a track", e)
            null
        } ?: return null
        pairs[found.song.id] = found
        pairs[found.video.id] = found
        sync()
        return found
    }

    /**
     * Puts [with] in place of the track [id]: the one playing when it is that one, and otherwise
     * its first copy in the queue. The one playing starts over as the new track.
     */
    private fun replace(c: MediaController, id: String, with: Song) {
        val index = indexOf(c, id, c.currentMediaItemIndex)
        if (index < 0) return
        val playing = index == c.currentMediaItemIndex
        Log.i(TAG, "playback: a music video plays as its album version")
        c.replaceMediaItem(index, toMediaItem(with))
        // Under shuffle the player could move on to another track once the old one is gone.
        if (playing) c.seekTo(index, 0)
    }

    /** Where the track [id] is in the queue: at [hint] when it is there, else its first copy; -1 when it is gone. */
    private fun indexOf(c: MediaController, id: String, hint: Int): Int {
        if (hint in 0 until c.mediaItemCount && c.getMediaItemAt(hint).mediaId == id) return hint
        return (0 until c.mediaItemCount).firstOrNull { c.getMediaItemAt(it).mediaId == id } ?: -1
    }

    fun next() {
        val c = controller ?: return later(::next)
        c.seekToNextMediaItem()
    }

    fun previous() {
        val c = controller ?: return later(::previous)
        c.seekToPrevious()
    }

    /**
     * Moves the playing song to [positionMs]. Named by its index, since a restored queue that is
     * not prepared yet does not allow a seek within the song and would drop it without a word.
     */
    fun seekTo(positionMs: Long) {
        val c = controller ?: return later { seekTo(positionMs) }
        c.seekTo(c.currentMediaItemIndex, positionMs)
    }

    /** Moves the playing song [deltaMs] back (negative) or ahead, kept within it. */
    fun seekBy(deltaMs: Long) {
        val c = controller ?: return
        val length = c.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        c.seekTo(c.currentMediaItemIndex, (c.currentPosition + deltaMs).coerceIn(0, length - SEEK_END_MARGIN_MS))
    }

    /**
     * Opens the song playing again where it is, so its stream is fetched anew, as after another
     * quality is picked for it. Playing or paused, it stays so.
     */
    fun reopen() {
        val c = controller ?: return
        c.stop()
        c.prepare()
    }

    /** Copies the controller into [state], and keeps the position ticking while playing on screen. */
    private fun sync() {
        val c = controller ?: return
        val item = c.currentMediaItem?.let(::toSong)
        // A broadcast's length is only what the server keeps of it, not a length to come back to.
        // Known from where it was found, or once the player has opened it.
        val live = c.isCurrentMediaItemLive || item?.live == true
        // Marked, so a heart or a menu given here does not try to download it.
        val song = item?.copy(live = live)
        if (song != null && c.duration > 0 && !live) knownLength = song.id to c.duration
        _state.value = NowPlaying(
            song = song,
            index = c.currentMediaItemIndex.takeIf { song != null } ?: -1,
            isPlaying = c.isPlaying,
            showsPause = showsPause(c),
            positionMs = c.currentPosition.coerceAtLeast(0),
            // Before a restored queue is prepared the player has no length; the song's own stands in.
            durationMs = c.duration.takeIf { it > 0 && !live } ?: song?.durationMs?.takeIf { it > 0 && !live } ?: 0,
            hasPrevious = song != null,
            hasNext = c.hasNextMediaItem(),
            shuffle = c.shuffleModeEnabled,
            repeat = repeatOf(c.repeatMode),
            versions = song?.let { pairs[it.id] },
            live = live,
            format = formatOf(c),
            speed = c.playbackParameters.speed,
            trouble = troubleOf(c.sessionExtras),
        )
        // A video about to give way to its album version is not one the listener heard.
        if (c.isPlaying && song != null && song.id != lastStarted && song.id != startingId) {
            lastStarted = song.id
            onSongStarted(song)
        }
        when (c.isPlaying) {
            true -> if (keeping?.isActive != true) keeping = scope.launch { keepPosition() }
            false -> {
                keeping?.cancel()
                keeping = null
            }
        }
        when (c.isPlaying && visible) {
            true -> if (ticker?.isActive != true) ticker = scope.launch { tick() }
            false -> {
                ticker?.cancel()
                ticker = null
            }
        }
    }

    /** The coding of the audio track playing, or null before one is chosen. */
    private fun formatOf(c: MediaController): StreamFormat? {
        val group = c.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return null
        val format = (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat) ?: return null
        val mime = format.sampleMimeType ?: return null
        val codec = CODECS[mime] ?: mime.substringAfter('/').uppercase()
        val bits = listOf(format.averageBitrate, format.bitrate, format.peakBitrate).firstOrNull { it > 0 }
        return StreamFormat(codec, bits?.let { (it + 500) / 1000 })
    }

    private fun readQueue() {
        val c = controller ?: return
        _queue.value = (0 until c.mediaItemCount).map { toSong(c.getMediaItemAt(it)) }
    }

    /** Saves the queue a moment after it stops changing, so a burst of edits is one write. */
    private fun saveQueue() {
        saving?.cancel()
        saving = scope.launch {
            delay(SAVE_DELAY_MS)
            // Read when written, so a song that started during the wait is not saved as the old one.
            val c = controller ?: return@launch
            writeQueue(snapshotOf(c))
        }
    }

    /**
     * Writes a queue change still waiting in [saveQueue] at once, read from the player as it is
     * now, before the controller goes or the service stops; otherwise the saved index would point
     * into the queue as it was.
     */
    private fun saveQueueNow() {
        // Without a controller, the one running is the last write, which must not be cancelled.
        val c = controller ?: return
        if (saving?.isActive != true) return
        saving?.cancel()
        val snapshot = snapshotOf(c)
        saving = scope.launch { writeQueue(snapshot) }
    }

    private fun snapshotOf(c: Player) =
        QueueSnapshot(_queue.value, c.currentMediaItemIndex, positionToKeep(c), c.shuffleModeEnabled, repeatOf(c.repeatMode))

    private suspend fun writeQueue(snapshot: QueueSnapshot) {
        try {
            saved.save(snapshot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "playback: cannot save the queue", e)
        }
    }

    /**
     * Saves where playback is now, as [savePosition] does, and where a long track was left.
     * For the service to call before it releases the player.
     */
    fun flush() {
        val c = controller ?: return
        saveQueueNow()
        savePosition()
        c.currentMediaItem?.mediaId?.let { rememberResume(it, c.currentPosition) }
    }

    /** Saves the position every so often while playing, so a process that dies without a pause still has it. */
    private suspend fun keepPosition() {
        while (scope.isActive) {
            delay(POSITION_SAVE_MS)
            flush()
        }
    }

    /** Where the queue is to be picked up again: a queue that ran out starts its last song over, not at its end. */
    private fun positionToKeep(c: Player): Long = when (c.playbackState) {
        Player.STATE_ENDED -> 0L
        else -> c.currentPosition
    }

    private fun savePosition() {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return
        val index = c.currentMediaItemIndex
        val position = positionToKeep(c)
        scope.launch {
            runCatching { saved.savePosition(index, position) }.onFailure { Log.w(TAG, "playback: cannot save the position", it) }
        }
    }

    private fun saveModes() {
        val c = controller ?: return
        val shuffle = c.shuffleModeEnabled
        val repeat = repeatOf(c.repeatMode)
        scope.launch {
            runCatching { saved.saveModes(shuffle, repeat) }.onFailure { Log.w(TAG, "playback: cannot save shuffle and repeat", it) }
        }
    }

    /**
     * Loads the saved queue into the player, paused where it was left, with its shuffle and repeat.
     * It is prepared only when played, so nothing is fetched until then.
     */
    private fun restore() {
        restoring = scope.launch {
            val snapshot = runCatching { saved.load() }.getOrNull() ?: return@launch
            val c = controller ?: return@launch
            if (c.mediaItemCount != 0) return@launch
            c.shuffleModeEnabled = snapshot.shuffle
            c.repeatMode = playerRepeat(snapshot.repeat)
            c.setMediaItems(snapshot.songs.map(::toMediaItem), snapshot.index, snapshot.positionMs)
        }
    }

    private suspend fun tick() {
        while (scope.isActive) {
            val c = controller ?: return
            _state.value = _state.value.copy(positionMs = c.currentPosition.coerceAtLeast(0))
            delay(TICK_MS)
        }
    }

    private companion object {
        const val TAG = "Hihu"
        const val TICK_MS = 500L
        const val SAVE_DELAY_MS = 500L
        const val POSITION_SAVE_MS = 15_000L
        const val RECONNECT_MS = 2_000L
        /** How long a tap made before the controller connected may wait for it. */
        const val WAIT_MS = 5_000L
        /** A jump ahead lands at least this far before the end, so it does not skip the song. */
        const val SEEK_END_MARGIN_MS = 1_000L
        const val RESUME_MARGIN_MS = 30_000L
        const val RESUME_KEEP = 50
        /** How long a music video waits for its album version before it plays as it is. */
        const val SWAP_PATIENCE_MS = 4_000L
    }
}

/**
 * Where the UI loads a cover from. It is kept out of MediaMetadata.artworkUri because a local
 * song's cover URI is the audio file itself, which the notification cannot decode as an image;
 * the notification uses the artwork embedded in the file instead.
 */
private fun playerRepeat(repeat: Repeat): Int = when (repeat) {
    Repeat.Off -> Player.REPEAT_MODE_OFF
    Repeat.All -> Player.REPEAT_MODE_ALL
    Repeat.One -> Player.REPEAT_MODE_ONE
}

private fun repeatOf(mode: Int): Repeat = when (mode) {
    Player.REPEAT_MODE_ALL -> Repeat.All
    Player.REPEAT_MODE_ONE -> Repeat.One
    else -> Repeat.Off
}

private const val EXTRA_ARTWORK = "hihu.artwork"
private const val EXTRA_DURATION = "hihu.duration"
/** In a queue item's metadata extras: the song is a live broadcast. The service sets it once it finds out. */
const val EXTRA_LIVE = "hihu.live"

/** Names for the audio codecs Hihu meets, by MIME type; any other shows its subtype. */
private val CODECS = mapOf(
    "audio/opus" to "Opus",
    "audio/mp4a-latm" to "AAC",
    "audio/mpeg" to "MP3",
    "audio/flac" to "FLAC",
    "audio/vorbis" to "Vorbis",
    "audio/raw" to "PCM",
    "audio/alac" to "ALAC",
)

/**
 * The URI travels in requestMetadata, because a controller strips a MediaItem's local
 * configuration on its way to the session. The service turns it back into a playable item.
 */
private fun toMediaItem(song: Song): MediaItem {
    val uri = Uri.parse(song.uri)
    return MediaItem.Builder()
        .setMediaId(song.id)
        .setUri(uri)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(song.title)
                .setArtist(song.artist)
                .setAlbumTitle(song.album)
                .setExtras(Bundle().apply {
                    putString(EXTRA_ARTWORK, song.artworkUri)
                    putLong(EXTRA_DURATION, song.durationMs)
                    putBoolean(EXTRA_LIVE, song.live)
                })
                // An image URL can go to the notification as is; a local cover cannot (see above).
                .setArtworkUri(song.artworkUri?.takeIf { it.startsWith("http") }?.let(Uri::parse))
                .build(),
        )
        .build()
}

/** The [Song] a queue item was made from, read back from what [toMediaItem] put in it. */
fun toSong(item: MediaItem): Song {
    val meta = item.mediaMetadata
    return Song(
        id = item.mediaId,
        title = meta.title?.toString().orEmpty(),
        artist = meta.artist?.toString(),
        album = meta.albumTitle?.toString(),
        durationMs = meta.extras?.getLong(EXTRA_DURATION) ?: 0,
        uri = item.requestMetadata.mediaUri?.toString() ?: item.localConfiguration?.uri?.toString().orEmpty(),
        artworkUri = meta.extras?.getString(EXTRA_ARTWORK),
        live = meta.extras?.getBoolean(EXTRA_LIVE) ?: false,
    )
}
