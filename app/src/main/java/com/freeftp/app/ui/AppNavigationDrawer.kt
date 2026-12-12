package com.freeftp.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.freeftp.core.ServerProfile

@Composable
fun AppNavigationDrawer(
    profiles: List<ServerProfile>,
    currentProfile: ServerProfile?,
    currentRoute: String?,
    onHome: () -> Unit,
    onTransfers: () -> Unit,
    onSettings: () -> Unit,
    onAddServer: () -> Unit,
    onServer: (ServerProfile) -> Unit,
) {
    ModalDrawerSheet {
        LazyColumn(Modifier.testTag("navigation-drawer")) {
            item {
                Text("Vibetransfer", Modifier.padding(24.dp), style = MaterialTheme.typography.titleLarge)
                NavigationDrawerItem(
                    label = { Text("主界面") },
                    icon = { Icon(Icons.Default.Home, null) },
                    selected = currentRoute == "servers",
                    onClick = onHome,
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding).testTag("nav-home"),
                )
                NavigationDrawerItem(
                    label = { Text("传输队列") },
                    icon = { Icon(Icons.Default.SwapVert, null) },
                    selected = currentRoute == "transfers",
                    onClick = onTransfers,
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding).testTag("nav-transfers"),
                )
                NavigationDrawerItem(
                    label = { Text("设置") },
                    icon = { Icon(Icons.Default.Settings, null) },
                    selected = currentRoute == "settings",
                    onClick = onSettings,
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding).testTag("nav-settings"),
                )
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Text("服务器", Modifier.padding(horizontal = 28.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
            }
            items(profiles, key = { it.id }) { profile ->
                NavigationDrawerItem(
                    label = {
                        Column(Modifier.fillMaxWidth()) {
                            Text(profile.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${profile.protocol.label} · ${profile.host}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    icon = { Icon(Icons.Default.Dns, null) },
                    badge = { if (profile.id == currentProfile?.id) Text("已连接") },
                    selected = profile.id == currentProfile?.id &&
                        (currentRoute == "browse" || currentRoute?.startsWith("viewer") == true),
                    onClick = { onServer(profile) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding).testTag("nav-server-${profile.name}"),
                )
            }
            item {
                NavigationDrawerItem(
                    label = { Text("添加服务器") },
                    icon = { Icon(Icons.Default.Add, null) },
                    selected = false,
                    onClick = onAddServer,
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding).testTag("nav-add-server"),
                )
            }
        }
    }
}
