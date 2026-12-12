package com.freeftp.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeftp.app.transfer.TransferEngine
import com.freeftp.app.transfer.TransferQueue
import com.freeftp.app.transfer.TransferState
import com.freeftp.app.transfer.TransferTask
import com.freeftp.core.transfer.TransferDirection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersScreen(
    manager: TransferQueue,
    onOpenNavigation: () -> Unit,
    onOpenFile: (TransferTask) -> Unit = {},
) {
    val transfers by manager.transfers.collectAsStateWithLifecycle()
    val paused by manager.isPaused.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var clearFailures by remember { mutableStateOf(false) }
    var cancelAll by remember { mutableStateOf(false) }
    val cancellable = transfers.count { it.state.canCancel }
    val stopping = transfers.any { it.state == TransferState.STOPPING }
    val canResume = transfers.any { it.state == TransferState.PAUSED }
    val canPause = transfers.any { it.state == TransferState.RUNNING || it.state == TransferState.QUEUED }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("传输队列") },
            navigationIcon = {
                NavigationMenuButton(onOpenNavigation)
            },
            actions = {
                if (paused || canPause || canResume || stopping) {
                    TextButton(
                        onClick = { if (canPause && !paused) manager.pauseAll() else manager.resumeAll() },
                        enabled = !stopping,
                        modifier = Modifier.testTag("queue-pause"),
                    ) { Text(if (canPause && !paused) "暂停队列" else "继续队列") }
                }
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "清理记录") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("清理已完成") },
                        enabled = transfers.any { it.state == TransferState.COMPLETED },
                        onClick = { menu = false; manager.clearHistory(failures = false) },
                    )
                    DropdownMenuItem(
                        text = { Text("清理失败与取消") },
                        enabled = transfers.any { it.state == TransferState.FAILED || it.state == TransferState.CANCELLED },
                        onClick = { menu = false; clearFailures = true },
                    )
                }
            },
        )
    }) { padding ->
        if (transfers.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Default.SwapVert, null, tint = MaterialTheme.colorScheme.primary)
                Text("还没有传输任务", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 12.dp))
                Text("在站点内选择文件上传或下载。", modifier = Modifier.padding(top = 6.dp))
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).testTag("transfer-list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (cancellable > 0) item {
                    TextButton(onClick = { cancelAll = true }, modifier = Modifier.testTag("queue-cancel-all")) {
                        Text("取消全部", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (paused && transfers.any { it.state == TransferState.RUNNING && !it.resumable }) {
                    item { Text("队列已暂停。不支持续传的上传将继续至完成。") }
                }
                items(transfers.asReversed(), key = { it.id }) { task ->
                    TransferRow(task, manager, onOpenFile)
                }
            }
        }
    }

    if (cancelAll) AlertDialog(
        onDismissRequest = { cancelAll = false },
        title = { Text("取消全部 $cancellable 项传输？") },
        text = { Text("包括排队、暂停和已停止的任务。取消后无法继续原进度。正在保存的文件和历史记录会保留。") },
        confirmButton = {
            TextButton(onClick = { cancelAll = false; manager.cancelAll() }, enabled = cancellable > 0) {
                Text("取消全部", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { cancelAll = false }) { Text("返回") } },
    )
    if (clearFailures) AlertDialog(
        onDismissRequest = { clearFailures = false },
        title = { Text("清理失败与取消记录？") },
        text = { Text("将一并清除这些任务保留在本机的临时文件。") },
        confirmButton = {
            TextButton(onClick = { clearFailures = false; manager.clearHistory(failures = true) }) { Text("清理") }
        },
        dismissButton = { TextButton(onClick = { clearFailures = false }) { Text("取消") } },
    )
}

