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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Vibetransfer", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { NavigationMenuButton(onOpenNavigation) },
                actions = {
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
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.profiles.isEmpty() -> EmptyState()
                else -> LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.profiles, key = { it.id }) { profile ->
                        ServerRow(
                            profile = profile,
                            onConnect = { viewModel.connect(profile, onConnected) },
                            onEdit = { onEditServer(profile.id) },
                            onDelete = { pendingDelete = profile },
                        )
                    }
                }
            }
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
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onConnect).testTag("server-${profile.name}")) {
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
            IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "编辑") }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "删除") }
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
