package com.freeftp.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.DriveFolderUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeftp.app.engine.RcloneCopyMoveKind
import com.freeftp.app.engine.copyMoveDestinationProblem
import com.freeftp.core.RemoteFile
import com.freeftp.core.RemotePath
import com.freeftp.core.permissionsToString
import com.freeftp.app.settings.BrowserLayout
import com.freeftp.app.settings.FileIconColor
import java.text.DateFormat
import java.util.Date

/** The remote file browser. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    onOpenNavigation: () -> Unit,
    navigationOpen: Boolean,
    onDisconnected: () -> Unit,
    onOpenTransfers: () -> Unit,
    onViewFile: (String) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val transfers by viewModel.transfers.transfers.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbars = remember { SnackbarHostState() }

    var showCreateFolder by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<RemoteFile?>(null) }
    var deleting by remember { mutableStateOf<RemoteFile?>(null) }
    var showActions by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { viewModel.chooseFolder(context, it) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.upload(context, it) }
    }

    // Back walks up the remote tree and only leaves the server once there is nowhere
    // left to go up to. Dropping the connection on the first back press — which is what
    // navigation would do by default — throws away the session for a mis-tap, and
    // leaves the sockets open behind it.
    val goBack: () -> Unit = {
        if (state.path != RemotePath.ROOT) {
            viewModel.navigateUp()
        } else {
            viewModel.disconnect()
            onDisconnected()
        }
    }

    BackHandler(enabled = !navigationOpen, onBack = goBack)

    LaunchedEffect(state.sessionEnded) {
        if (state.sessionEnded) onDisconnected()
    }

    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbars.showSnackbar(it)
            viewModel.dismissNotice()
        }
    }

    val active = transfers.count { it.state.isActive }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            if (state.selectionMode) {
                SelectionBar(
                    count = state.selected.size,
                    onClose = viewModel::clearSelection,
                    onSelectAll = viewModel::selectAll,
                    onViewSize = viewModel::viewSelectionSize,
                    onDownload = viewModel::downloadSelected,
                    onCopy = viewModel::copySelected,
                    onMove = viewModel::moveSelected,
                    onDelete = viewModel::deleteSelected,
                )
                return@Scaffold
            }
            TopAppBar(
                title = {
                    Column {
                        Text(state.serverName, style = MaterialTheme.typography.titleMedium)
                        Text(
                            state.path,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("current-path"),
                        )
                    }
                },
                navigationIcon = {
                    NavigationMenuButton(onOpenNavigation)
                },
                actions = {
                    IconButton(onClick = viewModel::refresh, modifier = Modifier.testTag("refresh")) {
                        Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                    }
                    IconButton(onClick = onOpenTransfers, modifier = Modifier.testTag("transfers")) {
                        BadgedBox(badge = { if (active > 0) Badge { Text("$active") } }) {
                            Icon(Icons.Filled.SwapVert, contentDescription = "传输队列")
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { showOverflow = true },
                            modifier = Modifier.testTag("overflow"),
                        ) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "更多选项")
                        }
                        DropdownMenu(
                            expanded = showOverflow,
                            onDismissRequest = { showOverflow = false },
                        ) {
                            val isStartFolder = state.path == state.startPath
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (isStartFolder) {
                                            "当前已是起始目录"
                                        } else {
                                            "设为起始目录"
                                        }
                                    )
                                },
                                leadingIcon = { Icon(Icons.Filled.Home, contentDescription = null) },
                                trailingIcon = {
                                    if (isStartFolder) {
                                        Icon(Icons.Filled.Check, contentDescription = null)
                                    }
                                },
                                enabled = !isStartFolder,
                                onClick = {
                                    showOverflow = false
                                    viewModel.useCurrentFolderAsStart()
                                },
                                modifier = Modifier.testTag("menu-start-folder"),
                            )
                            DropdownMenuItem(
                                text = { Text("下载当前目录内容") },
                                leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                                enabled = !state.showingShares && state.entries.isNotEmpty(),
                                onClick = {
                                    showOverflow = false
                                    viewModel.downloadAll()
                                },
                                modifier = Modifier.testTag("menu-download-all"),
                            )
                            DropdownMenuItem(
                                text = { Text("多选") },
                                leadingIcon = { Icon(Icons.Filled.Checklist, contentDescription = null) },
                                enabled = !state.showingShares && state.entries.isNotEmpty(),
                                onClick = {
                                    showOverflow = false
                                    viewModel.selectAll()
                                },
                                modifier = Modifier.testTag("menu-select"),
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("断开连接") },
                                leadingIcon = {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Logout,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showOverflow = false
                                    viewModel.disconnect()
                                    onDisconnected()
                                },
                                modifier = Modifier.testTag("menu-disconnect"),
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (state.showingShares) return@Scaffold
            Box {
                FloatingActionButton(
                    onClick = { showActions = true },
                    modifier = Modifier.testTag("browser-actions"),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "文件操作")
                }
                DropdownMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
                    DropdownMenuItem(
                        text = { Text("上传文件") },
                        leadingIcon = { Icon(Icons.Filled.Upload, contentDescription = null) },
                        onClick = {
                            showActions = false
                            picker.launch(arrayOf("*/*"))
                        },
                        modifier = Modifier.testTag("action-upload"),
                    )
                    DropdownMenuItem(
                        text = { Text("上传文件夹") },
                        leadingIcon = { Icon(Icons.Filled.DriveFolderUpload, null) },
                        onClick = {
                            showActions = false
                            folderPicker.launch(null)
                        },
                        modifier = Modifier.testTag("action-upload-folder"),
                    )
                    DropdownMenuItem(
                        text = { Text("新建文件夹") },
                        leadingIcon = { Icon(Icons.Filled.CreateNewFolder, contentDescription = null) },
                        onClick = {
                            showActions = false
                            showCreateFolder = true
                        },
                        modifier = Modifier.testTag("action-new-folder"),
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val counts = directoryContentCounts(state.entries)
            BrowserDisplayBar(
                sort = preferences.browserSort,
                layout = preferences.browserLayout,
                showDotfiles = preferences.showDotfiles,
                folderCount = counts.folders,
                fileCount = counts.files,
                hiddenCount = state.hiddenCount,
                onSort = viewModel::setSort,
                onToggleDotfiles = viewModel::toggleDotfiles,
                onToggleLayout = viewModel::toggleLayout,
            )
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("loading"))
            if (state.entries.isEmpty() && !state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (state.showingShares && state.hiddenCount == 0) "没有可见共享"
                        else if (state.hiddenCount == 0) "当前文件夹为空" else "当前目录只有隐藏的点号文件",
                        modifier = Modifier.testTag("empty-folder"),
                    )
                }
            } else {
                val grid = preferences.browserLayout == BrowserLayout.GRID
                val item: @Composable (RemoteFile) -> Unit = { entry ->
                    BrowserFileItem(
                        entry = entry,
                        grid = grid,
                        folderColor = preferences.folderColor,
                        fileColor = preferences.fileColor,
                        showingShares = state.showingShares,
                        selectionMode = state.selectionMode,
                        selected = entry.path in state.selected,
                        onOpen = { viewModel.open(entry) },
                        onView = { onViewFile(entry.path) },
                        onToggleSelected = { viewModel.toggleSelection(entry) },
                        onDownload = { viewModel.download(entry) },
                        onDetails = { viewModel.viewDetails(entry) },
                        onCopy = { viewModel.copy(entry) },
                        onMove = { viewModel.move(entry) },
                        onRename = { renaming = entry },
                        onDelete = { deleting = entry },
                    )
                }
                if (grid) {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(116.dp),
                        modifier = Modifier.fillMaxWidth().testTag("file-grid"),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 88.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.entries.size, key = { i -> "$i:${state.entries[i].path}" }) { item(state.entries[it]) }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 88.dp),
                        modifier = Modifier.testTag("file-list"),
                    ) {
                        items(state.entries.size, key = { i -> "$i:${state.entries[i].path}" }) {
                            item(state.entries[it])
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }

    state.busyMessage?.let { message ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("请稍候") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text(message, Modifier.padding(start = 16.dp).testTag("busy"))
                }
            },
            confirmButton = {},
        )
    }

    state.folderUpload?.let { plan ->
        AlertDialog(
            onDismissRequest = viewModel::dismissFolder,
            title = { Text("上传文件夹？") },
            text = { Text("${plan.files.size} 个文件 · ${plan.directories.size} 个目录\n\n${state.serverName}\n${plan.directories.first()}\n\n同名文件不会覆盖。") },
            confirmButton = { TextButton(onClick = viewModel::confirmFolder) { Text("上传") } },
            dismissButton = { TextButton(onClick = viewModel::dismissFolder) { Text("取消") } },
        )
    }
    state.pendingBulk?.let { pending -> BulkConfirmDialog(pending, viewModel) }
    state.details?.let { details -> EntryDetailsDialog(details, viewModel::dismissDetails) }
    state.selectionSummary?.let { summary ->
        SelectionSizeDialog(summary, viewModel::dismissSelectionSummary)
    }
    state.destinationPicker?.let { picker ->
        DestinationPickerDialog(picker, viewModel)
    }
    state.copyMoveProgress?.let { progress ->
        CopyMoveProgressDialog(progress, viewModel::dismissCopyMoveProgress)
    }

    state.error?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissError,
            title = { Text("操作失败") },
            text = { Text(message, Modifier.testTag("browser-error")) },
            confirmButton = { TextButton(onClick = viewModel::dismissError) { Text("OK") } },
        )
    }

    if (showCreateFolder) {
        TextPromptDialog(
            title = "新建文件夹",
            label = "文件夹名",
            tag = "new-folder-name",
            onDismiss = { showCreateFolder = false },
            onConfirm = {
                viewModel.createDirectory(it)
                showCreateFolder = false
            },
        )
    }

    renaming?.let { entry ->
        TextPromptDialog(
            title = "Rename ${entry.name}",
            label = "新名称",
            initial = entry.name,
            tag = "rename-name",
            onDismiss = { renaming = null },
            onConfirm = {
                viewModel.rename(entry, it)
                renaming = null
            },
        )
    }

    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${entry.name}?") },
            text = {
                Text(
                    if (entry.isDirectory) {
                        "This deletes the folder and everything inside it on the server."
                    } else {
                        "This deletes the file on the server."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.delete(entry)
                        deleting = null
                    },
                    modifier = Modifier.testTag("confirm-delete"),
                ) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowserFileItem(
    entry: RemoteFile,
    grid: Boolean,
    folderColor: FileIconColor,
    fileColor: FileIconColor,
    showingShares: Boolean,
    selectionMode: Boolean,
    selected: Boolean,
    onOpen: () -> Unit,
    onView: () -> Unit,
    onToggleSelected: () -> Unit,
    onDownload: () -> Unit,
    onDetails: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val modifier = Modifier
        .background(when {
            selected -> MaterialTheme.colorScheme.secondaryContainer
            grid -> MaterialTheme.colorScheme.surfaceContainer
            else -> Color.Transparent
        })
        .combinedClickable(
            onClick = {
                when {
                    selectionMode -> onToggleSelected()
                    entry.isDirectory -> onOpen()
                    else -> onView()
                }
            },
            onLongClick = if (showingShares) null else onToggleSelected,
        )
        .testTag("entry-${entry.name}")
    val actions: @Composable () -> Unit = {
        if (selectionMode) {
            Checkbox(
                checked = selected, onCheckedChange = { onToggleSelected() },
                modifier = Modifier.testTag("check-${entry.name}"),
            )
        } else {
            if (!showingShares) {
                FileActions(entry, onView, onDownload, onDetails, onCopy, onMove, onRename, onDelete)
            }
        }
    }

    if (grid) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)).then(modifier)) {
            Column(
                Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 7.dp).padding(top = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BrowserFileIcon(entry, folderColor, fileColor, 36.dp)
                Text(
                    entry.name,
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.align(Alignment.TopEnd)) { actions() }
        }
    } else {
        Row(
            Modifier.fillMaxWidth().then(modifier).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrowserFileIcon(entry, folderColor, fileColor, 26.dp)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(entry.name, style = MaterialTheme.typography.bodyLarge)
                val details = fileDetails(entry)
                if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodySmall)
            }
            actions()
        }
    }
}

