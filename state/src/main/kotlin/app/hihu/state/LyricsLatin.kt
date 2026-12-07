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
 * Writes lyrics in Latin letters with the phone's own ICU transliterators, offline. A Japanese line
 * is told apart by its kana: there only the kana are written out, since its kanji would come out as
 * Chinese readings, and stay as they are. Korean, Chinese (as pinyin), Cyrillic, Thai and the
 * other scripts ICU knows come out whole.
 */
object LyricsLatinizer {
    /** [lyrics] in Latin letters, or null when every line already is. Takes a moment; call off the main thread. */
    fun of(lyrics: Lyrics?): LyricsLatin? {
        if (lyrics == null) return null
        val lines = lyrics.synced?.map { it.text }.orEmpty() + lyrics.plain?.lines().orEmpty()
        if (lines.none(::needsLatin)) return null
        // Picked line by line, so one Japanese word in a Chinese song does not leave the rest unwritten.
        val japanese by lazy { Transliterator.getInstance(JAPANESE) }
        val any by lazy { Transliterator.getInstance(ANY) }
        fun latin(line: String): String? {
            if (!needsLatin(line)) return null
            val writer = when (line.any(::isKana)) {
                true -> japanese
                false -> any
            }
            return writer.transliterate(line).trim().takeIf { it != line.trim() }
        }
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
