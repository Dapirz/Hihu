package app.hihu.music

/** A word of a synced line: when it starts being sung, and where it starts in the line's text. */
data class LyricWord(val timeMs: Long, val start: Int)

/**
 * One line of synced lyrics and when it starts, in milliseconds from the start of the song.
 * [words] are its words in order when the source timed each of them, else empty; [endMs] is when
 * the singing of the line ends, when the source knows it.
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val endMs: Long? = null,
)

/**
 * A song's lyrics. [synced] has the lines with their times when the source knows them; [plain]
 * is the whole text without times. At least one of them is set.
 */
data class Lyrics(val synced: List<LyricLine>?, val plain: String?, val source: String) {
    /** Whether the words are timed one by one, at least in some lines. */
    val hasWords: Boolean get() = synced.orEmpty().any { it.words.isNotEmpty() }
}

/** Finds lyrics for a song. Callers run it off the main thread. */
interface LyricsProvider {
    /** The lyrics of [song], or null when the provider has none. Throws when it cannot be reached. */
    suspend fun lyrics(song: Song): Lyrics?

    /**
     * Like [lyrics], but hands timed lyrics to [early] when better ones are still being looked
     * for, so the caller can show them meanwhile.
     */
    suspend fun lyrics(song: Song, early: (Lyrics) -> Unit): Lyrics? = lyrics(song)
}

/**
 * Asks [providers] in order and keeps the best lyrics found: timed word by word, else timed line
 * by line, else plain; of two alike, the first. It stops at the first with timed words, which only
 * replace the timed lines of an earlier provider when they are of the same song. A provider
 * that cannot be reached is skipped; only when none found anything and one of them failed does
 * this throw, so the caller can offer to try again instead of saying there are no lyrics.
 * While [words] says no, timed lines are enough, and the providers after them are not asked.
 */
class BestLyrics(private val providers: List<LyricsProvider>, private val words: () -> Boolean) : LyricsProvider {
    override suspend fun lyrics(song: Song): Lyrics? = lyrics(song) {}

    override suspend fun lyrics(song: Song, early: (Lyrics) -> Unit): Lyrics? {
        var failure: Exception? = null
        var lines: Lyrics? = null
        var plain: Lyrics? = null
        for (provider in providers) {
            try {
                val found = provider.lyrics(song) ?: continue
                when {
                    found.hasWords && lines?.let { sameText(it, found) } != false -> return found
                    found.synced == null -> plain = plain ?: found
                    !words() -> return found
                    lines == null -> {
                        lines = found
                        if (provider !== providers.last()) early(found)
                    }
                }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = failure ?: e
            }
        }
        (lines ?: plain)?.let { return it }
        failure?.let { throw it }
        return null
    }

    /**
     * Whether [a] and [b] are of the same song, by the runs of [RUN] letters they share, however
     * their lines are broken. Other songs share about a fifth of them at most; the same song in
     * another script shares none, and then stays as [a] has it.
     */
    private fun sameText(a: Lyrics, b: Lyrics): Boolean {
        val first = runs(a)
        val second = runs(b)
        val fewer = minOf(first.size, second.size)
        return fewer > 0 && first.count { it in second } >= fewer * SAME_SHARE
    }

    private fun runs(lyrics: Lyrics): Set<String> {
        val text = lyrics.synced?.joinToString("") { it.text } ?: lyrics.plain.orEmpty()
        return text.filter(Char::isLetterOrDigit).lowercase().windowed(RUN).toSet()
    }

    private companion object {
        const val RUN = 4
        const val SAME_SHARE = 0.4
    }
}
