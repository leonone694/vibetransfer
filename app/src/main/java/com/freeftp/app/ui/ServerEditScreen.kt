package com.freeftp.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeftp.core.Protocol
import com.freeftp.core.WebDavServer
import com.freeftp.core.parseWebDavUrl

/** Create or edit a saved connection. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerEditScreen(
    viewModel: ServerEditViewModel,
    onDone: () -> Unit,
    onOpenNavigation: () -> Unit,
) {
    val form by viewModel.form.collectAsStateWithLifecycle()
    var advanced by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val importKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = ByteArray(128 * 1024)
                    val stream = context.contentResolver.openInputStream(uri) ?: error("无法读取私钥")
                    stream.buffered().use { input ->
                        var size = 0
                        while (size < bytes.size) {
                            val count = input.read(bytes, size, bytes.size - size)
                            if (count < 0) break
                            size += count
                        }
                        check(size < bytes.size) { "私钥文件过大" }
                        String(bytes, 0, size, Charsets.UTF_8)
                    }
                }
            }.onSuccess(viewModel::setPrivateKey)
                .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (form.isNew) "添加站点" else "编辑站点") },
                navigationIcon = {
                    NavigationMenuButton(onOpenNavigation)
                },
                actions = {
                    TextButton(
                        onClick = { if (viewModel.save()) onDone() },
                        modifier = Modifier.testTag("save-server"),
                    ) { Text("保存") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("协议", style = MaterialTheme.typography.labelLarge)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Protocol.entries.forEach { protocol ->
                    FilterChip(
                        selected = form.protocol == protocol,
                        onClick = { viewModel.setProtocol(protocol) },
                        label = { Text(protocol.label) },
                        modifier = Modifier.testTag("protocol-${protocol.name}"),
                    )
                }
            }

            Field("站点名称", form.name, viewModel::setName, "name", error = form.errorFor("name"))
            ProxySetting(form.networkProxy, true) { endpoint ->
                if (form.protocol == Protocol.CLOUD && form.password.isEmpty()) viewModel.wizard.reset()
                viewModel.update { it.copy(networkProxy = endpoint) }
            }
            if (form.protocol == Protocol.CLOUD) {
                CloudSettings(viewModel, form)
            } else {
            if (form.protocol == Protocol.WEBDAV) {
                Field("WebDAV 地址", form.host, viewModel::setHost, "host",
                    keyboardType = KeyboardType.Uri, error = form.errorFor("host"),
                    placeholder = "https://example.com/dav/")
                ChoiceSetting("服务器类型", form.webDavServer, WebDavServer.entries, WebDavServer::label) { server ->
                    viewModel.update { it.copy(webDavServer = server) }
                }
            } else {
                Field("主机", form.host, viewModel::setHost, "host", error = form.errorFor("host"))
                Field(
                    label = "端口",
                    value = form.port,
                    onChange = viewModel::setPort,
                    tag = "port",
                    keyboardType = KeyboardType.Number,
                    error = form.errorFor("port"),
                )
            }
            if (form.protocol == Protocol.SMB) {
                Field("共享名称（可选）", form.smbShare, { share -> viewModel.update { it.copy(smbShare = share) } },
                    "smb-share", error = form.errorFor("smbShare"), placeholder = "留空列出主机上的共享")
                Field("域或工作组（可选）", form.smbDomain, { domain -> viewModel.update { it.copy(smbDomain = domain) } },
                    "smb-domain", placeholder = "WORKGROUP")
            }

            Text("认证方式", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AuthMode.entries.filter { it.isAvailableFor(form.protocol) }.forEach { mode ->
                    FilterChip(
                        selected = form.authMode == mode,
                        onClick = { viewModel.setAuthMode(mode) },
                        label = { Text(if (mode == AuthMode.ANONYMOUS && form.protocol == Protocol.WEBDAV) "无需登录" else mode.label) },
                        enabled = mode.isAvailableFor(form.protocol),
                        modifier = Modifier.testTag("auth-${mode.name}"),
                    )
                }
            }

            if (form.authMode != AuthMode.ANONYMOUS) {
                Field(
                    "用户名",
                    form.username,
                    viewModel::setUsername,
                    "username",
                    error = form.errorFor("username"),
                    placeholder = if (form.protocol == Protocol.SMB) "例如 nasuser" else null,
                )
            }
            if (form.authMode == AuthMode.PASSWORD || form.authMode == AuthMode.KEY) {
                Field(
                    label = if (form.authMode == AuthMode.KEY) "备用密码（可选）" else "密码",
                    value = form.password,
                    onChange = viewModel::setPassword,
                    tag = "password",
                    secret = true,
                )
            }
            if (form.authMode == AuthMode.KEY) {
                TextButton(onClick = { importKey.launch(arrayOf("*/*")) }) { Text("导入私钥文件") }
                Field(
                    "私钥内容",
                    form.privateKey,
                    viewModel::setPrivateKey,
                    "private-key",
                    singleLine = false,
                )
                Field("私钥口令", form.passphrase, viewModel::setPassphrase, "passphrase", secret = true)
            }

            }

            Text("站点选项", style = MaterialTheme.typography.labelLarge)
            Field("起始目录", form.initialPath, viewModel::setInitialPath, "initial-path")

            if (form.protocol == Protocol.SFTP) {
                Toggle("启用 SFTP 上传续传（服务器需支持偏移写入）",
                    form.resumableSftpUploads, viewModel::setResumableSftpUploads, "resume-upload")
            }
            if (form.protocol.isFtpFamily) {
                Toggle(
                    "显示隐藏文件（LIST -a）",
                    form.showHiddenFiles,
                    viewModel::setShowHiddenFiles,
                    "show-hidden",
                )
            }
            if ((form.protocol.encrypted && form.protocol.isFtpFamily) || (form.protocol == Protocol.WEBDAV &&
                    parseWebDavUrl(form.host)?.scheme.equals("https", ignoreCase = true))) {
                Toggle(
                    "接受自签名证书",
                    form.trustAllCertificates,
                    viewModel::setTrustAllCertificates,
                    "trust-cert",
                )
            }
            TextButton(onClick = { advanced = !advanced }) {
                Text(if (advanced) "收起高级选项" else "高级选项")
            }
            if (advanced) ServerConnectionSettings(form, viewModel::update)

        }
    }
}

