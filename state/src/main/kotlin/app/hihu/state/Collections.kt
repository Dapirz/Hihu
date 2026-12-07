package app.hihu.state

import app.hihu.music.Collection
import app.hihu.music.MusicBrowse
import app.hihu.music.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** An open album or artist: what it is, and its songs as they load. */
class OpenCollection(val collection: Collection, private val pager: Pager<Song>, private val scope: CoroutineScope) {
    val songs: StateFlow<Paged<Song>> = pager.state

    fun loadMore() = pager.loadMore()

    fun retry() = pager.retry()

    private var gathering: Job? = null
    private val _gatheringAll = MutableStateFlow(false)

    /** True while [withAll] loads the pages not loaded yet. */
    val gatheringAll: StateFlow<Boolean> = _gatheringAll.asStateFlow()

    /**
     * Hands every song of the collection to [use], loading first the pages the list has not
     * reached, so playing it queues all of it and not one page. A page that cannot be loaded ends
     * the list there. A newer call replaces this one. A [shown] one sets [gatheringAll] meanwhile.
     */
    fun withAll(shown: Boolean = true, use: (List<Song>) -> Unit) {
        gathering?.cancel()
        gathering = scope.launch {
            _gatheringAll.value = shown
            try {
                while (true) {
                    val now = pager.state.value
                    if (!now.hasMore || now.moreFailed) break
                    pager.loadMore()
                    pager.awaitIdle()
                }
                use(pager.state.value.items)
            } finally {
                _gatheringAll.value = false
            }
        }
    }
}

/**
 * The albums and artists the user has opened, by id, so going back to one shows it again
 * without reloading. Only the most recent few are kept.
 */
class Collections(private val source: MusicBrowse, private val scope: CoroutineScope) {
    private val open = object : LinkedHashMap<String, OpenCollection>(MAX_OPEN, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OpenCollection>) = size > MAX_OPEN
    }

    // Only the small descriptions are kept for good, so a dropped collection can be reopened when
    // the user goes back to it.
    private val known = HashMap<String, Collection>()

    /** Opens [collection], starting to load its songs unless it is already open. */
    fun open(collection: Collection): OpenCollection {
        known[collection.id] = collection
        return open.getOrPut(collection.id) {
            val pager = Pager<Song>(scope, Song::id, "collection")
            pager.load { source.songs(collection) }
            OpenCollection(collection, pager, scope)
        }
    }

    /**
     * Forgets every collection, after signing in or out: an account's private playlist must not
     * stay open, and a public one now loads as the new session sees it. A screen showing one goes back.
     */
    fun clear() {
        open.clear()
        known.clear()
    }

    /** The collection under [id], reopened if it was dropped, or null if it was never opened. */
    operator fun get(id: String): OpenCollection? = open[id] ?: known[id]?.let(::open)

    private companion object {
        const val MAX_OPEN = 8
        const val LOAD_FACTOR = 0.75f
    }
}
