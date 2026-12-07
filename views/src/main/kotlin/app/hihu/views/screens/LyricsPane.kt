package app.hihu.views.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import app.hihu.music.Lyrics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.text.TextStyle
import app.hihu.state.LYRICS_SIZES
import app.hihu.state.Preferences
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.music.LyricLine
import app.hihu.state.NowPlaying
import app.hihu.state.SongLyrics
import app.hihu.ui.CoverColors
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * The lyrics in place of the cover. Synced lyrics follow the song, the current line bright and
 * kept a third of the way down; tapping a line seeks to it. Below them, the song's timing can be
 * moved half a second at a time when the lines run early or late. Plain lyrics just scroll.
 */
@Composable
fun LyricsPane(
    lyrics: SongLyrics,
    preferences: Preferences,
    now: NowPlaying,
    colors: CoverColors,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val m = HihuTheme.metrics
    val state by lyrics.state.collectAsStateWithLifecycle()
    val size by preferences.lyricsSize.collectAsStateWithLifecycle()
    val scale = LYRICS_SIZES[size]
    val latinOn by preferences.lyricsLatin.collectAsStateWithLifecycle()
    // Offered only for lyrics with lines in another script.
    val latin = state.latin?.takeIf { latinOn }
    val latinButton: @Composable () -> Unit = {
        if (state.latin != null) LatinButton(latinOn, colors, preferences::setLyricsLatin)
    }
    val textButtons: @Composable () -> Unit = {
        state.lyrics?.let { found -> CopyAndShare(lyricsText(found, now), colors) }
    }

    DisposableEffect(lyrics) {
        lyrics.setVisible(true)
        onDispose { lyrics.setVisible(false) }
    }
    // Asked for in Settings: the screen stays on while the lyrics are open, to sing along.
    val awake by preferences.lyricsAwake.collectAsStateWithLifecycle()
    val view = LocalView.current
    DisposableEffect(view, awake) {
        if (awake) view.keepScreenOn = true
        onDispose { if (awake) view.keepScreenOn = false }
    }

    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val found = state.lyrics
        when {
            state.loading -> CircularProgressIndicator(color = colors.content)
            state.failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Note(stringResource(R.string.lyrics_failed), colors)
                TextButton(onClick = lyrics::retry) { Text(stringResource(R.string.retry), color = colors.content) }
            }
            found == null -> Note(stringResource(R.string.lyrics_missing), colors)
            found.synced != null -> Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { Synced(found.synced!!, latin?.synced, found.source, state.offsetMs, scale, now, colors, onSeek) }
                LyricsControls {
                    TextSize(size, colors, preferences::setLyricsSize)
                    latinButton()
                    textButtons()
                    Timing(state.offsetMs, colors, onShift = lyrics::shift, onReset = lyrics::resetOffset)
                }
            }
            else -> Column(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = m.gapLg)) {
                    when (val lines = latin?.plain) {
                        null -> Text(
                            found.plain.orEmpty(),
                            style = MaterialTheme.typography.titleMedium.scaled(scale),
                            color = colors.content,
                            lineHeight = MaterialTheme.typography.titleLarge.lineHeight * scale,
                        )
                        // Each line with its Latin letters under it.
                        else -> found.plain.orEmpty().lines().forEachIndexed { i, line ->
                            Text(line, style = MaterialTheme.typography.titleMedium.scaled(scale), color = colors.content)
                            lines.getOrNull(i)?.let { LatinLine(it, scale, colors) }
                        }
                    }
                    Source(found.source, colors)
                }
                LyricsControls {
                    TextSize(size, colors, preferences::setLyricsSize)
                    latinButton()
                    textButtons()
                }
            }
        }
    }
}

@Composable
private fun Synced(lines: List<LyricLine>, latin: List<String?>?, source: String, offsetMs: Long, scale: Float, now: NowPlaying, colors: CoverColors, onSeek: (Long) -> Unit) {
    val m = HihuTheme.metrics
    val position = smoothPosition(now)
    val rows = remember(lines) { lyricRows(lines) }
    // -1 before the first line starts: nothing is lit yet, and the list waits at the top. Read
    // through derivedStateOf, so the ten position updates a second redraw nothing until the line changes.
    val current by remember(rows, offsetMs) {
        derivedStateOf { rows.indexOfLast { it.timeMs + offsetMs <= position.value } }
    }
    val list = rememberLazyListState()

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val third = with(LocalDensity.current) { (maxHeight / 3).roundToPx() }
        LaunchedEffect(current) { list.animateScrollToItem(current.coerceAtLeast(0), -third) }
        val seekHere = stringResource(R.string.lyrics_seek_here)
        LazyColumn(state = list, contentPadding = PaddingValues(vertical = maxHeight / 3), modifier = Modifier.fillMaxSize()) {
            itemsIndexed(rows, key = { i, row -> "$i:${row.timeMs}" }) { i, row ->
                val active = i == current
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = seekHere) { onSeek((row.timeMs + offsetMs).coerceAtLeast(0)) }
                        // The line being sung is told apart by more than its weight and colour.
                        .semantics { selected = active }
                        .padding(vertical = m.gapSm),
                ) {
                    Text(
                        row.text ?: BREAK,
                        style = MaterialTheme.typography.titleLarge.scaled(scale),
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) colors.content else colors.contentMuted,
                    )
                    row.line?.let { latin?.getOrNull(it) }?.let { LatinLine(it, scale, colors) }
                }
            }
            item(key = "source") { Source(source, colors) }
        }
    }
}

