package app.hihu.music

/** One chapter of a long track, as its uploader marked it: its [title] and where it starts. */
data class Chapter(val startMs: Long, val title: String)

/** Finds the chapters a track is split into. Callers run it off the main thread. */
interface ChapterSource {
    /**
     * The chapters of [song] in order, or an empty list when it has none or the source does not
     * know it. Throws when it cannot be reached.
     */
    suspend fun chapters(song: Song): List<Chapter>
}
