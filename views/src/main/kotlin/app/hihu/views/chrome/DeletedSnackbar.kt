package app.hihu.views.chrome

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.state.Playlists
import app.hihu.views.R

/**
 * Offers to undo the last playlist deletion for a few seconds, in [snackbar], wherever the playlist
 * was deleted from. One deleted a while ago, while nothing could show the offer, is let go without asking.
 */
@Composable
fun DeletedSnackbar(playlists: Playlists, snackbar: SnackbarHostState) {
    val deleted by playlists.deleted.collectAsStateWithLifecycle()
    val one = deleted?.names?.singleOrNull()?.let { stringResource(R.string.playlist_deleted, it) }
    val many = deleted?.names?.size?.let { pluralStringResource(R.plurals.playlists_deleted, it, it) }
    val undo = stringResource(R.string.undo)
    LaunchedEffect(deleted) {
        val shown = deleted ?: return@LaunchedEffect
        if (System.currentTimeMillis() - shown.at > UNDO_STALE_MS) {
            playlists.forgetDeleted()
            return@LaunchedEffect
        }
        snackbar.currentSnackbarData?.dismiss()
        val result = snackbar.showSnackbar(one ?: many.orEmpty(), actionLabel = undo, duration = SnackbarDuration.Short)
        when (result == SnackbarResult.ActionPerformed) {
            true -> playlists.undoDelete()
            false -> if (playlists.deleted.value === shown) playlists.forgetDeleted()
        }
    }
}

/** How long after a deletion its undo is still offered, should nothing show it until later. */
private const val UNDO_STALE_MS = 10_000L
