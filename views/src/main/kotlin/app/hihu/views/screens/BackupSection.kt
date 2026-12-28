package app.hihu.views.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hihu.state.Backup
import app.hihu.state.BackupCounts
import app.hihu.state.BackupFailure
import app.hihu.state.BackupState
import app.hihu.state.BackupTask
import app.hihu.ui.HihuTheme
import app.hihu.views.R

/**
 * What the Settings card does: [save] a backup at once, open the phone's file picker for one to
 * [restore], and show and set the weekly backup of [backup].
 */
class BackupPickers(val backup: Backup, val save: () -> Unit, val restore: () -> Unit)

/**
 * Everything of backing up that must outlive the Settings screen: the picker behind what it hands
 * to [content], so a file chosen after Android ended Hihu meanwhile still arrives, and the dialogs
 * for progress and results, the one after a restore above all, since only it starts Hihu again.
 */
@Composable
fun BackupHost(backup: Backup, content: @Composable (BackupPickers) -> Unit) {
    val state by backup.state.collectAsStateWithLifecycle()
    var noPicker by rememberSaveable { mutableStateOf(false) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(backup::read) }

    // A phone can come without any app that picks files.
    fun pick() {
        try {
            // Drive and others do not always call a .json file JSON, so any file can be picked.
            open.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*"))
        } catch (e: ActivityNotFoundException) {
            noPicker = true
        }
    }

    content(BackupPickers(backup, save = backup::save, restore = ::pick))
    if (noPicker) {
        MessageDialog(R.string.backup_failed_title, stringResource(R.string.backup_no_picker)) { noPicker = false }
    }
    BackupDialog(backup, state)
}

/** The Settings card that saves what Hihu keeps to a file, by hand or weekly, and brings it back. */
@Composable
internal fun BackupSection(pickers: BackupPickers) {
    val m = HihuTheme.metrics
    Text(
        stringResource(R.string.backup_about),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = m.gapLg, vertical = m.gapSm),
    )
    AutomaticChoice(pickers.backup)
    Row(Modifier.padding(horizontal = m.gapMd)) {
        TextButton(onClick = pickers.save) { Text(stringResource(R.string.backup_save)) }
        TextButton(onClick = pickers.restore) { Text(stringResource(R.string.backup_restore)) }
    }
}

/** Manual or automatic backups and, with automatic, how the last one went. */
@Composable
private fun AutomaticChoice(backup: Backup) {
    val m = HihuTheme.metrics
    val context = LocalContext.current
    val automatic by backup.automatic.collectAsStateWithLifecycle()

    SubHeading(R.string.backup_when)
    Choices(
        options = listOf(false, true),
        selected = automatic.on,
        label = {
            when (it) {
                true -> R.string.backup_automatic
                false -> R.string.backup_manual
            }
        },
        detail = {
            when (it) {
                true -> R.string.backup_automatic_detail
                false -> R.string.backup_manual_detail
            }
        },
        onSelect = backup::setAutomatic,
    )
    if (!automatic.on) return
    val result = when {
        automatic.failed -> stringResource(R.string.backup_last_failed)
        else -> automatic.lastAt?.let { stringResource(R.string.backup_last_automatic, dateText(context, it)) }
    }
    result?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = m.gapLg, vertical = m.gapXs),
        )
    }
}

/** [millis] since 1970 as a date and time, the way the phone's language writes them. */
private fun dateText(context: Context, millis: Long): String = DateUtils.formatDateTime(
    context,
    millis,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
)

/** The dialog for where [backup] is, if it needs one. */
@Composable
private fun BackupDialog(backup: Backup, state: BackupState) {
    when (state) {
        BackupState.Idle -> Unit
        is BackupState.Working -> WorkingDialog(state.task, onCancel = backup::reset)
        is BackupState.Saved -> SavedDialog(state, onDismiss = backup::reset)
        is BackupState.Ready -> ReadyDialog(backup, state)
        is BackupState.Restored -> RestoredDialog(state, onRestart = backup::restart)
        is BackupState.Failed -> MessageDialog(R.string.backup_failed_title, stringResource(failureText(state.reason)), backup::reset)
    }
}

