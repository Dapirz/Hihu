package app.hihu.views.chrome

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.hihu.state.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.hihu.state.Updates
import app.hihu.ui.HihuTheme
import app.hihu.ui.Icons
import app.hihu.views.R

/** Home's notice that [version] of Hihu is out, with a way to its release page and one to close it. */
@Composable
fun UpdateCard(version: String, updates: Updates) {
    val m = HihuTheme.metrics
    val context = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(m.radiusLg),
        modifier = Modifier.fillMaxWidth().padding(start = m.gapLg, end = m.gapLg, bottom = m.gapMd),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = m.gapMd, bottom = m.gapXs)) {
                Text(
                    stringResource(R.string.update_title, version),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = m.gapLg),
                )
                Text(
                    stringResource(R.string.update_detail),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = m.gapLg),
                )
                TextButton(
                    onClick = { openPage(context, updates.pageOf(version)) },
                    modifier = Modifier.padding(start = m.gapXs),
                ) { Text(stringResource(R.string.update_see)) }
            }
            IconButton(onClick = updates::dismiss) {
                Icon(painterResource(Icons.close), stringResource(R.string.update_close), Modifier.size(m.iconSm))
            }
        }
    }
}

/** Opens [url] in the browser; on a phone with none, nothing happens. */
internal fun openPage(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: ActivityNotFoundException) {
        Log.w("Hihu", "updates: no app to open the release page")
    }
}