/**
 * The lyric line being sung, small, for under the song's title in the player: tapping it opens
 * the lyrics. Only for synced lyrics; otherwise, and before the first line, it stays an empty
 * line, so the player does not shift as songs change.
 */
@Composable
fun CurrentLyricLine(lyrics: SongLyrics, preferences: Preferences, now: NowPlaying, colors: CoverColors, onOpen: () -> Unit) {
    val m = HihuTheme.metrics
    DisposableEffect(lyrics) {
        lyrics.setVisible(true)
        onDispose { lyrics.setVisible(false) }
    }
    val state by lyrics.state.collectAsStateWithLifecycle()
    val latinOn by preferences.lyricsLatin.collectAsStateWithLifecycle()
    // The state can still hold the last song's lyrics for a moment after the song changes.
    val synced = state.lyrics?.synced?.takeIf { state.songId == now.songId }
    val rows = remember(synced) { synced?.let(::lyricRows).orEmpty() }
    val style = MaterialTheme.typography.bodyMedium
    val modifier = Modifier.fillMaxWidth().padding(top = m.gapXs)
    if (rows.isEmpty()) return Text("", style = style, modifier = modifier)
    val position = smoothPosition(now)
    val offset = state.offsetMs
    val current by remember(rows, offset) {
        derivedStateOf { rows.indexOfLast { it.timeMs + offset <= position.value } }
    }
    val latin = state.latin?.synced?.takeIf { latinOn }
    val row = rows.getOrNull(current)
    val label = stringResource(R.string.lyrics_line_open)
    Text(
        when {
            row == null -> ""
            row.text == null -> BREAK
            else -> row.line?.let { latin?.getOrNull(it) } ?: row.text
        },
        style = style,
        color = colors.content,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.clickable(onClickLabel = label, onClick = onOpen),
    )
}

/**
 * A row of synced lyrics: a sung line, or a break with no singing, drawn as dots. [line] is the
 * place of the line in the lyrics, for its Latin letters; null for a break that was added.
 */
private class LyricRow(val timeMs: Long, val text: String?, val line: Int?)

/**
 * The rows of [lines], with a break marked where nothing is sung: before a late first line, at
 * every empty line, and inside a long gap between two lines, where the singing is guessed to end
 * a few seconds after the first of them, since lyrics only say where lines start.
 */
private fun lyricRows(lines: List<LyricLine>): List<LyricRow> {
    val rows = ArrayList<LyricRow>(lines.size + 4)
    if ((lines.firstOrNull()?.timeMs ?: 0) >= INTRO_BREAK_MS) rows += LyricRow(0, null, null)
    lines.forEachIndexed { i, line ->
        val blank = line.text.isBlank()
        rows += LyricRow(line.timeMs, line.text.takeUnless { blank }, i)
        val next = lines.getOrNull(i + 1) ?: return@forEachIndexed
        if (!blank && next.timeMs - line.timeMs >= GAP_BREAK_MS) rows += LyricRow(line.timeMs + SUNG_GUESS_MS, null, null)
    }
    return rows
}

/** The lyrics as plain text, under the song's title and artist, for copying or sharing. */
private fun lyricsText(found: Lyrics, now: NowPlaying): String {
    val body = found.synced?.joinToString("\n") { it.text } ?: found.plain.orEmpty()
    val heading = listOfNotNull(now.title.takeIf { it.isNotEmpty() }, now.artist).joinToString(" – ")
    return listOf(heading, body.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")
}

/** Copies the lyrics to the clipboard, or hands them to another app through the share sheet. */
@Composable
private fun CopyAndShare(text: String, colors: CoverColors) {
    val context = LocalContext.current
    val copyLabel = stringResource(R.string.lyrics_copy_label)
    val copied = stringResource(R.string.lyrics_copied)
    val shareLabel = stringResource(R.string.lyrics_share_label)
    TextButton(
        onClick = {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(copyLabel, text))
            // From Android 13 the system shows its own note of what was copied.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
        },
        modifier = Modifier.semantics { contentDescription = copyLabel },
    ) {
        Text(stringResource(R.string.lyrics_copy), color = colors.content)
    }
    TextButton(
        onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(send, shareLabel))
        },
        modifier = Modifier.semantics { contentDescription = shareLabel },
    ) {
        Text(stringResource(R.string.share_song), color = colors.content)
    }
}

/** A lyric line in Latin letters, under the line itself, smaller and quieter. */
@Composable
private fun LatinLine(text: String, scale: Float, colors: CoverColors) {
    Text(text, style = MaterialTheme.typography.bodyLarge.scaled(scale), color = colors.contentMuted)
}

