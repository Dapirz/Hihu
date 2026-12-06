package app.hihu.state

import android.icu.text.Transliterator
import app.hihu.music.Lyrics

/**
 * A song's lyrics again in Latin letters, line for line, for reading along with a script one
 * cannot read. A line already in Latin letters has null. [synced] follows the synced lines and
 * [plain] the lines of the plain text.
 */
data class LyricsLatin(val synced: List<String?>?, val plain: List<String?>?)

/**
 * Writes lyrics in Latin letters with the phone's own ICU transliterators, offline. Japanese is
 * told apart by its kana: there only the kana are written out, since its kanji would come out as
 * Chinese readings, and stay as they are. Korean, Chinese (as pinyin), Cyrillic, Thai and the
 * other scripts ICU knows come out whole.
 */
object LyricsLatinizer {
    /** [lyrics] in Latin letters, or null when every line already is. Takes a moment; call off the main thread. */
    fun of(lyrics: Lyrics?): LyricsLatin? {
        if (lyrics == null) return null
        val lines = lyrics.synced?.map { it.text }.orEmpty() + lyrics.plain?.lines().orEmpty()
        if (lines.none(::needsLatin)) return null
        val japanese = lines.any { line -> line.any(::isKana) }
        val writer = Transliterator.getInstance(if (japanese) JAPANESE else ANY)
        fun latin(line: String): String? = line.takeIf(::needsLatin)?.let(writer::transliterate)?.trim()?.takeIf { it != line.trim() }
        return LyricsLatin(
            synced = lyrics.synced?.map { latin(it.text) },
            plain = lyrics.plain?.lines()?.map(::latin),
        )
    }

    /** Whether [line] has a letter outside the Latin script. */
    private fun needsLatin(line: String): Boolean = line.any { Character.isLetter(it) && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }

    private fun isKana(c: Char): Boolean = Character.UnicodeScript.of(c.code).let {
        it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA
    }

    private const val JAPANESE = "Hiragana-Latin; Katakana-Latin"
    private const val ANY = "Any-Latin"
}
