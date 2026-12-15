package app.hihu.views.screens

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import app.hihu.music.LyricLine
import app.hihu.ui.CoverColors
import app.hihu.ui.HihuTheme

/**
 * The [text] of a lyric line, [lit] from 0 for a line not being sung to 1 for the one that is.
 * With the words of [line] timed, the colour fills them one after the other as [position] passes
 * through them; otherwise the whole text lights up. Both are read only while drawing, so a frame
 * of it lays out nothing anew.
 */
@Composable
internal fun LyricLineText(
    text: String,
    line: LyricLine?,
    position: State<Long>,
    offsetMs: Long,
    lit: State<Float>,
    style: TextStyle,
    colors: CoverColors,
    modifier: Modifier = Modifier,
) {
    val words = line?.takeIf { it.words.isNotEmpty() }
    if (words == null) {
        BasicText(text, modifier, style, color = { lerp(colors.contentMuted, colors.content, lit.value.coerceIn(0f, 1f)) })
        return
    }
    val feather = HihuTheme.metrics.lyricFeather
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    // Stands still before the first word and once the last is sung, so nothing is drawn anew then.
    val sung by remember(words, position, offsetMs) {
        val end = endOf(words, words.words.lastIndex)
        derivedStateOf { (position.value - offsetMs).coerceAtLeast(words.words.first().timeMs - 1).coerceAtMost(end) }
    }
    BasicText(
        text,
        modifier.drawWithContent {
            drawContent()
            val shown = lit.value.coerceIn(0f, 1f)
            val measured = layout
            if (shown > 0f && measured != null && measured.layoutInput.text.text == text) {
                drawSung(measured, words, sung, colors.content, shown, feather.toPx())
            }
        },
        style,
        onTextLayout = { layout = it },
        color = { colors.contentMuted },
    )
}

/**
 * Draws what is sung of [line] by [at] over its text in [color]: the rows above the word being
 * sung in full, and the row it is in up to the place the singing has come to, with a soft edge.
 */
private fun DrawScope.drawSung(layout: TextLayoutResult, line: LyricLine, at: Long, color: Color, alpha: Float, feather: Float) {
    val index = line.words.indexOfLast { it.timeMs <= at }
    if (index < 0) return
    val word = line.words[index]
    val next = line.words.getOrNull(index + 1)
    val text = layout.layoutInput.text
    // The space after a word is not sung; the fill waits at the word's end for the next one.
    var last = (next?.start ?: text.length) - 1
    while (last > word.start && text[last].isWhitespace()) last--
    val done = ((at - word.timeMs).toFloat() / (endOf(line, index) - word.timeMs).coerceAtLeast(1)).coerceIn(0f, 1f)

    // A word, or a whole phrase in a language without spaces, can run over several rows: it fills
    // them in turn, each by its share of the letters.
    val letters = last - word.start + 1
    val reached = word.start + done * letters
    val row = layout.getLineForOffset(reached.toInt().coerceAtMost(last))
    val from = maxOf(word.start, layout.getLineStart(row))
    val to = minOf(last, layout.getLineEnd(row, visibleEnd = true) - 1).coerceAtLeast(from)
    val share = ((reached - from) / (to - from + 1)).coerceIn(0f, 1f)
    val rtl = layout.getParagraphDirection(word.start) == ResolvedTextDirection.Rtl
    val first = layout.getBoundingBox(from)
    val end = layout.getBoundingBox(to)
    val edge = when (rtl) {
        true -> first.right + (end.left - first.right) * share
        false -> first.left + (end.right - first.left) * share
    }

    val top = layout.getLineTop(row)
    if (row > 0) clipRect(bottom = top) { drawText(layout, color, alpha = alpha) }
    // The soft edge runs ahead of the singing, so a word is whole by the time it ends.
    val fill = Brush.linearGradient(
        listOf(color, Color.Transparent),
        start = Offset(edge, 0f),
        end = Offset(if (rtl) edge - feather else edge + feather, 0f),
    )
    clipRect(top = top, bottom = layout.getLineBottom(row)) { drawText(layout, fill, alpha = alpha) }
}

/** When the word at [index] of [line] ends: with the next one, or with the line. */
private fun endOf(line: LyricLine, index: Int): Long {
    val start = line.words[index].timeMs
    return line.words.getOrNull(index + 1)?.timeMs ?: line.endMs?.takeIf { it > start } ?: (start + LAST_WORD_MS)
}

/** How long the last word of a line takes when nothing says when it ends. */
private const val LAST_WORD_MS = 600L
