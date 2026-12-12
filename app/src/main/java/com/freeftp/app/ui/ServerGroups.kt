package com.freeftp.app.ui

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.freeftp.core.ServerProfile
import org.json.JSONArray
import org.json.JSONObject

data class ServerGroup(val name: String, val ids: List<String> = emptyList(), val folded: Boolean = false)

class ServerGroups(context: Context) {
    private val prefs = context.getSharedPreferences("server-groups", Context.MODE_PRIVATE)
    private var saved by mutableStateOf(runCatching {
        val array = JSONArray(prefs.getString("groups", "[]"))
        List(array.length()) { i ->
            val row = array.getJSONObject(i)
            val ids = row.getJSONArray("ids")
            ServerGroup(row.getString("name"), List(ids.length()) { ids.getString(it) }, row.optBoolean("folded"))
        }
    }.getOrDefault(emptyList()))

    private var recent by mutableStateOf(prefs.getString("recent", "").orEmpty().split(',').filter(String::isNotBlank))

    fun visited(id: String) {
        recent = listOf(id) + (recent - id)
        prefs.edit().putString("recent", recent.joinToString(",")).apply()
    }

    fun sections(profiles: List<ServerProfile>): List<ServerGroup> {
        val ids = profiles.mapTo(linkedSetOf()) { it.id }
        val root = saved.firstOrNull { it.name.isEmpty() }
        val order = (saved.flatMap { it.ids } + ids).filter { it in ids }.distinct()
        val folders = saved.filter { it.name.isNotEmpty() }.map { it.copy(ids = it.ids.filter(ids::contains)) }
        return listOf(ServerGroup("", order, saved.firstOrNull() == root && root?.folded == true)) + folders
    }

    fun ordered(profiles: List<ServerProfile>): List<ServerProfile> {
        val byId = profiles.associateBy { it.id }
        return (recent + sections(profiles).first().ids).distinct().mapNotNull(byId::get)
    }

    fun save(groups: List<ServerGroup>) {
        val data = JSONArray()
        groups.forEach {
            data.put(JSONObject().put("name", it.name).put("folded", it.folded).put("ids", JSONArray(it.ids)))
        }
        prefs.edit().putString("groups", data.toString()).apply()
        saved = groups
    }
}

internal fun <T> List<T>.shift(index: Int, delta: Int) = toMutableList().apply {
    if (index in indices && index + delta in indices) add(index + delta, removeAt(index))
}

@Composable
internal fun OrganizeMenu(
    index: Int, count: Int, move: (Int) -> Unit, edit: () -> Unit, delete: () -> Unit,
    relocate: (() -> Unit)? = null, all: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, "更多操作") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (relocate != null) DropdownMenuItem(text = { Text(if (all) "复制到分组" else "移动到分组") }, onClick = { open = false; relocate() })
            DropdownMenuItem(text = { Text("上移") }, enabled = index > 0, onClick = { open = false; move(-1) })
            DropdownMenuItem(text = { Text("下移") }, enabled = index < count - 1, onClick = { open = false; move(1) })
            DropdownMenuItem(text = { Text(if (relocate == null) "重命名" else "编辑") }, onClick = { open = false; edit() })
            DropdownMenuItem(text = { Text(if (relocate != null && !all) "从分组移除" else "删除", color = MaterialTheme.colorScheme.error) }, onClick = { open = false; delete() })
        }
    }
}

@Composable
internal fun GroupDialog(
    groups: List<ServerGroup>, original: String, moving: String?, deleting: Boolean,
    close: () -> Unit, save: (List<ServerGroup>) -> Unit,
) {
    var input by remember { mutableStateOf(original) }
    val name = input.trim()
    val duplicate = name == "全部服务器" || groups.any { it.name != original && it.name.equals(name, true) }
    val title = when {
        moving != null -> if (original.isEmpty()) "复制到分组" else "移动到分组"
        deleting -> "删除分组「$original」？"
        original.isEmpty() -> "新建分组"
        else -> "重命名分组"
    }
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = {
        when {
            moving != null -> LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(groups.drop(1)) { target ->
                    TextButton(enabled = moving !in target.ids, modifier = Modifier.fillMaxWidth(), onClick = {
                        save(groups.map {
                            if (it == target) it.copy(ids = it.ids + moving, folded = false)
                            else if (original.isNotEmpty() && it.name == original) it.copy(ids = it.ids - moving) else it
                        })
                        close()
                    }) { Text(target.name.ifEmpty { "全部服务器" }) }
                }
            }
            deleting -> Text("所有站点仍保留在全部服务器中。")
            else -> Field("分组名称", input, { input = it }, "group-name",
                error = if (duplicate && name.isNotEmpty()) "分组名称已存在" else null)
        }
    }, confirmButton = {
        if (moving == null) TextButton(enabled = deleting || (name.isNotEmpty() && !duplicate), onClick = {
            val updated = when {
                deleting -> groups.filterNot { it.name == original }
                original.isEmpty() -> groups + ServerGroup(name)
                else -> groups.map { if (it.name == original) it.copy(name = name) else it }
            }
            save(updated)
            close()
        }) { Text(if (deleting) "删除" else "保存") }
    }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