private fun fileDetails(entry: RemoteFile): String = buildString {
    if (!entry.isDirectory && entry.size >= 0) append(formatSize(entry.size))
    entry.modifiedEpochMillis?.let {
        if (isNotEmpty()) append(" · ")
        append(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)))
    }
}

@Composable
private fun FileActions(
    entry: RemoteFile,
    onView: () -> Unit,
    onDownload: () -> Unit,
    onDetails: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "${entry.name} 的操作")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (!entry.isDirectory) {
                DropdownMenuItem(
                    text = { Text("预览") }, onClick = { open = false; onView() },
                    modifier = Modifier.testTag("menu-view"),
                )
            }
            DropdownMenuItem(
                text = { Text("详细信息") }, onClick = { open = false; onDetails() },
                leadingIcon = { Icon(Icons.Filled.Info, contentDescription = null) },
                modifier = Modifier.testTag("menu-details"),
            )
            DropdownMenuItem(
                text = { Text("复制") }, onClick = { open = false; onCopy() },
                leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                modifier = Modifier.testTag("menu-copy"),
            )
            DropdownMenuItem(
                text = { Text("移动") }, onClick = { open = false; onMove() },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null) },
                modifier = Modifier.testTag("menu-move"),
            )
            DropdownMenuItem(
                text = { Text(if (entry.isDirectory) "下载文件夹" else "下载") },
                onClick = { open = false; onDownload() }, modifier = Modifier.testTag("menu-download"),
            )
            DropdownMenuItem(
                text = { Text("重命名") }, onClick = { open = false; onRename() },
                modifier = Modifier.testTag("menu-rename"),
            )
            DropdownMenuItem(
                text = { Text("删除") }, onClick = { open = false; onDelete() },
                modifier = Modifier.testTag("menu-delete"),
            )
        }
    }
}

