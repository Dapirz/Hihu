package app.hihu.music.lrclib

import app.hihu.music.LyricLine
import app.hihu.music.LyricWord

/**
 * Reads the lines of LRCLIB's Lyricsfile, a small YAML file that can time every word. Only the
 * shape LRCLIB writes is read, one key to a line, which needs no YAML library. A line whose words
 * do not add up to its text keeps its own time and loses theirs.
 */
internal fun parseLyricsfile(text: String): List<LyricLine> {
    val found = ArrayList<LyricLine>()
    var inLines = false
    var line: Entry? = null
    var words = ArrayList<Entry>()
    fun finish() {
        line?.toLine(words)?.let(found::add)
        line = null
        words = ArrayList()
    }
    for (raw in text.lineSequence()) {
        // A key at the very left starts another part of the file; the lines are one such part.
        if (raw.isNotEmpty() && raw[0] != ' ' && raw[0] != '-') {
            finish()
            inLines = raw.startsWith("lines:")
            continue
        }
        if (!inLines) continue
        val match = KEY.matchEntire(raw) ?: continue
        val (indent, dash, key, value) = match.destructured
        // The "- " an entry starts with counts, so all the keys of an entry are equally deep.
        val ofWord = indent.length + dash.length >= WORD_INDENT
        if (dash.isNotEmpty()) {
            when (ofWord) {
                true -> words += Entry()
                false -> {
                    finish()
                    line = Entry()
                }
            }
        }
        val entry = when (ofWord) {
            true -> words.lastOrNull()
            false -> line
        } ?: continue
        when (key) {
            "text" -> entry.text = scalar(value)
            "start_ms" -> entry.startMs = value.trim().toLongOrNull()
            "end_ms" -> entry.endMs = value.trim().toLongOrNull()
        }
    }
    finish()
    return found.sortedBy { it.timeMs }
}

/** A line or a word of a Lyricsfile while it is read. */
private class Entry {
    var text = ""
    var startMs: Long? = null
    var endMs: Long? = null

    /** This line with its [words], each found in its text in turn, or null when it has no time. */
    fun toLine(words: List<Entry>): LyricLine? {
        val start = startMs ?: return null
        val whole = text.trim()
        val timed = ArrayList<LyricWord>(words.size)
        var from = 0
        for (word in words) {
            val piece = word.text.trim()
            if (piece.isEmpty()) continue
            val at = whole.indexOf(piece, from)
            val time = word.startMs
            // Out of order or not in the text: the times of this line cannot be trusted.
            if (at < 0 || time == null || time < (timed.lastOrNull()?.timeMs ?: 0)) return LyricLine(start, whole, endMs = endMs)
            timed += LyricWord(time, at)
            from = at + piece.length
        }
        return LyricLine(start, whole, timed, endMs)
    }
}

/** The text of a YAML value: bare, in single quotes ('' for one), or in double quotes with escapes. */
private fun scalar(value: String): String {
    val v = value.trim()
    return when {
        v.length >= 2 && v.first() == '\'' && v.last() == '\'' -> v.substring(1, v.length - 1).replace("''", "'")
        v.length >= 2 && v.first() == '"' && v.last() == '"' -> ESCAPE.replace(v.substring(1, v.length - 1)) { match ->
            val code = match.groupValues[1]
            when (code[0]) {
                'n', 't', 'r' -> " "
                'u', 'x' -> code.drop(1).toInt(16).toChar().toString()
                else -> code
            }
        }
        else -> v
    }
}

/** How deep the keys of a word stand; those of a line are less deep. */
private const val WORD_INDENT = 4

private val KEY = Regex("""( *)(- )?([a-z_]+):(?: (.*))?""")

private val ESCAPE = Regex("""\\(u[0-9a-fA-F]{4}|x[0-9a-fA-F]{2}|.)""")
