package com.freeftp.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.TextSnippet
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import com.freeftp.app.settings.FileIconColor
import com.freeftp.core.BrowserFileType
import com.freeftp.core.RemoteFile

@Composable
internal fun FileIconColor.tint(): Color = Color(
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) dark else light,
)

@Composable
internal fun BrowserFileIcon(
    entry: RemoteFile, folderColor: FileIconColor, fileColor: FileIconColor, size: Dp,
) {
    if (entry.isDirectory) {
        Icon(Icons.Default.Folder, contentDescription = "文件夹", Modifier.size(size), tint = folderColor.tint())
        return
    }

    val type = BrowserFileType.of(entry)
    val color = fileColor.tint()
    val onLightSurface = MaterialTheme.colorScheme.surface.luminance() >= 0.5f
    if (!entry.isSymlink && type == BrowserFileType.OTHER && fileColor == FileIconColor.WHITE) {
        Box(Modifier.size(size)) {
            Icon(Icons.Default.InsertDriveFile, "文件", Modifier.matchParentSize(), tint = color)
            Icon(Icons.Outlined.InsertDriveFile, null, Modifier.matchParentSize(), tint = MaterialTheme.colorScheme.outline)
        }
        return
    }

    val glyph = if (entry.isSymlink) Icons.Default.Link else when (type) {
        BrowserFileType.IMAGE -> Icons.Default.Image
        BrowserFileType.VIDEO -> Icons.Default.Videocam
        BrowserFileType.AUDIO -> Icons.Default.Audiotrack
        BrowserFileType.PDF -> Icons.Default.PictureAsPdf
        BrowserFileType.ARCHIVE -> Icons.Default.Archive
        BrowserFileType.DOCUMENT -> Icons.Default.Description
        BrowserFileType.SPREADSHEET -> Icons.Default.TableChart
        BrowserFileType.PRESENTATION -> Icons.Default.Slideshow
        BrowserFileType.CODE -> Icons.Default.Code
        BrowserFileType.TEXT -> Icons.Default.TextSnippet
        BrowserFileType.OTHER -> Icons.Default.InsertDriveFile
    }
    val tint = if (fileColor == FileIconColor.WHITE && onLightSurface) MaterialTheme.colorScheme.onSurfaceVariant else color
    Icon(glyph, if (entry.isSymlink) "链接" else type.label, Modifier.size(size), tint = tint)
}

private val BrowserFileType.label: String
    get() = when (this) {
        BrowserFileType.IMAGE -> "图片"
        BrowserFileType.VIDEO -> "视频"
        BrowserFileType.AUDIO -> "音频"
        BrowserFileType.PDF -> "PDF"
        BrowserFileType.ARCHIVE -> "压缩包"
        BrowserFileType.DOCUMENT -> "文档"
        BrowserFileType.SPREADSHEET -> "表格"
        BrowserFileType.PRESENTATION -> "演示文稿"
        BrowserFileType.CODE -> "代码"
        BrowserFileType.TEXT -> "文本"
        BrowserFileType.OTHER -> "文件"
    }
