package pl.arma.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Narzędzia wpisu offline w jego menu. */
enum class OfflineTool { SYNC, PREVIEW, HISTORY, CONFIRM_DELETE }

@Composable
internal fun OfflineToolDialog(entry: OfflineStore.Entry, tool: OfflineTool, vm: FileManagerViewModel, onDismiss: () -> Unit) {
    when (tool) {
        OfflineTool.PREVIEW -> PreviewDialog(entry, vm, onDismiss)
        OfflineTool.HISTORY -> HistoryDialog(entry, vm, onDismiss)
        OfflineTool.CONFIRM_DELETE -> AlertDialog(
            onDismissRequest = onDismiss,
            icon = { Icon(Icons.Default.Warning, null) },
            title = { Text(stringResource(R.string.offline_held_confirm_title)) },
            text = { Text(stringResource(R.string.offline_held_confirm_text, entry.heldDeletions, entry.name)) },
            confirmButton = {
                TextButton(onClick = { vm.confirmOfflineDeletions(entry); onDismiss() }) {
                    Text(stringResource(R.string.offline_held_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
        )
        OfflineTool.SYNC -> LaunchedEffect(Unit) { onDismiss() }
    }
}

/** „Co się zmieni?” — przebieg na sucho: lista zmian bez wykonywania żadnej. */
@Composable
private fun PreviewDialog(entry: OfflineStore.Entry, vm: FileManagerViewModel, onDismiss: () -> Unit) {
    var result by remember { mutableStateOf<Result<List<SyncAction>>?>(null) }
    LaunchedEffect(entry.id) { result = vm.previewOffline(entry) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.offline_preview_title, entry.name)) },
        text = {
            val current = result
            when {
                current == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.offline_preview_checking))
                }
                current.isFailure -> Text(
                    stringResource(R.string.offline_preview_failed, current.exceptionOrNull()?.message.orEmpty()),
                    color = MaterialTheme.colorScheme.error
                )
                current.getOrThrow().isEmpty() -> Text(stringResource(R.string.offline_preview_nothing))
                else -> ActionList(current.getOrThrow())
            }
        },
        confirmButton = {
            val changes = result?.getOrNull()?.isNotEmpty() == true
            TextButton(onClick = { vm.syncOfflineEntry(entry); onDismiss() }, enabled = changes) { Text(stringResource(R.string.offline_sync_now)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } }
    )
}

/** Historia przebiegów: najnowszy u góry, stuknięcie rozwija szczegóły. */
@Composable
private fun HistoryDialog(entry: OfflineStore.Entry, vm: FileManagerViewModel, onDismiss: () -> Unit) {
    var records by remember { mutableStateOf<List<SyncRecord>?>(null) }
    var open by remember { mutableStateOf<SyncRecord?>(null) }
    LaunchedEffect(entry.id, entry.lastSync, entry.error) { records = vm.offlineHistory(entry) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.offline_history_title, entry.name)) },
        text = {
            val list = records
            val selected = open
            when {
                list == null -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                selected != null -> Column {
                    RecordHeader(selected)
                    selected.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    Spacer(Modifier.width(4.dp))
                    if (selected.actions.isEmpty()) Text(stringResource(R.string.offline_history_no_changes))
                    else ActionList(selected.actions)
                }
                list.isEmpty() -> Text(stringResource(R.string.offline_history_empty))
                else -> LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(list) { record ->
                        Column(Modifier.fillMaxWidth().clickable { open = record }.padding(vertical = 8.dp)) {
                            RecordHeader(record)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            if (open != null) TextButton(onClick = { open = null }) { Text(stringResource(R.string.offline_history_back)) }
            else TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        }
    )
}

@Composable
private fun RecordHeader(record: SyncRecord) {
    val (label, color) = when (record.result) {
        SyncResult.OK -> stringResource(R.string.offline_result_ok) to MaterialTheme.colorScheme.primary
        SyncResult.PARTIAL -> stringResource(R.string.offline_result_partial) to MaterialTheme.colorScheme.tertiary
        SyncResult.FAILED -> stringResource(R.string.offline_result_failed) to MaterialTheme.colorScheme.error
        SyncResult.BLOCKED -> stringResource(R.string.offline_result_blocked) to MaterialTheme.colorScheme.error
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = color, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(8.dp))
        Text(formatDate(record.start), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val summary = SyncKind.entries.mapNotNull { kind ->
        record.counts[kind]?.takeIf { it > 0 }?.let { kindLabel(kind) + " " + it }
    }.joinToString(" · ")
    Text(summary.ifEmpty { stringResource(R.string.offline_history_no_changes) }, style = MaterialTheme.typography.bodySmall)
}

/** Zmiany pogrupowane według rodzaju; nazwy plików ze ścieżką względem kopii. */
@Composable
private fun ActionList(actions: List<SyncAction>) {
    val groups = actions.groupBy { it.kind }
    LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SyncKind.entries.forEach { kind ->
            val group = groups[kind] ?: return@forEach
            item(key = "h_$kind") {
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(kindIcon(kind), null, Modifier.size(18.dp), tint = kindColor(kind))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        kindLabel(kind) + " · " + pluralStringResource(R.plurals.offline_files, group.sumOf { it.files }, group.sumOf { it.files }),
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
            items(group, key = { "${kind}_${it.path}" }) { action ->
                Box(Modifier.padding(start = 26.dp)) {
                    Column {
                        Text(action.path.ifEmpty { "—" }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                        val extra = listOfNotNull(
                            action.bytes.takeIf { it > 0 }?.let(::formatSize),
                            action.detail
                        ).joinToString(" · ")
                        if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun kindLabel(kind: SyncKind): String = stringResource(
    when (kind) {
        SyncKind.DOWNLOAD -> R.string.offline_kind_download
        SyncKind.UPLOAD -> R.string.offline_kind_upload
        SyncKind.DELETE_LOCAL -> R.string.offline_kind_delete
        SyncKind.HELD -> R.string.offline_kind_held
        SyncKind.CREATE_REMOTE_DIR -> R.string.offline_kind_folder
        SyncKind.CONFLICT -> R.string.offline_kind_conflict
        SyncKind.SKIPPED -> R.string.offline_kind_skipped
    }
)

private fun kindIcon(kind: SyncKind): ImageVector = when (kind) {
    SyncKind.DOWNLOAD -> Icons.Default.CloudDownload
    SyncKind.UPLOAD -> Icons.Default.CloudUpload
    SyncKind.DELETE_LOCAL -> Icons.Default.DeleteOutline
    SyncKind.HELD -> Icons.Default.PauseCircle
    SyncKind.CREATE_REMOTE_DIR -> Icons.Default.CreateNewFolder
    SyncKind.CONFLICT -> Icons.Default.Warning
    SyncKind.SKIPPED -> Icons.Default.SkipNext
}

@Composable
private fun kindColor(kind: SyncKind) = when (kind) {
    SyncKind.DELETE_LOCAL, SyncKind.HELD, SyncKind.CONFLICT, SyncKind.SKIPPED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.primary
}