/** The top bar while items are selected. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(
    count: Int,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onViewSize: () -> Unit,
    onDownload: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
) {
    var showMore by remember { mutableStateOf(false) }
    TopAppBar(
        title = { Text("已选 $count", modifier = Modifier.testTag("selection-count")) },
        navigationIcon = {
            IconButton(onClick = onClose, modifier = Modifier.testTag("close-selection")) {
                Icon(Icons.Filled.Close, contentDescription = "清除选择")
            }
        },
        actions = {
            IconButton(onClick = onSelectAll, modifier = Modifier.testTag("select-all")) {
                Icon(Icons.Filled.SelectAll, contentDescription = "全选")
            }
            IconButton(onClick = onViewSize, modifier = Modifier.testTag("selection-size")) {
                Icon(Icons.Filled.Info, contentDescription = "查看所选内容总大小")
            }
            IconButton(onClick = onDownload, modifier = Modifier.testTag("download-selected")) {
                Icon(Icons.Filled.Download, contentDescription = "下载所选文件")
            }
            Box {
                IconButton(onClick = { showMore = true }, modifier = Modifier.testTag("selection-more")) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "更多批量操作")
                }
                DropdownMenu(expanded = showMore, onDismissRequest = { showMore = false }) {
                    DropdownMenuItem(
                        text = { Text("复制所选") },
                        leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                        onClick = { showMore = false; onCopy() },
                        modifier = Modifier.testTag("copy-selected"),
                    )
                    DropdownMenuItem(
                        text = { Text("移动所选") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = null) },
                        onClick = { showMore = false; onMove() },
                        modifier = Modifier.testTag("move-selected"),
                    )
                    DropdownMenuItem(
                        text = { Text("删除所选") },
                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                        onClick = { showMore = false; onDelete() },
                        modifier = Modifier.testTag("delete-selected"),
                    )
                }
            }
        },
    )
}

@Composable
private fun DestinationPickerDialog(picker: DestinationPickerState, viewModel: BrowserViewModel) {
    val kindLabel = if (picker.kind == RcloneCopyMoveKind.COPY) "复制" else "移动"
    val problem = copyMoveDestinationProblem(picker.entries, picker.path)
    AlertDialog(
        onDismissRequest = viewModel::dismissDestinationPicker,
        title = { Text("${kindLabel}到…") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("已选 ${picker.entries.size} 个项目")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = viewModel::navigateDestinationUp,
                        enabled = picker.path != RemotePath.ROOT && !picker.loading,
                        modifier = Modifier.testTag("destination-up"),
                    ) {
                        Icon(Icons.Filled.ArrowUpward, contentDescription = "上一级")
                    }
                    Text(
                        picker.path,
                        modifier = Modifier.weight(1f).testTag("destination-path"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (picker.loading) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("destination-loading"))
                } else if (picker.error != null) {
                    Text(
                        picker.error,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("destination-error"),
                    )
                } else if (picker.directories.isEmpty()) {
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 64.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "没有子文件夹",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("destination-empty"),
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).testTag("destination-list"),
                    ) {
                        items(picker.directories, key = { it.path }) { directory ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.openDestination(directory.path) }
                                    .padding(vertical = 10.dp)
                                    .testTag("destination-${directory.name}"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Filled.Folder,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    directory.name,
                                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                        }
                    }
                }
                problem?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("destination-problem"),
                    )
                }
                Text(
                    "不会覆盖已有文件。${kindLabel}操作在此弹窗中执行，不进入传输列表。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = viewModel::confirmDestination,
                enabled = !picker.loading && picker.error == null && problem == null,
                modifier = Modifier.testTag("destination-confirm"),
            ) { Text("${kindLabel}到这里") }
        },
        dismissButton = {
            TextButton(onClick = viewModel::dismissDestinationPicker) { Text("取消") }
        },
    )
}

@Composable
private fun CopyMoveProgressDialog(progress: CopyMoveProgressState, onDismiss: () -> Unit) {
    val kindLabel = if (progress.kind == RcloneCopyMoveKind.COPY) "复制" else "移动"
    val title = when {
        progress.finished && progress.succeeded -> "${kindLabel}完成"
        progress.finished -> "${kindLabel}失败"
        else -> "正在${kindLabel}…"
    }
    AlertDialog(
        onDismissRequest = { if (progress.finished) onDismiss() },
        title = { Text(title, modifier = Modifier.testTag("copy-move-title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "目标：${progress.destination}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("copy-move-destination"),
                )
                val fraction = progress.progressFraction
                if (fraction == null) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().testTag("copy-move-progress"),
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().testTag("copy-move-progress"),
                    )
                }
                if (progress.totalBytes > 0L) {
                    Text(
                        "${formatSize(progress.completedBytes)} / ${formatSize(progress.totalBytes)}",
                        modifier = Modifier.testTag("copy-move-bytes"),
                    )
                } else if (progress.completedBytes > 0L) {
                    Text(
                        formatSize(progress.completedBytes),
                        modifier = Modifier.testTag("copy-move-bytes"),
                    )
                }
                if (!progress.finished) {
                    progress.currentEntry?.let {
                        Text("当前项目：$it", style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        "已处理 ${progress.completedEntries} / ${progress.totalEntries} 个项目",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (progress.speedBytesPerSecond > 0L) {
                        val eta = progress.etaSeconds?.takeIf { it > 0 }?.let { " · 剩余 ${formatDuration(it)}" }.orEmpty()
                        Text(
                            "${formatSize(progress.speedBytesPerSecond)}/s$eta",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "此操作直接通过 rclone 执行，不会加入传输列表，也不支持暂停。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (progress.error != null) {
                    Text(
                        progress.error,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("copy-move-error"),
                    )
                } else {
                    Text(
                        "已完成 ${progress.totalEntries} 个项目的${kindLabel}。",
                        modifier = Modifier.testTag("copy-move-done"),
                    )
                }
            }
        },
        confirmButton = {
            if (progress.finished) {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("copy-move-close")) {
                    Text("关闭")
                }
            }
        },
    )
}

@Composable
private fun EntryDetailsDialog(details: RemoteEntryDetails, onDismiss: () -> Unit) {
    val entry = details.entry
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (entry.isDirectory) "文件夹详细信息" else "文件详细信息") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DetailRow("名称", entry.name)
                DetailRow(
                    "类型",
                    when {
                        entry.isSymlink && entry.isDirectory -> "符号链接（文件夹）"
                        entry.isSymlink -> "符号链接（文件）"
                        entry.isDirectory -> "文件夹"
                        else -> "文件"
                    },
                )
                if (!entry.isDirectory && entry.size >= 0) {
                    DetailRow("大小", formatSize(entry.size), "details-size")
                }
                details.scan?.let { scan ->
                    DetailRow("包含文件夹", "${scan.directoryCount} 个", "details-folders")
                    DetailRow("包含文件", "${scan.fileCount} 个", "details-files")
                    DetailRow("总大小", formatSize(scan.totalBytes.coerceAtLeast(0)), "details-total-size")
                    if (scan.truncated) {
                        Text(
                            "内容较多，统计在达到扫描上限后停止，实际数量与大小可能更大。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("details-truncated"),
                        )
                    }
                    if (scan.skippedSymlinks > 0) {
                        Text(
                            "有 ${scan.skippedSymlinks} 个目录符号链接未跟随统计。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                entry.modifiedEpochMillis?.let {
                    DetailRow("修改时间", formatTimestamp(it))
                }
                entry.mimeType?.let { DetailRow("MIME 类型", it) }
                entry.permissions?.let { DetailRow("权限", permissionsToString(it)) }
                entry.owner?.let { DetailRow("所有者", it) }
                entry.group?.let { DetailRow("所属组", it) }
                entry.symlinkTarget?.let { DetailRow("链接目标", it) }
                DetailRow("完整路径", entry.path)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("details-close")) { Text("关闭") }
        },
    )
}

@Composable
private fun DetailRow(label: String, value: String, tag: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = if (tag == null) Modifier else Modifier.testTag(tag),
        )
    }
}

@Composable
private fun SelectionSizeDialog(summary: SelectionSizeSummary, onDismiss: () -> Unit) {
    val scan = summary.scan
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("所选内容总大小") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("已选 ${summary.selectedItemCount} 个项目")
                Text(
                    "${scan.directoryCount} 个子文件夹 · ${scan.fileCount} 个文件",
                    modifier = Modifier.testTag("selection-size-counts"),
                )
                Text(
                    formatSize(scan.totalBytes.coerceAtLeast(0)),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.testTag("selection-total-size"),
                )
                if (scan.truncated) {
                    Text(
                        "所选内容超过扫描上限，实际数量与总大小可能更大。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("selection-size-truncated"),
                    )
                }
                if (scan.skippedSymlinks > 0) {
                    Text(
                        "有 ${scan.skippedSymlinks} 个目录符号链接未跟随统计。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("selection-size-close")) { Text("关闭") }
        },
    )
}

/**
 * The guard rail for bulk actions.
 *
 * Downloading only asks when the job is large; deleting always asks, because a remote
 * server has no recycle bin to retrieve it from.
 */
