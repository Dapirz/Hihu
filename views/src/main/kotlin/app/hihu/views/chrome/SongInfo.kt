package app.hihu.views.chrome

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.music.KnownLoudness
import app.hihu.music.Song
import app.hihu.state.DownloadStatus
import app.hihu.state.Playback
import app.hihu.state.Preferences
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import app.hihu.views.shared.formatDuration
import java.util.Locale

/**
 * What is known about [song] on the phone: who made it, where it plays from, and for a YouTube
 * song how much volume normalization turns it down. The format shows while it is the song playing.
 * [loudness] reads what the device knows of a song's loudness.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongInfoSheet(
    song: Song,
    playback: Playback,
    preferences: Preferences,
    loudness: (uri: String) -> KnownLoudness,
    onDismiss: () -> Unit,
) {
    val m = HihuTheme.metrics
    val actions = LocalSongActions.current
    val now by playback.state.collectAsStateWithLifecycle()
    val downloads by actions.downloads.progress.collectAsStateWithLifecycle()
    val normalize by preferences.normalize.collectAsStateWithLifecycle()
    val youtube = actions.links.songLink(song) != null
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = m.gapXl, end = m.gapXl, bottom = m.gapXl)) {
            Text(song.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Fact(R.string.info_artist, song.artist ?: stringResource(R.string.unknown_artist))
            song.album?.takeIf { it.isNotBlank() }?.let { Fact(R.string.info_album, it) }
            if (song.durationMs > 0) Fact(R.string.info_length, formatDuration(song.durationMs))
            val source = when {
                !youtube -> R.string.info_source_phone
                downloads[song.id]?.status == DownloadStatus.Done -> R.string.info_source_downloaded
                else -> R.string.info_source_youtube
            }
            Fact(R.string.info_source, stringResource(source))
            // The player only knows the format of what it has open.
            now.format?.takeIf { now.songId == song.id }?.let { format ->
                Fact(
                    R.string.info_format,
                    when (val kbps = format.kbps) {
                        null -> format.codec
                        else -> stringResource(R.string.stream_format, format.codec, kbps)
                    },
                )
            }
            if (youtube && !song.live) {
                val known = loudness(song.uri)
                val volume = when {
                    !normalize -> stringResource(R.string.info_volume_off)
                    known is KnownLoudness.None -> stringResource(R.string.info_volume_no_figure)
                    known !is KnownLoudness.Figure -> stringResource(R.string.info_volume_unknown)
                    known.db <= 0f -> stringResource(R.string.info_volume_as_is)
                    else -> stringResource(R.string.info_volume_down, String.format(Locale.getDefault(), "%.1f", known.db))
                }
                Fact(R.string.normalize, volume)
            }
        }
    }
}

/** One line of what is known: its name, small, over its value. */
@Composable
private fun Fact(label: Int, value: String) {
    val m = HihuTheme.metrics
    Column(Modifier.padding(top = m.gapMd)) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
