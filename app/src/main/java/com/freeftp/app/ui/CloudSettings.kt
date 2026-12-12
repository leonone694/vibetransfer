package com.freeftp.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun CloudSettings(vm: ServerEditViewModel, form: ServerForm) {
    val w = vm.wizard
    val context = LocalContext.current
    val url = w.authUrl
    form.errorFor("cloud")?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (w.error.isNotEmpty()) Text(w.error, color = MaterialTheme.colorScheme.error)
    if (form.password.isNotEmpty()) {
        Text("${form.host} · 已配置")
        if (form.host == "drive") {
            OutlinedButton(onClick = {
                vm.update { it.copy(host = "", username = "", password = "") }
                w.begin("drive", vm, form.password)
            }) { Text("沿用凭据重新配置") }
        }
        OutlinedButton(onClick = {
            w.reset()
            vm.update { it.copy(host = "", username = "", password = "") }
        }) { Text(if (form.host == "drive") "更换凭据或服务" else "重新配置") }
        return
    }
    LaunchedEffect(Unit) { w.load() }
    val provider = w.provider
    if (provider.isNotEmpty()) {
        Text(w.services.firstOrNull { it.id == provider }?.title ?: provider,
            style = MaterialTheme.typography.titleMedium)
    }
    if (w.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        if (url.isNotEmpty()) {
            Text("等待本机授权")
            SelectionContainer {
                Text(url, color = MaterialTheme.colorScheme.primary)
            }
            OutlinedButton(onClick = {
                val clip = ClipData.newPlainText("授权链接", url)
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
            }) { Text("复制授权链接") }
        }
    } else if (provider.isEmpty()) {
        var search by remember { mutableStateOf("") }
        Field("搜索云存储服务", search, { search = it }, "cloud-search")
        val matches = w.services.filter { "${it.id} ${it.title} ${it.description}".contains(search.trim(), true) }
        if (matches.isEmpty()) Text("没有匹配的服务")
        if (w.services.isEmpty()) TextButton(onClick = { w.load() }) { Text("重新加载") }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
            items(matches, key = { it.id }) { service ->
                Row(
                    Modifier.fillMaxWidth().clickable { w.begin(service.id, vm) }
                        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(service.title, Modifier.weight(1f), maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    if (!service.title.equals(service.id, true)) Text(service.id,
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    } else w.question?.let { step ->
        val option = step.getJSONObject("Option")
        val name = option.getString("Name")
        val driveKey = provider == "drive" && name in listOf("client_id", "client_secret")
        val secret = option.optBoolean("IsPassword") || option.optBoolean("Sensitive") ||
            name.contains("secret") || name.contains("token")
        val required = driveKey || option.optBoolean("Required")
        val label = when (name) {
            "client_id" -> "Client ID"
            "client_secret" -> "Client Secret"
            "config_is_local" -> "生成本机授权链接"
            "config_fs_advanced" -> "编辑高级设置"
            else -> name
        }
        var answer by remember(step) { mutableStateOf(if (driveKey) "" else option.optString("DefaultStr")) }
        if (name == "config_is_local") {
            Text("本机授权链接仅在此设备有效")
        } else if (driveKey) {
            Text("请使用自己的 Google 桌面应用 OAuth 凭据。两项均为必填。")
        } else {
            Text(option.optString("Help"), style = MaterialTheme.typography.bodyMedium)
        }
        if (option.optString("Type") == "bool") {
            Row {
                Text(label, Modifier.weight(1f))
                Switch(answer.toBoolean(), { answer = it.toString() })
            }
        } else {
            Field(label, answer, { answer = it }, "cloud-$name", secret = secret,
                keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text)
            option.optJSONArray("Examples")?.let { examples ->
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp)) {
                    items(examples.length()) { i ->
                        val choice = examples.getJSONObject(i)
                        val value = choice.getString("Value")
                        Row(Modifier.fillMaxWidth().clickable { answer = value }
                            .heightIn(min = 48.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(listOf(value, choice.optString("Help")).filter { it.isNotBlank() }.joinToString(" · "))
                        }
                    }
                }
            }
        }
        Button(onClick = { w.next(if (driveKey) answer.trim() else answer, vm) },
            enabled = !required || answer.isNotBlank()) { Text("下一步") }
    }
    if (provider.isNotEmpty()) TextButton(onClick = { w.reset() }) { Text("返回服务列表") }
}