@Composable
private fun BulkConfirmDialog(pending: PendingBulkAction, viewModel: BrowserViewModel) {
    val downloading = pending.kind == PendingBulkAction.Kind.DOWNLOAD
    val items = "${pending.fileCount} " + if (pending.fileCount == 1) "item" else "items"
    AlertDialog(
        onDismissRequest = viewModel::dismissBulk,
        title = { Text(if (downloading) "Download $items?" else "Delete $items?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (downloading) {
                        "This will transfer $items totalling ${formatSize(pending.totalBytes)}."
                    } else {
                        "This permanently deletes $items on the server, including everything " +
                            "inside any folders. It cannot be undone."
                    },
                    modifier = Modifier.testTag("bulk-detail"),
                )
                if (pending.truncated) {
                    Text(
                        "The folder is larger than Vibetransfer scanned, so the real total is " +
                            "higher than this.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("bulk-truncated"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = viewModel::confirmBulk,
                modifier = Modifier.testTag("bulk-confirm"),
            ) { Text(if (downloading) "下载" else "删除") }
        },
        dismissButton = { TextButton(onClick = viewModel::dismissBulk) { Text("取消") } },
    )
}

@Composable
private fun TextPromptDialog(
    title: String,
    label: String,
    tag: String,
    initial: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("field-$tag"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (value.isNotBlank()) onConfirm(value.trim()) },
                modifier = Modifier.testTag("confirm-$tag"),
            ) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** Human-readable byte counts, in the 1024-based units file managers use. */
fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble() / 1024
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
}

private fun formatTimestamp(epochMillis: Long): String = DateFormat
    .getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    .format(Date(epochMillis))

private fun formatDuration(seconds: Long): String {
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val remaining = seconds % 60
    return when {
        hours > 0 -> "${hours}小时${minutes}分"
        minutes > 0 -> "${minutes}分${remaining}秒"
        else -> "${remaining}秒"
    }
}
