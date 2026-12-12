package com.freeftp.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.freeftp.core.NetworkProxy

@Composable
internal fun ProxySetting(value: String, site: Boolean, change: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val title = if (site) "站点代理" else "全局代理"
    val summary = when (value) {
        NetworkProxy.GLOBAL -> "跟随全局"
        "" -> "直连"
        else -> "SOCKS5 · $value"
    }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text(title)
        Spacer(Modifier.width(16.dp))
        Text(summary)
    }
    if (!open) return
    var mode by remember(value) { mutableStateOf(if (value == NetworkProxy.GLOBAL || value.isEmpty()) value else "custom") }
    var address by remember(value) { mutableStateOf(if (mode == "custom") value else "") }
    val valid = mode != "custom" || (address.isNotEmpty() && NetworkProxy.valid(address))
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (site) FilterChip(selected = mode == NetworkProxy.GLOBAL,
                    onClick = { mode = NetworkProxy.GLOBAL }, label = { Text("跟随全局") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mode == "", onClick = { mode = "" }, label = { Text("直连") })
                    FilterChip(selected = mode == "custom", onClick = { mode = "custom" }, label = { Text("SOCKS5") })
                }
                if (mode == "custom") Field("代理地址", address, { address = it.trim() }, "proxy",
                    placeholder = "127.0.0.1:1080",
                    error = if (!valid && address.isNotEmpty()) "请输入主机名或 IP 和端口" else null)
            }
        },
        confirmButton = { TextButton(enabled = valid, onClick = {
            change(if (mode == "custom") address else mode)
            open = false
        }) { Text("确定") } },
        dismissButton = { TextButton(onClick = { open = false }) { Text("取消") } },
    )
}
