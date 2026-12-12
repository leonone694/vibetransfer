package com.freeftp.app.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.nio.file.Files

/** Publishes a verified work file. Existing user files always keep their names and contents. */
class DownloadPublisher(private val context: Context, private val locations: DownloadLocationStore) {
    @Synchronized
    fun publish(part: File, path: String, destination: String, started: (String) -> Unit): String {
        val segments = path.split('/')
        require(segments.all { it.isNotBlank() && it != "." && it != ".." }) { "保存路径无效" }
        val name = segments.last()
        val folders = segments.dropLast(1)
        return when {
            destination == "downloads" && Build.VERSION.SDK_INT >= 29 -> mediaStore(part, name, folders, started)
            destination == "app" -> appStorage(part, name, folders, started)
            destination.startsWith("content://") -> document(part, name, folders, Uri.parse(destination), started)
            else -> error("保存位置无效，请检查设置")
        }
    }

    private fun appStorage(part: File, name: String, folders: List<String>, started: (String) -> Unit): String {
        val root = locations.appStorageDirectory.canonicalFile
        val directory = folders.fold(root) { parent, segment -> File(parent, segment) }.canonicalFile
        check(directory == root || directory.toPath().startsWith(root.toPath())) { "保存路径无效" }
        check(directory.isDirectory || directory.mkdirs()) { "无法创建下载目录" }
        val chosen = availableName(name) { File(directory, it).exists() }
        val target = File(directory, chosen)
        val pending = File(directory, ".${part.name}.saving")
        started(pending.absolutePath)
        try {
            part.inputStream().use { input -> pending.outputStream().use { output ->
                input.copyTo(output, BUFFER_SIZE)
                output.fd.sync()
            } }
            Files.move(pending.toPath(), target.toPath())
            return target.absolutePath
        } finally {
            pending.delete()
        }
    }

    @androidx.annotation.RequiresApi(29)
    private fun mediaStore(part: File, name: String, folders: List<String>, started: (String) -> Unit): String {
        val relative = (listOf(Environment.DIRECTORY_DOWNLOADS, PUBLIC_FOLDER) + folders).joinToString("/") + "/"
        val resolver = context.contentResolver
        val uri = resolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.RELATIVE_PATH, relative)
                put(MediaStore.Downloads.IS_PENDING, 1)
            },
        ) ?: error("无法创建下载文件")
        try {
            started(uri.toString())
            copy(part, uri)
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }, null, null) == 1) { "无法发布下载文件" }
            return uri.toString()
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun document(part: File, name: String, folders: List<String>, tree: Uri, started: (String) -> Unit): String {
        val root = DocumentFile.fromTreeUri(context, tree) ?: error("无法访问已选目录")
        check(root.canWrite()) { "已失去下载目录权限，请重新授权" }
        val parent = folders.fold(root) { directory, segment ->
            directory.findFile(segment)?.also { check(it.isDirectory) { "$segment 已被文件占用" } }
                ?: directory.createDirectory(segment) ?: error("无法创建目录 $segment")
        }
        val chosen = availableName(name) { parent.findFile(it) != null }
        val pending = parent.createFile("application/octet-stream", "${part.name}.saving")
            ?: error("无法创建下载文件")
        try {
            started(pending.uri.toString())
            copy(part, pending.uri)
            check(parent.findFile(chosen) == null && pending.renameTo(chosen)) { "保存目录无法提交文件 $chosen" }
            return pending.uri.toString()
        } catch (e: Exception) {
            pending.delete()
            throw e
        }
    }

    private fun copy(part: File, uri: Uri) {
        val output = context.contentResolver.openOutputStream(uri, "w") ?: error("无法写入下载文件")
        output.use { sink -> part.inputStream().use { it.copyTo(sink, BUFFER_SIZE) } }
    }

    private fun availableName(name: String, exists: (String) -> Boolean): String {
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var next = name
        var number = 1
        while (exists(next)) next = "${name.substring(0, dot)} (${number++})${name.substring(dot)}"
        return next
    }

    companion object {
        const val PUBLIC_FOLDER = "Vibetransfer"
        private const val BUFFER_SIZE = 256 * 1024
    }
}
