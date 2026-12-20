package com.freeftp.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.freeftp.app.settings.BrowserLayout
import com.freeftp.app.settings.BrowserSort

@Composable
internal fun BrowserDisplayBar(
    sort: BrowserSort,
    layout: BrowserLayout,
    showDotfiles: Boolean,
    folderCount: Int,
    fileCount: Int,
    hiddenCount: Int,
    onSort: (BrowserSort) -> Unit,
    onToggleDotfiles: () -> Unit,
    onToggleLayout: () -> Unit,
) {
    var showSort by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            TextButton(onClick = { showSort = true }, modifier = Modifier.testTag("browser-sort")) {
                Icon(Icons.Default.Sort, contentDescription = "排序")
                Text(sort.label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge)
            }
            DropdownMenu(expanded = showSort, onDismissRequest = { showSort = false }) {
                BrowserSort.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        trailingIcon = if (option == sort) ({ Icon(Icons.Default.Check, "当前排序") }) else null,
                        onClick = { onSort(option); showSort = false },
                    )
                }
            }
        }
        IconButton(onClick = onToggleDotfiles, modifier = Modifier.testTag("browser-dotfiles")) {
            Icon(
                if (showDotfiles) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                contentDescription = if (showDotfiles) "隐藏点号文件" else "显示点号文件",
            )
        }
        IconButton(onClick = onToggleLayout, modifier = Modifier.testTag("browser-layout")) {
            Icon(
                if (layout == BrowserLayout.LIST) Icons.Default.GridView else Icons.Default.ViewList,
                contentDescription = if (layout == BrowserLayout.LIST) "切换到网格视图" else "切换到列表视图",
            )
        }
    }
    Text(
        buildString {
            append("$folderCount 个子文件夹 · $fileCount 个文件")
            if (hiddenCount > 0) append(" · 隐藏 $hiddenCount 项")
        },
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 6.dp).testTag("folder-counts"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    HorizontalDivider()
}
