package com.freeftp.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeftp.app.transfer.QueueView
import com.freeftp.app.transfer.TransferEngine
import com.freeftp.app.transfer.TransferQueue
import com.freeftp.app.transfer.TransferState
import com.freeftp.app.transfer.TransferTab
import com.freeftp.app.transfer.TransferTask
import com.freeftp.app.transfer.canRetryFailure
import com.freeftp.core.transfer.TransferDirection

private enum class BatchAction { RETRY, CLEAR, CANCEL }

private class Batch(val action: BatchAction, val tab: TransferTab, rows: List<TransferTask>) {
    val ids = rows.mapTo(hashSetOf()) { it.id }
    val restarts = rows.count { it.restartRequired }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransfersScreen(
    manager: TransferQueue,
    onOpenNavigation: () -> Unit,
    onOpenFile: (TransferTask) -> Unit = {},
) {
    val transfers by manager.transfers.collectAsStateWithLifecycle()
    val paused by manager.isPaused.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(TransferTab.QUEUE) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var batch by remember { mutableStateOf<Batch?>(null) }
    var selected by remember(tab, query) { mutableStateOf(emptySet<String>()) }
    val view = remember(transfers, query) { QueueView(transfers, query) }
    val rows = view[tab]
    val stopping = transfers.any { it.state == TransferState.STOPPING }
    val canResume = transfers.any { it.state == TransferState.PAUSED }
    val canPause = transfers.any { it.state == TransferState.RUNNING || it.state == TransferState.QUEUED }
    val retryable = if (tab == TransferTab.FAILED) rows.filter { it.canRetryFailure } else emptyList()
    val chosen = if (selected.isEmpty()) emptyList() else retryable.filter { it.id in selected }
    LaunchedEffect(chosen.size, selected.size) {
        if (chosen.size != selected.size) selected = chosen.mapTo(hashSetOf()) { it.id }
    }
    val listStates = key(query) { TransferTab.entries.map { rememberLazyListState() } }
    val listState = listStates[tab.ordinal]

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("传输队列", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { NavigationMenuButton(onOpenNavigation) },
            actions = {
                IconButton(onClick = {
                    searching = !searching
                    if (!searching) query = ""
                }) {
                    if (searching) Icon(Icons.Default.Close, "关闭搜索")
                    else Icon(Icons.Default.Search, "搜索任务")
                }
                if (tab == TransferTab.QUEUE && (paused || canPause || canResume || stopping)) {
                    TextButton(
                        onClick = { if (canPause && !paused) manager.pauseAll() else manager.resumeAll() },
                        enabled = !stopping,
                        modifier = Modifier.testTag("queue-pause"),
                    ) { Text(if (canPause && !paused) "暂停队列" else "继续队列") }
                }
            },
        )
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (searching) OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("搜索文件名、路径、站点或错误") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Clear, "清空") }
                },
            )
            QueueTabs(view, tab) { tab = it }
            if (rows.isNotEmpty()) {
                QueueActions(tab, rows, query.isNotBlank(), retryable, chosen, { selected = it }) { action, targets ->
                    batch = Batch(action, tab, targets)
                }
                HorizontalDivider()
            }
            if (tab == TransferTab.QUEUE && paused && transfers.any { it.state == TransferState.RUNNING && !it.resumable }) {
                Text("队列已暂停，正在上传且不支持续传的文件会继续传完。",
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (rows.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center) {
                    Icon(if (query.isNotBlank()) Icons.Default.Search else tab.icon(),
                        null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(when {
                        query.isNotBlank() -> "此分类没有匹配的任务"
                        transfers.isEmpty() -> "还没有传输任务"
                        tab == TransferTab.QUEUE -> "当前没有待传任务"
                        else -> "暂无${tab.label}记录"
                    }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                    when {
                        query.isNotBlank() -> TextButton(onClick = { query = "" }) { Text("清空搜索") }
                        tab == TransferTab.QUEUE && view[TransferTab.FAILED].isNotEmpty() ->
                            TextButton(onClick = { tab = TransferTab.FAILED }) { Text("查看失败任务") }
                        transfers.isEmpty() -> Text("在站点内选择文件上传或下载。", modifier = Modifier.padding(top = 6.dp))
                    }
                }
            } else LazyColumn(
                state = listState, modifier = Modifier.fillMaxSize().testTag("transfer-list"),
                contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rows, key = { it.id }) { task ->
                    if (task.state.isTerminal && task.state != TransferState.FAILED) {
                        HistoryRow(task, manager, onOpenFile)
                    } else TransferRow(task, manager, task.id in selected) {
                        selected = if (it) selected + task.id else selected - task.id
                    }
                }
            }
        }
    }

    batch?.let { request ->
        BatchDialog(request, onDismiss = { batch = null }) { includeRestarts ->
            when (request.action) {
                BatchAction.CANCEL -> manager.cancelAll(request.ids)
                BatchAction.CLEAR -> manager.clearHistory(checkNotNull(request.tab.terminal), request.ids)
                BatchAction.RETRY -> {
                    manager.retryFailed(request.ids, includeRestarts)
                    tab = TransferTab.QUEUE
                    query = ""
                    searching = false
                }
            }
            selected = emptySet()
            batch = null
        }
    }
}

