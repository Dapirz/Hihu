package app.hihu.views.shared

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.hihu.ui.HihuTheme
import app.hihu.ui.Icons
import app.hihu.views.R

/**
 * The big title of a tab or library page, with the settings button on the right and, when
 * [onSearch] is given, a search button before it. With [onBack] it starts with a back arrow.
 */
@Composable
fun ScreenTitle(
    text: String,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    /** More buttons before the settings one, for what a screen keeps up here in a short window. */
    actions: @Composable RowScope.() -> Unit = {},
) {
    val m = HihuTheme.metrics
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().padding(start = if (onBack == null) m.gapXl else m.gapXs, end = m.gapSm),
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(painterResource(Icons.back), stringResource(R.string.back), Modifier.size(m.iconMd))
            }
        }
        Text(
            text,
            style = when {
                m.compact -> MaterialTheme.typography.titleLarge
                onBack != null -> MaterialTheme.typography.headlineMedium
                else -> MaterialTheme.typography.displaySmall
            },
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onSearch != null) {
            IconButton(onClick = onSearch) {
                Icon(painterResource(Icons.search), stringResource(R.string.library_search), Modifier.size(m.iconMd))
            }
        }
        actions()
        IconButton(onClick = onSettings) {
            Icon(painterResource(Icons.settings), stringResource(R.string.settings), Modifier.size(m.iconMd))
        }
    }
}
