package pl.arma.files

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import pl.arma.files.FolderCompare.Status

/**
 * Porównanie folderów obu paneli: co jest tylko po jednej stronie, co
 * nowsze, co różne. Zaznaczone wiersze kopiuje się w wybraną stronę.
 */
@Composable
internal fun FolderCompareDialog(left: Uri, right: Uri, vm: FileManagerViewModel, onDismiss: () -> Unit) {
    var result by remember { mutableStateOf<Result<FolderCompare.Result>?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var checked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var filter by remember { mutableStateOf<Status?>(null) }
    LaunchedEffect(left, right) {
        result = null
        val r = vm.compareFolders(left, right) { progress = it }
        result = r
        // Domyślnie zaznaczone to, co jednoznaczne: brakujące i nowsze.
        checked = r.getOrNull()?.rows.orEmpty()
            .filter { it.status !in setOf(Status.DIFFERENT, Status.TYPE_MISMATCH) }
            .mapTo(HashSet()) { it.path }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, stringResource(R.string.common_close)) }
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.compare_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            folderName(left) + "  ⇄  " + folderName(right),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HorizontalDivider()
                val current = result
                when {
                    current == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.size(12.dp))
                            Text(stringResource(R.string.compare_progress, progress))
                        }
                    }
                    current.isFailure -> Text(
                        stringResource(R.string.compare_failed, current.exceptionOrNull()?.message.orEmpty()),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(16.dp)
                    )
                    else -> {
                        val data = current.getOrThrow()
                        CompareSummary(data, filter) { filter = if (filter == it) null else it }
                        if (data.truncated) {
                            Text(
                                stringResource(R.string.compare_truncated, FolderCompare.MAX_ITEMS),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                        }
                        val shown = data.rows.filter { filter == null || it.status == filter }
                        if (data.rows.isEmpty()) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.compare_identical, data.same))
                            }
                        } else {
                            LazyColumn(Modifier.weight(1f)) {
                                items(shown, key = { it.path }) { row ->
                                    CompareRow(row, row.path in checked) { on ->
                                        checked = if (on) checked + row.path else checked - row.path
                                    }
                                    HorizontalDivider()
                                }
                            }
                        }
                        val toRight = data.rows.filter { it.path in checked && it.status in RIGHTWARD }
                        val toLeft = data.rows.filter { it.path in checked && it.status in LEFTWARD }
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Button(
                                onClick = { vm.copyCompared(toLeft, toRight = false); onDismiss() },
                                enabled = toLeft.isNotEmpty(),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.compare_copy_left, toLeft.size), maxLines = 1)
                            }
                            Button(
                                onClick = { vm.copyCompared(toRight, toRight = true); onDismiss() },
                                enabled = toRight.isNotEmpty(),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.compare_copy_right, toRight.size), maxLines = 1)
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

private val RIGHTWARD = setOf(Status.ONLY_LEFT, Status.NEWER_LEFT, Status.DIFFERENT)
private val LEFTWARD = setOf(Status.ONLY_RIGHT, Status.NEWER_RIGHT, Status.DIFFERENT)

private fun folderName(uri: Uri): String = uri.path.orEmpty().trimEnd('/').substringAfterLast('/').ifEmpty { uri.authority ?: "/" }

@Composable
private fun CompareSummary(data: FolderCompare.Result, filter: Status?, onFilter: (Status) -> Unit) {
    val counts = data.rows.groupingBy { it.status }.eachCount()
    androidx.compose.foundation.lazy.LazyRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Status.entries.filter { it != Status.SAME && (counts[it] ?: 0) > 0 }.forEach { status ->
            item(key = status.name) {
                FilterChip(
                    selected = filter == status,
                    onClick = { onFilter(status) },
                    label = { Text(statusLabel(status) + " " + counts[status]) }
                )
            }
        }
        item(key = "same") {
            Text(
                stringResource(R.string.compare_same, data.same),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun CompareRow(row: FolderCompare.Row, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChecked(!checked) }.padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = onChecked)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.isDirectory) {
                    Icon(Icons.Default.Folder, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                }
                Text(row.path, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (row.status == Status.TYPE_MISMATCH || row.status == Status.DIFFERENT) {
                    Icon(Icons.Default.Warning, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    statusLabel(row.status),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = when (row.status) {
                        Status.DIFFERENT, Status.TYPE_MISMATCH -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    }
                )
            }
            Text(
                side(row.left) + "  |  " + side(row.right),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun side(item: FileItem?): String = when {
    item == null -> "—"
    item.isDirectory -> stringResource(R.string.compare_folder)
    else -> formatSize(item.size) + (item.lastModified.takeIf { it > 0 }?.let { " · " + formatDate(it) } ?: "")
}

@Composable
private fun statusLabel(status: Status): String = stringResource(
    when (status) {
        Status.ONLY_LEFT -> R.string.compare_only_left
        Status.ONLY_RIGHT -> R.string.compare_only_right
        Status.NEWER_LEFT -> R.string.compare_newer_left
        Status.NEWER_RIGHT -> R.string.compare_newer_right
        Status.DIFFERENT -> R.string.compare_different
        Status.TYPE_MISMATCH -> R.string.compare_type_mismatch
        Status.SAME -> R.string.compare_same_short
    }
)
