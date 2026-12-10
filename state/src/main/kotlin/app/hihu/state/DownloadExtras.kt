package app.hihu.state

import android.util.Log
import app.hihu.music.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps on the phone what a downloaded song shows besides its sound: its cover and its lyrics,
 * each when its setting is on, and the chapters of a long track, so the song looks the same offline. They are kept once a download
 * is done, for downloads made before this existed too, and let go when the download is removed.
 * [keepCover], [forgetCover] and [sweepCovers] come from the app, since covers are the views' own cache.
 */
class DownloadExtras(
    private val downloads: Downloads,
    private val lyrics: SongLyrics,
    private val chapters: SongChapters,
    private val preferences: Preferences,
    private val keepCover: suspend (uri: String) -> Unit,
    private val forgetCover: (uri: String) -> Unit,
    /** Lets go of every kept cover but those of these URIs. */
    private val sweepCovers: suspend (keep: Collection<String>) -> Unit,
    private val scope: CoroutineScope,
) {
    /** Songs whose extras are kept, or tried and failed, this run; a failed one is tried next run. */
    private val handled = HashSet<String>()

    /** The downloaded songs as last seen, to tell which were removed. */
    private var seen = emptyMap<String, Song>()

    private var job: Job? = null

    init {
        scope.launch {
            downloads.loaded.first { it }
            sweep()
            combine(downloads.songs, downloads.progress) { songs, progress -> songs to progress }.collect { (songs, progress) ->
                update(songs, progress)
            }
        }
    }

    private fun update(songs: List<Song>, progress: Map<String, DownloadProgress>) {
        val now = songs.associateBy(Song::id)
        val gone = seen.values.filter { it.id !in now }
        seen = now
        if (gone.isNotEmpty()) scope.launch { gone.forEach { forget(it, now.values) } }

        val ready = songs.filter { progress[it.id]?.status == DownloadStatus.Done && it.id !in handled }
        if (ready.isEmpty() || job?.isActive == true) return
        job = scope.launch {
            ready.forEach { song ->
                handled += song.id
                keep(song)
            }
            // Downloads that finished meanwhile would wait for the next change; they are looked at now.
            job = null
            update(downloads.songs.value, downloads.progress.value)
        }
    }

    /**
     * Lets go of covers and lyrics kept for downloads removed while this was not watching, as when
     * the app was closed meanwhile. Runs before any is kept this run, so none is caught half-written.
     */
    private suspend fun sweep() {
        val songs = downloads.songs.value
        try {
            lyrics.forgetAllBut(songs.mapTo(HashSet(), Song::id))
            chapters.forgetAllBut(songs.mapTo(HashSet(), Song::id))
            sweepCovers(songs.mapNotNullTo(HashSet(), Song::artworkUri))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "downloads: cannot sweep kept covers and lyrics", e)
        }
    }

    private fun stillDownloaded(id: String) = downloads.songs.value.any { it.id == id }

    /**
     * Keeps [song]'s cover and lyrics. A download removed while they are fetched has them let go
     * again at the end, since its removal may have been seen before they were written.
     */
    private suspend fun keep(song: Song) {
        if (!stillDownloaded(song.id)) return
        keepEach(song)
        if (!stillDownloaded(song.id)) forget(song, downloads.songs.value)
    }

    private suspend fun keepEach(song: Song) {
        if (preferences.downloadCovers.value) song.artworkUri?.let { uri ->
            try {
                keepCover(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "downloads: cannot keep a cover", e)
            }
        }
        if (preferences.downloadLyrics.value) {
            try {
                lyrics.keep(song)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "downloads: cannot keep the lyrics", e)
            }
        }
        // A few lines of text, kept with no setting of their own.
        try {
            chapters.keep(song)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "downloads: cannot keep the chapters", e)
        }
    }

    /** Lets go of what was kept for [song]; its cover stays while another download shows it. */
    private suspend fun forget(song: Song, remaining: Collection<Song>) {
        handled -= song.id
        try {
            lyrics.forget(song.id)
            chapters.forget(song.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "downloads: cannot drop kept lyrics", e)
        }
        song.artworkUri?.takeIf { uri -> remaining.none { it.artworkUri == uri } }?.let(forgetCover)
    }

    private companion object {
        const val TAG = "Hihu"
    }
}