@Composable
private fun ServerConnectionSettings(form: ServerForm, update: ((ServerForm) -> ServerForm) -> Unit) {
    NumberSetting("连接超时", form.connectTimeoutSeconds, 3..120, "秒", "建立服务器连接的等待时间。", {
        update { form -> form.copy(connectTimeoutSeconds = it) }
    })
    NumberSetting("传输超时", form.dataTimeoutSeconds, 5..600, "秒", "等待数据或响应的时间，限速等待另计。", {
        update { form -> form.copy(dataTimeoutSeconds = it) }
    })
    NumberSetting("rclone 底层尝试次数", form.lowLevelRetries, 1..20, "次", "仅适用于 rclone 支持重试的请求。", {
        update { form -> form.copy(lowLevelRetries = it) }
    })
    if (form.protocol == Protocol.SFTP) {
        SftpConnectionSettings(form, update)
    } else if (form.protocol.isFtpFamily) {
        SwitchSetting("禁用 EPSV", "让 IPv4 FTP 连接使用 PASV。", form.ftpOptions.disableEpsv, { enabled ->
            update { it.copy(ftpOptions = it.ftpOptions.copy(disableEpsv = enabled)) }
        })
        SwitchSetting("禁用 MLSD", "使用 LIST 读取目录。开启 LIST -a 时可配合使用。", form.ftpOptions.disableMlsd, { enabled ->
            update { it.copy(ftpOptions = it.ftpOptions.copy(disableMlsd = enabled)) }
        })
    }
}

@Composable
private fun SftpConnectionSettings(form: ServerForm, update: ((ServerForm) -> ServerForm) -> Unit) {
    val options = form.sftpOptions
    SwitchSetting("rclone 并发读取", "通常能提高下载吞吐。兼容性有问题时可关闭。", options.concurrentReads, { enabled ->
        update { it.copy(sftpOptions = it.sftpOptions.copy(concurrentReads = enabled)) }
    })
    SwitchSetting("rclone 并发写入", "用于支持乱序写入的服务器。rclone serve sftp 的 off 模式保持关闭。",
        options.concurrentWrites, { enabled ->
            update { it.copy(sftpOptions = it.sftpOptions.copy(concurrentWrites = enabled)) }
        })
    SwitchSetting("rclone 读取时使用 FSTAT", "用打开的文件句柄读属性。仅在并发读取开启时生效。", options.useFstat, { enabled ->
        update { it.copy(sftpOptions = it.sftpOptions.copy(useFstat = enabled)) }
    }, enabled = options.concurrentReads)
    SwitchSetting("跳过远端符号链接", "rclone 列目录时跳过符号链接和其他特殊文件。", options.skipSymlinks, { enabled ->
        update { it.copy(sftpOptions = it.sftpOptions.copy(skipSymlinks = enabled)) }
    })
    NumberSetting("rclone SFTP 分块", options.packetKiB, 8..255, "KiB",
        "rclone serve sftp 使用默认 32 KiB。增大前先确认服务器兼容性。", { size ->
            update { it.copy(sftpOptions = it.sftpOptions.copy(packetKiB = size)) }
        })
    NumberSetting("rclone 单文件请求数", options.outstandingRequests, 1..256, "个",
        "同一文件的在途请求上限，适用于 rclone 并发读取或写入。", { count ->
            update { it.copy(sftpOptions = it.sftpOptions.copy(outstandingRequests = count)) }
        })
    if (form.resumableSftpUploads) {
        NumberSetting("SSHJ 上传写入窗口", options.sshjWriteWindow, 1..128, "个",
            "可续传上传的在途写入上限。", { count ->
                update { it.copy(sftpOptions = it.sftpOptions.copy(sshjWriteWindow = count)) }
            })
    }
}

@Composable
internal fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    tag: String,
    keyboardType: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    singleLine: Boolean = true,
    error: String? = null,
    placeholder: String? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            placeholder = placeholder?.let { text -> { Text(text) } },
            singleLine = singleLine,
            isError = error != null,
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("field-$tag"),
        )
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit, tag: String) {
    // The whole row toggles, not just the box: a checkbox on a phone is a small
    // target, and tapping its label doing nothing reads as the app being broken.
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .testTag("toggle-$tag"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}


private val WebDavServer.label: String
    get() = when (this) {
        WebDavServer.GENERIC -> "通用 WebDAV"
        WebDavServer.NEXTCLOUD -> "Nextcloud"
        WebDavServer.OWNCLOUD -> "ownCloud"
        WebDavServer.OWNCLOUD_INFINITE_SCALE -> "ownCloud Infinite Scale"
        WebDavServer.RCLONE -> "rclone"
    }
