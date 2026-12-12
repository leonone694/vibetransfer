package com.freeftp.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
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
    fun openBrowser() {
        val uri = Uri.parse(url)
        if (uri.scheme == "http" && uri.host in listOf("127.0.0.1", "localhost")) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                .onFailure { w.error = "无法打开浏览器" }
        }
    }
    LaunchedEffect(url) { if (url.isNotEmpty()) openBrowser() }
    form.errorFor("cloud")?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (w.error.isNotEmpty()) Text(w.error, color = MaterialTheme.colorScheme.error)
    if (form.password.isNotEmpty()) {
        Text("${form.host} · 已配置")
        OutlinedButton(onClick = {
            w.reset()
            vm.update { it.copy(host = "", username = "", password = "") }
        }) { Text("重新配置") }
        return
    }
    LaunchedEffect(Unit) { w.load() }
    val provider = w.provider
    if (provider.isNotEmpty()) {
        Text(w.services.firstOrNull { it.first == provider }?.second ?: provider,
            style = MaterialTheme.typography.titleMedium)
    }
    if (w.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        if (url.isNotEmpty()) {
            Text("等待浏览器授权")
            OutlinedButton(onClick = { openBrowser() }) { Text("重新打开浏览器") }
        }
    } else if (provider.isEmpty()) {
        var search by remember { mutableStateOf("") }
        Field("搜索云存储服务", search, { search = it }, "cloud-search")
        val matches = w.services.filter { "${it.first} ${it.second}".contains(search.trim(), true) }
        if (matches.isEmpty()) Text("没有匹配的服务")
        if (w.services.isEmpty()) TextButton(onClick = { w.load() }) { Text("重新加载") }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
            items(matches) { (name, title) ->
                TextButton(onClick = { w.begin(name, vm) }, modifier = Modifier.fillMaxWidth()) {
                    Text(title, Modifier.weight(1f))
                    Text(name, style = MaterialTheme.typography.labelSmall)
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
            "config_is_local" -> "使用本机浏览器授权"
            "config_fs_advanced" -> "编辑高级设置"
            else -> name
        }
        var answer by remember(step) { mutableStateOf(if (driveKey) "" else option.optString("DefaultStr")) }
        if (driveKey) {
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
                        TextButton(onClick = { answer = value }) {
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
