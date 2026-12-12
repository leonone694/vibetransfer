package com.freeftp.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeftp.core.Protocol
import androidx.compose.ui.text.style.TextOverflow
import com.freeftp.core.ServerProfile

/** The home screen: the list of saved servers. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerListScreen(
    viewModel: ServerListViewModel,
    onOpenNavigation: () -> Unit,
    onAddServer: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTransfers: () -> Unit,
    onEditServer: (String) -> Unit,
    onConnected: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var pendingDelete by remember { mutableStateOf<ServerProfile?>(null) }
    val groups = viewModel.groups.sections(state.profiles)
    val profiles = state.profiles.associateBy { it.id }
    var editing by remember { mutableStateOf<String?>(null) }
    var moving by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    if (editing != null || moving != null) {
        GroupDialog(groups, editing.orEmpty(), moving, deleting, {
            editing = null
            moving = null
            deleting = false
        }, viewModel.groups::save)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Vibetransfer", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { NavigationMenuButton(onOpenNavigation) },
                actions = {
                    IconButton(onClick = { editing = "" }) { Icon(Icons.Default.CreateNewFolder, "新建分组") }
                    IconButton(onClick = onOpenTransfers) { Icon(Icons.Default.SwapVert, "传输队列") }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("settings")) {
                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onAddServer,
                modifier = Modifier.testTag("add-server"),
            ) {
                Icon(Icons.Filled.Add, contentDescription = "添加站点")
            }
        },
    ) { padding ->
        val list = androidx.compose.foundation.lazy.rememberLazyListState()
        val drag = remember(list) { ServerDrag(list) }
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.profiles.isEmpty() && groups.size == 1 -> EmptyState()
                else -> LazyColumn(
                    state = list,
                    modifier = drag.gesture { source, target ->
                        viewModel.groups.save(groups.dropServer(source, target))
                    },
                    contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 96.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    groups.forEachIndexed { index, group ->
                        item(key = "folder:${group.name}") {
                            Row(drag.mark("folder:${group.name}").fillMaxWidth().clickable {
                                viewModel.groups.save(groups.map {
                                    if (it == group) it.copy(folded = !it.folded) else it
                                })
                            }.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (group.folded) Icons.Default.Folder else Icons.Default.FolderOpen,
                                    if (group.folded) "展开" else "折叠", tint = MaterialTheme.colorScheme.primary)
                                Text(group.name.ifEmpty { "全部服务器" }, Modifier.weight(1f).padding(12.dp),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(group.ids.size.toString(), Modifier.padding(end = 12.dp))
                                if (group.name.isNotEmpty()) OrganizeMenu(index - 1, groups.size - 1,
                                    move = { viewModel.groups.save(groups.shift(index, it)) },
                                    edit = { editing = group.name },
                                    delete = { deleting = true; editing = group.name })
                            }
                        }
                        if (!group.folded) items(group.ids.size, key = { "site:${group.ids[it]}:$index" }) { position ->
                            val profile = profiles.getValue(group.ids[position])
                            ServerRow(profile, drag.mark("site:${profile.id}:$index"), onConnect = { viewModel.connect(profile, onConnected) }) {
                                OrganizeMenu(position, group.ids.size, move = { delta ->
                                    viewModel.groups.save(groups.map {
                                        if (it == group) it.copy(ids = it.ids.shift(position, delta)) else it
                                    })
                                }, edit = { onEditServer(profile.id) }, delete = {
                                    if (index == 0) pendingDelete = profile
                                    else viewModel.groups.save(groups.map {
                                        if (it == group) it.copy(ids = it.ids - profile.id) else it
                                    })
                                }, all = index == 0,
                                    relocate = { editing = group.name; moving = profile.id })
                            }
                        }
                    }
                }
            }
            drag.preview(profiles)
        }
    }

    pendingDelete?.let { profile ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete ${profile.name}?") },
            text = { Text("This removes the saved connection from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(profile.id)
                    pendingDelete = null
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun EmptyState() {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("还没有站点", style = MaterialTheme.typography.titleLarge)
        Text(
            "点右下角 + 添加 SFTP、FTP、WebDAV 或 SMB 站点。",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp).testTag("empty-hint"),
        )
    }
}

@Composable
private fun ServerRow(
    profile: ServerProfile,
    modifier: Modifier,
    onConnect: () -> Unit,
    actions: @Composable () -> Unit,
) {
    Card(modifier.fillMaxWidth().clickable(onClick = onConnect).testTag("server-${profile.name}")) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (profile.usesTlsOrSsh) Icons.Filled.Lock else Icons.Filled.Public,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(profile.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${profile.protocol.label} · ${profile.displayAddress}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            actions()
        }
    }
}

val Protocol.label: String
    get() = when (this) {
        Protocol.FTP -> "FTP"
        Protocol.FTPS_EXPLICIT -> "FTPS"
        Protocol.FTPS_IMPLICIT -> "FTPS (implicit)"
        Protocol.SFTP -> "SFTP"
        Protocol.WEBDAV -> "WebDAV"
        Protocol.SMB -> "SMB"
        Protocol.CLOUD -> "云存储"
    }


private val ServerProfile.displayAddress: String
    get() = when (protocol) {
        Protocol.WEBDAV, Protocol.CLOUD -> host
        Protocol.SMB -> "$host:$port/$smbShare"
        else -> "$host:$port"
    }

@Composable
fun ServerConnectionDialogs(viewModel: ServerListViewModel, onConnected: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state.connecting) {
        AlertDialog(
            onDismissRequest = viewModel::cancelConnection,
            title = { Text("正在连接服务器") },
            text = {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.testTag("connecting"))
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::cancelConnection, modifier = Modifier.testTag("cancel-connection")) {
                    Text("取消")
                }
            },
            properties = androidx.compose.ui.window.DialogProperties(
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
            ),
        )
    }
    state.error?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissError,
            title = { Text("连接失败") },
            text = { Text(message, Modifier.testTag("connect-error")) },
            confirmButton = { TextButton(onClick = viewModel::dismissError) { Text("确定") } },
        )
    }
    state.hostKeyPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = viewModel::rejectHostKey,
            title = { Text("验证 SSH 主机指纹") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("首次连接 ${prompt.profile.host}，请核对服务器的主机指纹。")
                    Text(prompt.fingerprint, fontWeight = FontWeight.Bold)
                    Text("确认两端指纹一致后再连接。")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.acceptHostKey(onConnected) },
                    modifier = Modifier.testTag("trust-host-key"),
                ) { Text("信任并连接") }
            },
            dismissButton = { TextButton(onClick = viewModel::rejectHostKey) { Text("取消") } },
        )
    }
}