private fun TransferTab.icon() = when (this) {
    TransferTab.QUEUE -> Icons.Default.SwapVert
    TransferTab.FAILED -> Icons.Default.ErrorOutline
    TransferTab.SKIPPED -> Icons.Default.SkipNext
    TransferTab.COMPLETED -> Icons.Default.CheckCircleOutline
    TransferTab.CANCELLED -> Icons.Default.Cancel
}

@Composable
private fun QueueTabs(view: QueueView, current: TransferTab, onChange: (TransferTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        TransferTab.entries.forEach { tab ->
            val selected = tab == current
            val count = view[tab].size
            val tint = when {
                tab == TransferTab.FAILED && count > 0 -> colors.error
                selected -> colors.primary
                else -> colors.onSurfaceVariant
            }
            Column(
                Modifier.weight(1f).selectable(selected, role = Role.Tab) { onChange(tab) }
                    .testTag("queue-tab-${tab.name}").padding(top = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(count.toString(), color = tint, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(tab.label, color = tint, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, modifier = Modifier.padding(bottom = 8.dp))
                if (selected) Box(Modifier.width(32.dp).height(3.dp).background(tint, MaterialTheme.shapes.small))
                else Spacer(Modifier.height(3.dp))
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun QueueActions(
    tab: TransferTab, rows: List<TransferTask>, filtered: Boolean, retryable: List<TransferTask>,
    chosen: List<TransferTask>, select: (Set<String>) -> Unit, request: (BatchAction, List<TransferTask>) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val scope = if (chosen.isNotEmpty()) "所选" else if (filtered) "匹配项" else "全部"
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        when (tab) {
            TransferTab.QUEUE -> {
                val pending = rows.count { it.state == TransferState.QUEUED }
                val active = rows.count { it.state.isActive } - pending
                val held = rows.size - active - pending
                Text("进行中 $active · 排队 $pending" + if (held > 0) " · 暂停或停止 $held" else "",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { request(BatchAction.CANCEL, rows.filter { it.state.canCancel }) },
                    enabled = rows.any { it.state.canCancel }, modifier = Modifier.testTag("queue-cancel-all"),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                ) { Text(if (filtered) "取消匹配项" else "取消全部") }
            }
            TransferTab.FAILED -> {
                val all = chosen.isNotEmpty() && chosen.size == retryable.size
                Row(Modifier.toggleable(all, enabled = retryable.isNotEmpty(), role = Role.Checkbox) {
                    select(if (it) retryable.mapTo(hashSetOf()) { row -> row.id } else emptySet())
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(all, onCheckedChange = null, enabled = retryable.isNotEmpty())
                    Text("全选", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 6.dp))
                }
                Spacer(Modifier.weight(1f))
                val targets = chosen.ifEmpty { retryable }
                FilledTonalButton(
                    onClick = { request(BatchAction.RETRY, targets) }, enabled = targets.isNotEmpty(),
                    modifier = Modifier.testTag("queue-retry-failed"),
                ) { Text("重试$scope (${targets.size})") }
            }
            else -> Text(when (tab) {
                TransferTab.SKIPPED -> "目标已存在，未覆盖"
                TransferTab.COMPLETED -> "共 ${formatSize(rows.sumOf { it.total.coerceAtLeast(0) })}"
                else -> "已取消的传输"
            }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
        if (tab.terminal != null) {
            IconButton(onClick = { request(BatchAction.CLEAR, chosen.ifEmpty { rows }) }) {
                Icon(Icons.Default.DeleteOutline, "清理$scope")
            }
        }
    }
    if (tab == TransferTab.FAILED && rows.size > retryable.size) {
        Text("${rows.size - retryable.size} 项保存结果待核对，已排除在重试范围外。",
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun BatchDialog(batch: Batch, onDismiss: () -> Unit, confirm: (Boolean) -> Unit) {
    val count = batch.ids.size
    val retry = batch.action == BatchAction.RETRY
    var includeRestarts by remember { mutableStateOf(batch.restarts == count) }
    val action = when (batch.action) {
        BatchAction.CANCEL -> "取消传输"
        BatchAction.RETRY -> "开始重试"
        BatchAction.CLEAR -> "清理记录"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(when (batch.action) {
            BatchAction.CANCEL -> "取消 $count 项传输？"
            BatchAction.RETRY -> "重试 $count 项失败任务？"
            BatchAction.CLEAR -> "清理 $count 条${batch.tab.label}记录？"
        }) },
        text = {
            Column {
                Text(when (batch.action) {
                    BatchAction.CANCEL -> "取消后无法继续原进度。正在保存的文件和历史记录会保留。"
                    BatchAction.CLEAR -> if (batch.tab == TransferTab.FAILED)
                        "同时清除本机保留的临时文件，之后无法从断点继续。已保存的文件不会删除。"
                        else "只移除队列记录，已保存的文件不会删除。"
                    BatchAction.RETRY -> "有可用断点的任务会继续传输，普通上传会从头开始。已暂停的其他任务保持暂停。"
                })
                if (retry && batch.restarts > 0) {
                    if (batch.restarts == count) Text("这些任务需要丢弃原断点，从头重试。")
                    else Row(Modifier.toggleable(includeRestarts, role = Role.Checkbox) { includeRestarts = it }
                        .padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(includeRestarts, onCheckedChange = null)
                        Text("同时从头重试其中 ${batch.restarts} 项，丢弃原断点", Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { confirm(includeRestarts) }) {
                Text(if (retry) "$action (${if (includeRestarts) count else count - batch.restarts})" else action)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("返回") } },
    )
}

@Composable
private fun HistoryRow(task: TransferTask, queue: TransferQueue, onOpenFile: (TransferTask) -> Unit) {
    val download = task.direction == TransferDirection.DOWNLOAD
    var expanded by remember { mutableStateOf(false) }
    Card(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().testTag("transfer-${task.displayName}")) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (download) Icons.Default.Download else Icons.Default.Upload,
                if (download) "下载" else "上传", tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f)) {
                Text(task.displayName, style = MaterialTheme.typography.titleSmall,
                    maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
                val size = if (task.total >= 0L) " · ${formatSize(task.total)}" else ""
                Text("${task.siteName}$size", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (download && task.state == TransferState.COMPLETED) {
                TextButton(onClick = { onOpenFile(task) }) { Text("打开") }
            }
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                if (expanded) "收起详情" else "展开详情", modifier = Modifier.padding(end = 8.dp))
        }
        if (expanded) Column(Modifier.padding(horizontal = 16.dp)) {
            Text(task.remotePath, style = MaterialTheme.typography.bodySmall)
            if (task.abandonedRemotePart) {
                Text("可能保留的远端临时文件 ${task.remotePart}", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { queue.remove(task.id) }) { Text("移除记录") }
        }
    }
}

@Composable
private fun TransferRow(
    task: TransferTask, queue: TransferQueue, selected: Boolean, select: (Boolean) -> Unit,
) {
    val download = task.direction == TransferDirection.DOWNLOAD
    val error = task.error
    var confirmCancel by remember(task.state) { mutableStateOf<Boolean?>(null) }
    val waiting = !task.resumable && task.state == TransferState.PAUSED
    var remove by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().testTag("transfer-${task.displayName}")) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (task.canRetryFailure) Checkbox(checked = selected, onCheckedChange = select)
                else Icon(
                    if (download) Icons.Default.Download else Icons.Default.Upload,
                    if (download) "下载" else "上传",
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(Modifier.weight(1f)) {
                    Text(task.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${task.siteName} · ${if (download) "下载" else "上传"} · ${if (task.engine == TransferEngine.SSHJ_UPLOAD) "SSHJ" else "rclone"}",
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(if (waiting) "等待开始" else stateName(task.state), style = MaterialTheme.typography.labelMedium)
            }
            if (task.state.isTerminal) {
                Text(task.remotePath, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            }
            if (task.abandonedRemotePart && task.state.isTerminal) {
                Text("远端临时路径 ${task.remotePart}", style = MaterialTheme.typography.bodySmall)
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
    TransferState.SKIPPED -> "已跳过"
    TransferState.FAILED -> "失败"
    TransferState.CANCELLED -> "已取消"
}
