package app.hihu.state

import app.hihu.music.LyricLine
import app.hihu.music.LyricWord

/**
 * Writes the word times of synced lyrics as text for the database, and puts them back. Each line
 * of lyrics has a row: when it ends, or nothing, then "milliseconds:place in the text" for each
 * word, all with spaces between.
 */
internal object WordTimes {
    /** The word times of [lines], or null when no word in them is timed. */
    fun write(lines: List<LyricLine>?): String? {
        if (lines.orEmpty().none { it.words.isNotEmpty() }) return null
        return lines.orEmpty().joinToString("\n") { line ->
            (listOf(line.endMs?.toString().orEmpty()) + line.words.map { "${it.timeMs}:${it.start}" }).joinToString(" ")
        }
    }

    /** [lines] with the times in [saved]; as they are when those are for other lines. */
    fun read(saved: String?, lines: List<LyricLine>): List<LyricLine> {
        val rows = saved?.split('\n')?.takeIf { it.size == lines.size } ?: return lines
        return lines.zip(rows) { line, row ->
            val parts = row.split(' ')
            val words = parts.drop(1).mapNotNull { part ->
                val time = part.substringBefore(':').toLongOrNull()
                val start = part.substringAfter(':', "").toIntOrNull()
                if (time == null || start == null || start !in line.text.indices) null else LyricWord(time, start)
            }
            line.copy(words = words, endMs = parts.first().toLongOrNull())
        }
    }
}