/** Progress that stays until the work ends; only reading a file, which changes nothing, can be stopped. */
@Composable
private fun WorkingDialog(task: BackupTask, onCancel: () -> Unit) {
    val m = HihuTheme.metrics
    val message = when (task) {
        BackupTask.Saving -> R.string.backup_saving
        BackupTask.Reading -> R.string.backup_reading
        BackupTask.Restoring -> R.string.backup_restoring
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(m.iconLg), strokeWidth = m.spinnerStroke)
                Text(stringResource(message), Modifier.padding(start = m.gapLg))
            }
        },
        confirmButton = {
            if (task == BackupTask.Reading) TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** What was saved, and where the file is. */
@Composable
private fun SavedDialog(state: BackupState.Saved, onDismiss: () -> Unit) {
    val m = HihuTheme.metrics
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_saved_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(m.gapMd)) {
                Text(countsText(state.counts))
                Text(stringResource(R.string.backup_saved_in, state.path))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
    )
}

/**
 * What the chosen file holds, before anything changes. Restoring files on the phone needs the
 * audio permission, asked first; refused, the restore goes on without them.
 */
@Composable
private fun ReadyDialog(backup: Backup, state: BackupState.Ready) {
    val m = HihuTheme.metrics
    val context = LocalContext.current
    val preview = state.preview
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { backup.restore() }
    val ask = preview.localSongs > 0 &&
        context.checkSelfPermission(backup.audioPermission) != PackageManager.PERMISSION_GRANTED
    val madeAt = dateText(context, preview.madeAt)
    AlertDialog(
        onDismissRequest = backup::reset,
        title = { Text(stringResource(R.string.backup_ready_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(m.gapMd)) {
                Text(stringResource(R.string.backup_made_at, madeAt))
                Text(countsText(preview.counts))
                if (preview.localSongs > 0) {
                    Text(pluralStringResource(R.plurals.backup_local_songs, preview.localSongs, preview.localSongs))
                }
                Text(stringResource(R.string.backup_ready_note))
                if (ask) Text(stringResource(R.string.backup_permission_note))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    when (ask) {
                        true -> permission.launch(backup.audioPermission)
                        false -> backup.restore()
                    }
                },
            ) { Text(stringResource(R.string.backup_restore)) }
        },
        dismissButton = { TextButton(onClick = backup::reset) { Text(stringResource(R.string.cancel)) } },
    )
}

/** What came back. It cannot be closed: until Hihu starts again, its lists are the old ones. */
@Composable
private fun RestoredDialog(state: BackupState.Restored, onRestart: () -> Unit) {
    val m = HihuTheme.metrics
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.backup_restored_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(m.gapMd)) {
                Text(countsText(state.counts))
                if (state.leftOut > 0) Text(pluralStringResource(R.plurals.backup_left_out, state.leftOut, state.leftOut))
                if (!state.settingsSaved) Text(stringResource(R.string.backup_settings_lost))
                Text(stringResource(R.string.backup_restored_note))
            }
        },
        confirmButton = { TextButton(onClick = onRestart) { Text(stringResource(R.string.backup_restart)) } },
    )
}

@Composable
private fun MessageDialog(title: Int, message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
    )
}

@Composable
private fun countsText(counts: BackupCounts): String = listOf(
    pluralStringResource(R.plurals.backup_songs, counts.songs, counts.songs),
    pluralStringResource(R.plurals.backup_favorites, counts.favorites, counts.favorites),
    pluralStringResource(R.plurals.backup_playlists, counts.playlists, counts.playlists),
).joinToString(" · ")

private fun failureText(reason: BackupFailure): Int = when (reason) {
    BackupFailure.CannotWrite -> R.string.backup_cannot_write
    BackupFailure.CannotRead -> R.string.backup_cannot_read
    BackupFailure.NotBackup -> R.string.backup_not_backup
    BackupFailure.Newer -> R.string.backup_newer
    BackupFailure.TooLarge -> R.string.backup_too_large
    BackupFailure.CannotRestore -> R.string.backup_cannot_restore
}
