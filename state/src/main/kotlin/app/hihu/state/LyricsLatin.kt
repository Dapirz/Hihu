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
 * Writes lyrics in Latin letters, offline. A song is Japanese when kana make up a good share of its
 * kana and kanji, so a Chinese song with a stray の stays Chinese. Its lines are read word by word
 * through [JapaneseReadings] only, and have no Latin line until its dictionary is on the phone.
 * Korean, Chinese (as pinyin), Cyrillic, Thai and the other scripts the phone's ICU knows come out whole.
 */
object LyricsLatinizer {
    /**
     * [lyrics] in Latin letters, or null when every line already is. [japanese] reads a Japanese
     * line, or gives null when it cannot, and the line then has no Latin line. Takes a moment; call
     * off the main thread.
     */
    fun of(lyrics: Lyrics?, japanese: (String) -> String? = { null }): LyricsLatin? {
        if (lyrics == null) return null
        val lines = lyrics.synced?.map { it.text }.orEmpty() + lyrics.plain?.lines().orEmpty()
        if (lines.none(::needsLatin)) return null
        val japaneseSong = isJapanese(lines)
        val any by lazy { Transliterator.getInstance(ANY) }
        fun latin(line: String): String? {
            if (!needsLatin(line)) return null
            // In a Japanese song a line of kanji alone is Japanese too, not Chinese.
            val read = when (japaneseSong && line.any { isKana(it) || isHan(it) }) {
                true -> japanese(line) ?: return null
                false -> any.transliterate(line)
            }
            return read.trim().takeIf { it != line.trim() }
        }
        return LyricsLatin(
            synced = lyrics.synced?.map { latin(it.text) },
            plain = lyrics.plain?.lines()?.map(::latin),
        )
    }

    /** Whether [line] has a letter outside the Latin script. */
    private fun needsLatin(line: String): Boolean = line.any { Character.isLetter(it) && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }

    /** Whether [lyrics] are Japanese, which only the dictionary of [JapaneseReadings] reads. */
    fun needsJapaneseDictionary(lyrics: Lyrics?): Boolean {
        if (lyrics == null) return false
        return isJapanese(lyrics.synced?.map { it.text }.orEmpty() + lyrics.plain?.lines().orEmpty())
    }

    /** Whether [lines] are Japanese: at least [KANA_SHARE] of their kana and kanji are kana. */
    private fun isJapanese(lines: List<String>): Boolean {
        var kana = 0
        var han = 0
        for (line in lines) for (c in line) {
            if (isKana(c)) kana++ else if (isHan(c)) han++
        }
        return kana > 0 && kana >= (kana + han) * KANA_SHARE
    }

    private fun isHan(c: Char): Boolean = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN

    private fun isKana(c: Char): Boolean = Character.UnicodeScript.of(c.code).let {
        it == Character.UnicodeScript.HIRAGANA || it == Character.UnicodeScript.KATAKANA
    }

    private const val ANY = "Any-Latin"
    /** Japanese lyrics run well above this; Chinese ones with a borrowed の or a katakana name, far below. */
    private const val KANA_SHARE = 0.1
}
