package app.hihu.views.chrome

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.music.Collection
import app.hihu.state.LinkFailure
import app.hihu.state.LinkOpener
import app.hihu.state.LinkState
import app.hihu.state.LinkTarget
import app.hihu.views.R

/**
 * Follows a link from another app: a small dialog while it opens or when it could not, then
 * [onPlayer] for a song, which is playing by then, or [onPage] for a playlist or album.
 */
@Composable
fun OpenedLink(opener: LinkOpener, onPlayer: () -> Unit, onPage: (Collection) -> Unit) {
    val target by opener.target.collectAsStateWithLifecycle()
    LaunchedEffect(target) {
        val opened = target ?: return@LaunchedEffect
        opener.takeTarget()
        when (opened) {
            LinkTarget.Player -> onPlayer()
            is LinkTarget.Page -> onPage(opened.collection)
        }
    }
    val state by opener.state.collectAsStateWithLifecycle()
    when (val current = state) {
        LinkState.Idle -> Unit
        LinkState.Opening -> AlertDialog(
            onDismissRequest = opener::cancel,
            title = { Text(stringResource(R.string.link_opening)) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
            dismissButton = { TextButton(onClick = opener::cancel) { Text(stringResource(R.string.cancel)) } },
        )
        is LinkState.Failed -> AlertDialog(
            onDismissRequest = opener::cancel,
            text = {
                Text(
                    stringResource(
                        when (current.reason) {
                            LinkFailure.Unavailable -> R.string.link_unavailable
                            LinkFailure.Network -> R.string.link_network
                            LinkFailure.NotSupported -> R.string.link_not_supported
                        },
                    ),
                )
            },
            confirmButton = {
                // Only a lost connection is worth another try.
                if (current.reason == LinkFailure.Network) {
                    TextButton(onClick = opener::retry) { Text(stringResource(R.string.retry)) }
                }
            },
            dismissButton = { TextButton(onClick = opener::cancel) { Text(stringResource(R.string.link_close)) } },
        )
    }
}
