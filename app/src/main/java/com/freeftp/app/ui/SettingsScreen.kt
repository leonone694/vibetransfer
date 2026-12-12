package com.freeftp.app.ui

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeftp.app.BuildConfig
import com.freeftp.app.settings.AppSettings
import com.freeftp.app.settings.AppSettingsStore
import com.freeftp.app.settings.AppTheme
import com.freeftp.app.settings.FileIconColor
import com.freeftp.core.RemoteFile
import com.freeftp.app.storage.DownloadLocationStore

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    downloads: DownloadLocationStore,
    store: AppSettingsStore,
    engineVersion: suspend () -> String,
    onOpenNavigation: () -> Unit,
) {
    val context = LocalContext.current
    val settings by store.settings.collectAsStateWithLifecycle()
    var revision by remember { mutableIntStateOf(0) }
    var version by remember { mutableStateOf("正在读取引擎版本…") }
    var reset by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        version = runCatching { engineVersion() }.getOrElse { "引擎无法启动：${it.message}" }
    }
    val description = remember(revision) { downloads.describe() }
    val lostAccess = remember(revision) { downloads.hasLostAccess }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { downloads.useUserFolder(uri) }
                .onSuccess { revision++ }
                .onFailure { Toast.makeText(context, "无法使用所选目录", Toast.LENGTH_LONG).show() }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    NavigationMenuButton(onOpenNavigation)
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            SettingSection("存储")
            val folder = if (lostAccess) "$description · 之前选择的文件夹已不可用" else description
            SettingRow("下载目录", folder) { pickFolder.launch(null) }
            TextButton(
                onClick = { downloads.useDefault(); revision++ },
                modifier = Modifier.padding(horizontal = 8.dp),
            ) { Text("使用默认目录") }

            HorizontalDivider()
            SettingSection("网络代理")
            ProxySetting(settings.networkProxy, false) { endpoint ->
                store.update { it.copy(networkProxy = endpoint) }
            }
            SettingSection("传输与队列")
            NumberSetting(
                "同时传输的任务数", settings.parallelTasks, 1..64, "项",
                "并发越高，内存和网络占用越大。",
                { value -> store.update { it.copy(parallelTasks = value) } }, zeroMeansUnlimited = false,
            )
            NumberSetting(
                "下载限速", settings.downloadKiBPerSecond, 0..AppSettingsStore.MAX_RATE, "KiB/s",
                "每个下载任务的上限，下次开始或继续时生效。",
                { value -> store.update { it.copy(downloadKiBPerSecond = value) } }, zeroMeansUnlimited = true,
            )
            NumberSetting(
                "上传限速", settings.uploadKiBPerSecond, 0..AppSettingsStore.MAX_RATE, "KiB/s",
                "适用于 rclone 和 SSHJ，下次开始或继续时生效。",
                { value -> store.update { it.copy(uploadKiBPerSecond = value) } }, zeroMeansUnlimited = true,
            )
            SwitchSetting("添加任务后自动开始", "关闭后，可在队列里手动启动新任务。", settings.startOnEnqueue, { enabled ->
                store.update { it.copy(startOnEnqueue = enabled) }
            })
            SwitchSetting("失败时暂停排队任务", "已在传输的任务可以继续，等待中的任务需要手动启动。", settings.holdQueueOnFailure, { enabled ->
                store.update { it.copy(holdQueueOnFailure = enabled) }
            })
            SwitchSetting("传输时保持屏幕常亮", "Vibetransfer 显示在前台且有任务运行时生效。", settings.keepScreenOn, { enabled ->
                store.update { it.copy(keepScreenOn = enabled) }
            })
            SettingRow("传输通知", "在 Android 设置中管理应用通知。") {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }

            HorizontalDivider()
            SettingSection("外观")
            ChoiceSetting("文件夹图标颜色", settings.folderColor, FileIconColor.entries, FileIconColor::label,
                leading = { Icon(Icons.Default.Folder, null, Modifier.size(24.dp), tint = it.tint()) }) { color ->
                store.update { it.copy(folderColor = color) }
            }
            ChoiceSetting("文件图标颜色", settings.fileColor, FileIconColor.entries, FileIconColor::label,
                leading = { color ->
                    BrowserFileIcon(RemoteFile("/file", isDirectory = false), settings.folderColor, color, 24.dp)
                }) { color ->
                store.update { it.copy(fileColor = color) }
            }
            ChoiceSetting("主题", settings.theme, AppTheme.entries, AppTheme::label) { theme ->
                store.update { it.copy(theme = theme) }
            }

            HorizontalDivider()
            SettingSection("关于")
            Text("Vibetransfer ${BuildConfig.VERSION_NAME} · $version", style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp))
            TextButton(onClick = { reset = true }, modifier = Modifier.padding(horizontal = 8.dp)) { Text("恢复全局选项默认值") }
        }
    }
    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("恢复全局选项默认值？") },
        text = { Text("会重置队列、限速、浏览和外观选项。下载目录在存储选项中单独设置。") },
        confirmButton = { TextButton(onClick = { store.update { AppSettings() }; reset = false }) { Text("恢复") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("取消") } },
    )
}
