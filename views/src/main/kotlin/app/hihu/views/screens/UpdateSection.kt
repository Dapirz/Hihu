package app.hihu.views.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.state.Preferences
import app.hihu.state.UpdateCheck
import app.hihu.state.Updates
import app.hihu.ui.HihuTheme
import app.hihu.views.R
import app.hihu.views.chrome.openPage

/** The rows about new versions in the About card: what is installed, whether to be told, and a check by hand. */
@Composable
internal fun UpdateSection(updates: Updates, preferences: Preferences) {
    val m = HihuTheme.metrics
    val context = LocalContext.current
    val on by preferences.checkUpdates.collectAsStateWithLifecycle()
    val status by updates.status.collectAsStateWithLifecycle()
    val available by updates.available.collectAsStateWithLifecycle()

    Text(
        stringResource(R.string.update_installed, updates.installed),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(horizontal = m.gapLg, vertical = m.gapSm),
    )
    Toggle(
        title = R.string.update_tell,
        detail = R.string.update_tell_detail,
        checked = on,
        onChange = {
            preferences.setCheckUpdates(it)
            if (it) updates.check()
        },
    )
    val result = when {
        status == UpdateCheck.Checking -> stringResource(R.string.update_checking)
        status == UpdateCheck.Failed -> stringResource(R.string.update_failed)
        available != null -> stringResource(R.string.update_title, available.orEmpty())
        status == UpdateCheck.Done -> stringResource(R.string.update_latest)
        else -> null
    }
    result?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = m.gapLg, vertical = m.gapXs),
        )
    }
    TextButton(
        onClick = updates::checkNow,
        enabled = status != UpdateCheck.Checking,
        modifier = Modifier.padding(horizontal = m.gapMd),
    ) { Text(stringResource(R.string.update_check_now)) }
    available?.let { version ->
        TextButton(
            onClick = { openPage(context, updates.pageOf(version)) },
            modifier = Modifier.padding(horizontal = m.gapMd),
        ) { Text(stringResource(R.string.update_open)) }
    }
}
