package app.hihu.views.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.hihu.state.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.hihu.ui.HihuTheme
import app.hihu.views.R

/**
 * Whether YouTube links open in Hihu, and the way to Android's page where that is allowed. From
 * Android 12 the user must add the links there; before it, Android has no state to read, so the row
 * only says where to choose.
 */
@Composable
internal fun LinksSection() {
    val m = HihuTheme.metrics
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(linksAllowed(context)) }
    // Read again on coming back from Android's page.
    LifecycleResumeEffect(context) {
        allowed = linksAllowed(context)
        onPauseOrDispose {}
    }
    val title = stringResource(R.string.links_title)
    val detail = stringResource(
        when (allowed) {
            true -> R.string.links_on
            false -> R.string.links_off
            null -> R.string.links_older
        },
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = title, role = Role.Button) { openLinkSettings(context) }
            .padding(horizontal = m.gapLg, vertical = m.gapSm),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Whether any of Hihu's links is allowed to open in it, or null where Android cannot say. */
private fun linksAllowed(context: Context): Boolean? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val manager = context.getSystemService(DomainVerificationManager::class.java) ?: return false
    val state = try {
        manager.getDomainVerificationUserState(context.packageName)
    } catch (e: PackageManager.NameNotFoundException) {
        null
    } ?: return false
    return state.isLinkHandlingAllowed &&
        state.hostToStateMap.values.any { it != DomainVerificationUserState.DOMAIN_STATE_NONE }
}

/** Opens the "Open by default" page from Android 12, and Hihu's app info page before it. */
private fun openLinkSettings(context: Context) {
    val page = Uri.fromParts("package", context.packageName, null)
    val action = when (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        true -> Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS
        false -> Settings.ACTION_APPLICATION_DETAILS_SETTINGS
    }
    try {
        context.startActivity(Intent(action, page))
    } catch (e: ActivityNotFoundException) {
        Log.w("Hihu", "links: this phone has no page for them", e)
    }
}
