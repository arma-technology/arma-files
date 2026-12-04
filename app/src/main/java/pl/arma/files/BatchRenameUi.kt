package pl.arma.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Zbiorcza zmiana nazw z podglądem: zamiana tekstu, wyrażenie regularne, numerowanie. */
@Composable
internal fun BatchRenameDialog(
    items: List<FileItem>,
    others: Set<String>,
    onDismiss: () -> Unit,
    onConfirm: (List<BatchRename.Entry>) -> Unit
) {
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var template by remember { mutableStateOf(BatchRename.NAME) }
    var start by remember { mutableStateOf("1") }
    val preview = remember(find, replace, regex, template, start) {
        runCatching {
            BatchRename.preview(
                items.map { it.name },
                BatchRename.Options(find, replace, regex, ignoreCase = false, template = template, start = start.toIntOrNull() ?: 1),
                others
            )
        }
    }
    val entries = preview.getOrNull()
    val changes = entries?.count { it.changed } ?: 0
    val problems = entries?.count { it.problem != null } ?: 0
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rename_many_title, items.size)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(find, { find = it }, label = { Text(stringResource(R.string.rename_find)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(replace, { replace = it }, label = { Text(stringResource(R.string.rename_replace)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(regex, { regex = it })
                    Text(stringResource(R.string.rename_regex), style = MaterialTheme.typography.bodyMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        template, { template = it },
                        label = { Text(stringResource(R.string.rename_template)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    OutlinedTextField(
                        start, { start = it.filter(Char::isDigit).take(6) },
                        label = { Text(stringResource(R.string.rename_start)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(88.dp)
                    )
                }
                Text(stringResource(R.string.rename_template_hint), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
                if (entries == null) {
                    Text(stringResource(R.string.rename_bad_regex), color = MaterialTheme.colorScheme.error)
                } else {
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(entries) { e ->
                            Column(Modifier.padding(vertical = 3.dp)) {
                                Text(e.old, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                Text(
                                    "→ " + e.new + (e.problem?.let { "  (" + problemText(it) + ")" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (e.problem != null) MaterialTheme.colorScheme.error else if (e.changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.MiddleEllipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { entries?.let(onConfirm) }, enabled = entries != null && changes > 0 && problems == 0) {
                Text(stringResource(R.string.rename_apply, changes))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

@Composable
private fun problemText(problem: BatchRename.Problem): String = stringResource(
    when (problem) {
        BatchRename.Problem.EMPTY -> R.string.rename_problem_empty
        BatchRename.Problem.INVALID -> R.string.rename_problem_invalid
        BatchRename.Problem.DUPLICATE -> R.string.rename_problem_duplicate
        BatchRename.Problem.EXISTS -> R.string.rename_problem_exists
    }
)
