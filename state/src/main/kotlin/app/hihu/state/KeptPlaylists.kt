package app.hihu.state

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the playlists the user marked "Keep downloaded" downloaded in full: songs added later are
 * downloaded too. It only downloads on Wi-Fi or another network that costs nothing per byte,
 * checked whenever a playlist or the mark changes and whenever such a network connects
 * ([onUnmetered]). A song taken out of a playlist keeps its download.
 */
class KeptPlaylists(
    private val playlists: Playlists,
    private val downloads: Downloads,
    private val preferences: Preferences,
    /** Whether the network in use costs nothing per byte. */
    private val unmetered: () -> Boolean,
    private val scope: CoroutineScope,
) {
    private var job: Job? = null

    init {
        scope.launch {
            // A deleted playlist's mark stays behind, harmless: it holds no songs.
            combine(playlists.members, preferences.keptPlaylists) { _, _ -> Unit }.collect {
                if (unmetered()) sync()
            }
        }
    }

    /** Called when a network that costs nothing per byte connects. */
    fun onUnmetered() = sync()

    /** Downloads what the kept playlists hold and is not downloaded yet; the rest is skipped. */
    private fun sync() {
        val kept = preferences.keptPlaylists.value
        if (kept.isEmpty()) return
        job?.cancel()
        job = scope.launch {
            try {
                val songs = kept.flatMap { playlists.songsOf(it) }.distinctBy { it.id }
                if (songs.isNotEmpty()) downloads.download(songs, wifiOnly = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "downloads: cannot read a kept playlist", e)
            }
        }
    }

    private companion object {
        const val TAG = "Hihu"
    }
}