/** Shows or hides the Latin letters under lines in another script; lit while they show. */
@Composable
private fun LatinButton(on: Boolean, colors: CoverColors, onChange: (Boolean) -> Unit) {
    val label = stringResource(R.string.lyrics_latin_label)
    val state = stringResource(if (on) R.string.state_on else R.string.state_off)
    TextButton(
        onClick = { onChange(!on) },
        modifier = Modifier.semantics {
            contentDescription = label
            stateDescription = state
        },
    ) {
        Text(
            stringResource(R.string.lyrics_latin),
            color = if (on) colors.content else colors.contentMuted,
            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

/** The row of buttons under the lyrics, centred, wrapping onto a second line when it must. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LyricsControls(content: @Composable () -> Unit) {
    val m = HihuTheme.metrics
    FlowRow(
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth().padding(top = m.gapSm),
    ) { content() }
}

/** Smaller and larger text for the lyrics, kept for every song. */
@Composable
private fun TextSize(size: Int, colors: CoverColors, onSize: (Int) -> Unit) {
    val smaller = stringResource(R.string.lyrics_smaller_label)
    val larger = stringResource(R.string.lyrics_larger_label)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onSize(size - 1) }, enabled = size > 0, modifier = Modifier.semantics { contentDescription = smaller }) {
            Text(stringResource(R.string.lyrics_smaller), color = colors.content)
        }
        TextButton(onClick = { onSize(size + 1) }, enabled = size < LYRICS_SIZES.lastIndex, modifier = Modifier.semantics { contentDescription = larger }) {
            Text(stringResource(R.string.lyrics_larger), color = colors.content)
        }
    }
}

/** [this] with its font size and line height times [scale]. */
private fun TextStyle.scaled(scale: Float): TextStyle = copy(fontSize = fontSize * scale, lineHeight = lineHeight * scale)

/**
 * Moves the lines half a second earlier or later. The middle shows how far they are moved, and
 * tapping it puts them back.
 */
@Composable
private fun Timing(offsetMs: Long, colors: CoverColors, onShift: (Long) -> Unit, onReset: () -> Unit) {
    val m = HihuTheme.metrics
    val earlier = stringResource(R.string.lyrics_earlier_label)
    val later = stringResource(R.string.lyrics_later_label)
    val reset = stringResource(R.string.lyrics_timing_reset)
    Row(verticalAlignment = Alignment.CenterVertically) {
        // At the limit the button in that direction would do nothing, so it shows it cannot.
        TextButton(
            onClick = { onShift(-STEP_MS) },
            enabled = offsetMs > -SongLyrics.MAX_OFFSET_MS,
            modifier = Modifier.semantics { contentDescription = earlier },
        ) {
            Text(stringResource(R.string.lyrics_earlier), color = colors.content)
        }
        val seconds = String.format(Locale.getDefault(), "%+.1f", offsetMs / 1000.0)
        Text(
            when (offsetMs == 0L) {
                true -> stringResource(R.string.lyrics_timing)
                false -> stringResource(R.string.lyrics_timing_moved, seconds)
            },
            style = MaterialTheme.typography.labelLarge,
            color = colors.contentMuted,
            modifier = Modifier
                .clickable(enabled = offsetMs != 0L, onClickLabel = reset, onClick = onReset)
                .padding(horizontal = m.gapMd, vertical = m.gapSm),
        )
        TextButton(
            onClick = { onShift(STEP_MS) },
            enabled = offsetMs < SongLyrics.MAX_OFFSET_MS,
            modifier = Modifier.semantics { contentDescription = later },
        ) {
            Text(stringResource(R.string.lyrics_later), color = colors.content)
        }
    }
}

/**
 * The playback position, moved on between the player's half-second updates so a line lights up
 * on time.
 */
@Composable
private fun smoothPosition(now: NowPlaying): State<Long> {
    val position = remember { mutableLongStateOf(now.positionMs) }
    LaunchedEffect(now.positionMs, now.isPlaying, now.speed) {
        val base = now.positionMs
        val start = SystemClock.elapsedRealtime()
        position.longValue = base
        while (now.isPlaying) {
            delay(FRAME_MS)
            // The song moves on at its playing speed, not at the clock's.
            position.longValue = base + ((SystemClock.elapsedRealtime() - start) * now.speed).toLong()
        }
    }
    return position
}

@Composable
private fun Note(text: String, colors: CoverColors) {
    Text(text, color = colors.contentMuted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun Source(source: String, colors: CoverColors) {
    val m = HihuTheme.metrics
    Text(
        stringResource(R.string.lyrics_source, source),
        style = MaterialTheme.typography.labelMedium,
        color = colors.contentMuted,
        modifier = Modifier.padding(top = m.gapXl),
    )
}

private const val FRAME_MS = 100L
private const val STEP_MS = 500L

/** How a stretch with no singing shows among the lyrics. */
private const val BREAK = "• • •"

/** A first line this late leaves an intro long enough to mark. */
private const val INTRO_BREAK_MS = 8_000L

/** Two lines this far apart have an instrumental stretch between them. */
private const val GAP_BREAK_MS = 20_000L

/** How long a line is taken to be sung, where a long gap follows it. */
private const val SUNG_GUESS_MS = 7_000L
