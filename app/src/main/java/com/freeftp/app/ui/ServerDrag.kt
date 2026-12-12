package com.freeftp.app.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.freeftp.core.ServerProfile
import kotlinx.coroutines.delay

internal data class Drop(val key: String, val after: Boolean)

internal fun List<ServerGroup>.dropServer(source: String, target: Drop): List<ServerGroup> {
    if (source == target.key) return this
    val from = source.substringAfter(':').substringBefore(':')
    val to = target.key.substringAfter(':').substringBefore(':')
    val folder = target.key.startsWith("folder:")
    if (source.startsWith("folder:")) {
        val i = indexOfFirst { it.name == source.substringAfter(':') }
        val dest = indexOfFirst { it.name == target.key.substringAfter(':') }
        if (!folder || i <= 0 || dest <= 0 || i == dest) return this
        return shift(i, dest + (if (target.after) 1 else 0) - i - (if (i < dest) 1 else 0))
    }
    val src = source.substringAfterLast(':').toIntOrNull() ?: return this
    val dest = if (folder) indexOfFirst { it.name == target.key.substringAfter(':') }
        else target.key.substringAfterLast(':').toIntOrNull() ?: return this
    if (src !in indices || dest !in indices || from !in this[src].ids) return this
    if (!folder && to !in this[dest].ids) return this
    return mapIndexed { index, group ->
        when {
            index == dest -> {
                val ids = (group.ids - from).toMutableList()
                val slot = if (folder || from == to) ids.size else ids.indexOf(to) + (if (target.after) 1 else 0)
                ids.add(slot, from)
                group.copy(ids = ids)
            }
            index == src && src != 0 && dest != 0 -> group.copy(ids = group.ids - from)
            else -> group
        }
    }
}

internal class ServerDrag(val list: LazyListState) {
    var key by mutableStateOf<String?>(null)
    var y by mutableFloatStateOf(0f)
    private fun hit() = list.layoutInfo.run {
        val pos = y + viewportStartOffset
        visibleItemsInfo.minByOrNull { kotlin.math.abs(pos.coerceIn(it.offset.toFloat(), (it.offset + it.size).toFloat()) - pos) }
    }
    val drop by derivedStateOf {
        if (key == null) null else hit()?.let {
            val id = it.key.toString()
            val folderDrag = key!!.startsWith("folder:")
            if (folderDrag && (id.startsWith("site:") || id == "folder:")) null
            else Drop(id, id != "folder:" && y + list.layoutInfo.viewportStartOffset > it.offset + it.size / 2)
        }
    }

    @Composable fun gesture(save: (String, Drop) -> Unit): Modifier {
        val commit by rememberUpdatedState(save)
        val haptic = LocalHapticFeedback.current
        LaunchedEffect(key) {
            if (key == null) return@LaunchedEffect
            while (true) {
                val height = list.layoutInfo.viewportSize.height
                val edge = minOf(height / 3f, 160f)
                val distance = when {
                    y < edge -> y - edge
                    y > height - edge -> y - height + edge
                    else -> 0f
                }
                if (distance != 0f) list.scrollBy(distance * .16f)
                delay(16)
            }
        }
        return Modifier.fillMaxSize().pointerInput(this@ServerDrag) {
            detectDragGesturesAfterLongPress(
                onDragStart = { point ->
                    y = point.y
                    val row = hit()
                    if (row != null && row.key != "folder:" &&
                        (y + list.layoutInfo.viewportStartOffset).toInt() in row.offset until row.offset + row.size) {
                        key = row.key.toString()
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                },
                onDrag = { change, _ -> change.consume(); y = change.position.y.coerceIn(0f, size.height.toFloat()) },
                onDragCancel = { key = null },
                onDragEnd = {
                    val source = key
                    val target = drop
                    key = null
                    if (source != null && target != null) commit(source, target)
                },
            )
        }
    }

    @Composable fun mark(id: String): Modifier {
        val color = MaterialTheme.colorScheme.primary
        return Modifier.drawWithContent {
            drawContent()
            val target = drop
            if (id == key) drawRect(color.copy(alpha = .12f))
            else if (target?.key == id) {
                if (id.startsWith("folder:") && key?.startsWith("site:") == true) {
                    drawRect(color.copy(alpha = .25f))
                } else {
                    val line = if (target.after) size.height else 0f
                    drawLine(color, Offset(0f, line), Offset(size.width, line), 4.dp.toPx())
                }
            }
        }
    }

    @Composable fun preview(profiles: Map<String, ServerProfile>) {
        val source = key ?: return
        val id = source.substringAfter(':')
        val title = if (source.startsWith("site:")) profiles[id.substringBeforeLast(':')]?.name ?: return else id
        Surface(modifier = Modifier.offset { IntOffset(16.dp.roundToPx(), (y.toInt() - 68.dp.roundToPx()).coerceAtLeast(0)) }
            .fillMaxWidth(.8f), color = MaterialTheme.colorScheme.primaryContainer,
            shape = MaterialTheme.shapes.small, shadowElevation = 6.dp) {
            Text(title, Modifier.padding(12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