@Composable
private fun TransferRow(task: TransferTask, queue: TransferQueue, onOpenFile: (TransferTask) -> Unit) {
    val download = task.direction == TransferDirection.DOWNLOAD
    val error = task.error
    var confirmCancel by remember(task.state) { mutableStateOf<Boolean?>(null) }
    val waiting = !task.resumable && task.state == TransferState.PAUSED
    var remove by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().testTag("transfer-${task.displayName}")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(
                    if (download) Icons.Default.Download else Icons.Default.Upload,
                    if (download) "下载" else "上传",
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(Modifier.weight(1f)) {
                    Text(task.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${task.siteName} · ${if (task.engine == TransferEngine.SSHJ_UPLOAD) "SSHJ" else "rclone"}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(if (waiting) "等待开始" else stateName(task.state), style = MaterialTheme.typography.labelMedium)
            }
            if (task.state.isActive || task.state == TransferState.PAUSED) {
                val progress = if (task.total > 0) (task.transferred.toDouble() / task.total).toFloat().coerceIn(0f, 1f) else null
                if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                else if (task.state == TransferState.RUNNING) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (task.total >= 0L) {
                val speed = if (task.speed > 0L) " · ${formatSize(task.speed)}/s" else ""
                Text("${formatSize(task.transferred)} / ${formatSize(task.total)}$speed",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (error != null) {
                Text(error, style = MaterialTheme.typography.bodySmall,
                    color = if (task.state == TransferState.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (task.abandonedRemotePart) Text("远端临时路径 ${task.remotePart}", style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (task.state) {
                    TransferState.QUEUED, TransferState.RUNNING -> {
                        if (task.resumable || task.state == TransferState.QUEUED) {
                            TextButton(onClick = { queue.pause(task.id) }) { Text("暂停") }
                        } else {
                            TextButton(onClick = { confirmCancel = false }) { Text("停止") }
                        }
                        TextButton(onClick = {
                            if (task.resumable) queue.cancel(task.id) else confirmCancel = true
                        }) { Text("取消") }
                    }
                    TransferState.PAUSED, TransferState.STOPPED -> {
                        TextButton(onClick = { queue.retry(task.id) }) { Text(if (waiting) "开始" else if (task.resumable) "继续" else "从头重试") }
                        TextButton(onClick = { queue.cancel(task.id) }) { Text("取消") }
                    }
                    TransferState.FAILED -> {
                        if (!task.committing) {
                            if (!task.restartRequired && task.resumable) {
                                TextButton(onClick = { queue.retry(task.id) }) { Text("重试") }
                            }
                            TextButton(onClick = { queue.retry(task.id, fromStart = true) }) { Text("从头重试") }
                        }
                        TextButton(onClick = { remove = true }) { Text("移除") }
                    }
                    TransferState.COMPLETED -> {
                        if (download) TextButton(onClick = { onOpenFile(task) }) { Text("打开") }
                        TextButton(onClick = { queue.remove(task.id) }) { Text("移除") }
                    }
                    TransferState.CANCELLED -> TextButton(onClick = { queue.remove(task.id) }) { Text("移除") }
                    else -> Unit
                }
            }
        }
    }
    confirmCancel?.let { cancel ->
        val action = if (cancel) "取消上传" else "停止上传"
        AlertDialog(
            onDismissRequest = { confirmCancel = null },
            title = { Text("$action？") },
            text = { Text(if (task.state == TransferState.QUEUED) "取消排队中的「${task.displayName}」？"
                else "「${task.displayName}」不支持续传。已上传的进度会丢失，下次需要从头上传。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancel = null
                    if (cancel) queue.cancel(task.id) else queue.stopUpload(task.id)
                }) { Text(action) }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = null }) { Text("返回") } },
        )
    }
    if (remove) AlertDialog(
        onDismissRequest = { remove = false },
        title = { Text("移除任务？") },
        text = { Text("清除这条记录及它在本机保留的临时文件。") },
        confirmButton = { TextButton(onClick = { queue.remove(task.id); remove = false }) { Text("移除") } },
        dismissButton = { TextButton(onClick = { remove = false }) { Text("取消") } },
    )
}

private fun stateName(state: TransferState): String = when (state) {
    TransferState.QUEUED -> "排队中"
    TransferState.RUNNING -> "传输中"
    TransferState.STOPPING -> "正在停止"
    TransferState.PAUSED -> "已暂停"
    TransferState.STOPPED -> "已停止"
    TransferState.SAVING -> "正在保存"
    TransferState.COMPLETED -> "已完成"
    TransferState.FAILED -> "失败"
    TransferState.CANCELLED -> "已取消"
}
