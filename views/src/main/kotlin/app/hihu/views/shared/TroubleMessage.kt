package app.hihu.views.shared

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.hihu.state.Trouble
import app.hihu.views.R

/** What the players say in place of the artist while a song will not load, or null with nothing wrong. */
@Composable
fun troubleMessage(trouble: Trouble): String? = when (trouble) {
    Trouble.None -> null
    Trouble.Retrying -> stringResource(R.string.trouble_retrying)
    Trouble.Waiting -> stringResource(R.string.trouble_waiting)
    Trouble.Stopped -> stringResource(R.string.trouble_stopped)
    Trouble.Refused, Trouble.RefusedStopped -> stringResource(R.string.trouble_refused)
}
