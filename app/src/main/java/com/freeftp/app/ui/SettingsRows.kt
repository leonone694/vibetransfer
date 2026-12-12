package com.freeftp.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingRow(title: String, summary: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
internal fun SettingSection(title: String) {
    Text(
        title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 16.dp, top = 22.dp, bottom = 8.dp),
    )
}

@Composable
internal fun SwitchSetting(
    title: String, summary: String, value: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = value, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = value, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun NumberSetting(
    title: String,
    value: Int,
    range: IntRange,
    unit: String,
    description: String,
    onChange: (Int) -> Unit,
    zeroMeansUnlimited: Boolean = false,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var input by rememberSaveable { mutableStateOf("") }
    val display = if (value == 0 && zeroMeansUnlimited) "不限速" else "$value $unit".trim()
    SettingRow(title, "$display · $description") {
        input = value.toString()
        open = true
    }
    if (!open) return

    val number = input.toIntOrNull()
    val valid = number != null && number in range
    val hint = if (zeroMeansUnlimited) "0 表示不限速，上限 ${range.last} $unit" else
        "范围 ${range.first}–${range.last} $unit".trim()
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(description)
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.filter { char -> char in '0'..'9' }.take(8) },
                    label = { Text("数值") },
                    singleLine = true,
                    isError = input.isNotEmpty() && !valid,
                    supportingText = { Text(hint) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { number?.let(onChange); open = false }, enabled = valid) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } },
    )
}

@Composable
internal fun <T> ChoiceSetting(
    title: String, current: T, options: List<T>, label: (T) -> String,
    leading: (@Composable (T) -> Unit)? = null, onChange: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingRow(title, label(current)) { open = true }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column {
                options.forEach { option ->
                    ListItem(
                        headlineContent = { Text(label(option)) },
                        leadingContent = if (leading == null) null else ({ leading(option) }),
                        trailingContent = if (option == current) ({ Text("当前") }) else null,
                        modifier = Modifier.clickable { onChange(option); open = false },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("关闭") } },
    )
}
