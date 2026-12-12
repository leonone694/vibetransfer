package com.freeftp.app.storage

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.file.Files

/**
 * Opens a pending destination in its final directory. The transfer writes into it
 * directly; commit only renames or clears the pending flag, so a completed download
 * is never copied through a second local file.
 */
class DownloadPublisher(private val context: Context, private val locations: DownloadLocationStore) {
    interface Sink : Closeable {
        val location: String
        val position: Long
        fun write(buffer: ByteArray, offset: Int, count: Int)
        fun sync()
        fun readAt(offset: Long, buffer: ByteArray)
        fun commit(): String
        fun abort()
    }

    private val nameCache = mutableMapOf<String, MutableSet<String>>()

    @Synchronized
    fun open(
        path: String,
        destination: String,
        key: String,
        expectedSize: Long,
        pending: String?,
        restart: Boolean,
    ): Sink {
        val segments = path.split('/')
        require(segments.all { it.isNotBlank() && it != "." && it != ".." }) { "保存路径无效" }
        val name = segments.last()
        val folders = segments.dropLast(1)
        return when {
            destination == "downloads" && Build.VERSION.SDK_INT >= 29 ->
                mediaSink(name, folders, expectedSize, pending, restart)
            destination == "app" -> appSink(name, folders, key, expectedSize, pending, restart)
            destination.startsWith("content://") ->
                documentSink(name, folders, Uri.parse(destination), key, expectedSize, pending, restart)
            else -> error("保存位置无效，请检查设置")
        }
    }

    @Synchronized
    fun abort(location: String?) {
        if (location.isNullOrBlank()) return
        if (location.startsWith("content://")) {
            val uri = Uri.parse(location)
            val document = runCatching { DocumentFile.fromSingleUri(context, uri) }.getOrNull()
            val pendingName = isPendingName(document?.name)
            val pendingMedia = runCatching {
                context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.IS_PENDING), null, null, null)?.use {
                    if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) == 1 else null
                }
            }.getOrNull()
            if (!pendingName && pendingMedia != true) return
            val deleted = runCatching { context.contentResolver.delete(uri, null, null) }.getOrDefault(0)
            if (deleted == 0) runCatching { document?.delete() }
        } else {
            val file = File(location)
            if (isPendingName(file.name) && file.name.endsWith(".part")) file.delete()
        }
    }

    private fun appSink(
        name: String,
        folders: List<String>,
        key: String,
        expectedSize: Long,
        pending: String?,
        restart: Boolean,
    ): Sink {
        val root = locations.appStorageDirectory.canonicalFile
        val directory = folders.fold(root) { parent, segment -> File(parent, segment) }.canonicalFile
        check(directory == root || directory.toPath().startsWith(root.toPath())) { "保存路径无效" }
        check(directory.isDirectory || directory.mkdirs()) { "无法创建下载目录" }

        var file = pending?.let(::File)?.takeIf {
            it.isFile && it.parentFile == directory &&
                isPendingName(it.name) && it.name.endsWith(".part")
        }
        if (restart || file == null) {
            file?.delete()
            file = File(directory, ".vibetransfer-$key.part")
            file.delete()
        }
        if (file.length() > expectedSize) file.delete()
        if (!file.isFile) file.createNewFile()
        val start = if (restart) 0L else file.length().coerceIn(0L, expectedSize)
        return AppSink(file, directory, name, directory.absolutePath, start)
    }

    private fun documentSink(
        name: String,
        folders: List<String>,
        tree: Uri,
        key: String,
        expectedSize: Long,
        pending: String?,
        restart: Boolean,
    ): Sink {
        val root = DocumentFile.fromTreeUri(context, tree) ?: error("无法访问已选目录")
        check(root.canWrite()) { "已失去下载目录权限，请重新授权" }
        val parent = folders.fold(root) { directory, segment ->
            directory.findFile(segment)?.also { check(it.isDirectory) { "$segment 已被文件占用" } }
                ?: directory.createDirectory(segment) ?: error("无法创建目录 $segment")
        }
        var document = pending?.let { DocumentFile.fromSingleUri(context, Uri.parse(it)) }
            ?.takeIf { it.exists() && it.isFile && isPendingName(it.name) }
        if (restart || document == null) {
            document?.delete()
            document = createPending(parent, key)
        }
        if (lengthOf(document.uri) > expectedSize) {
            document.delete()
            document = createPending(parent, key)
        }
        val start = if (restart) 0L else lengthOf(document.uri).coerceAtLeast(0)
        var opened = runCatching { openContentOutput(document.uri, start, restart) }.getOrNull()
        if (opened == null) {
            document.delete()
            document = createPending(parent, key)
            opened = openContentOutput(document.uri, 0, true)
        }
        val target = document
        val cacheKey = "$tree|${folders.joinToString("/")}"
        return ContentSink(
            target.uri, opened.stream, opened.start,
            onCommit = {
                val chosen = availableName(cacheKey, name) { parent.findFile(it) != null }
                check(parent.findFile(chosen) == null) { "保存目录无法提交文件 $chosen" }
                check(target.renameTo(chosen)) { "保存目录无法提交文件 $chosen" }
                target.uri.toString()
            },
            onDelete = { runCatching { target.delete() } },
        )
    }

    @androidx.annotation.RequiresApi(29)
    private fun mediaSink(
        name: String,
        folders: List<String>,
        expectedSize: Long,
        pending: String?,
        restart: Boolean,
    ): Sink {
        val resolver = context.contentResolver
        var uri = pending?.let(Uri::parse)?.takeIf { isPendingMedia(it) }
        if (restart || uri == null) {
            uri?.let { runCatching { resolver.delete(it, null, null) } }
            uri = insertMedia(name, folders)
        }
        if (lengthOf(uri) > expectedSize) {
            runCatching { resolver.delete(uri, null, null) }
            uri = insertMedia(name, folders)
        }
        val start = if (restart) 0L else lengthOf(uri).coerceAtLeast(0)
        var opened = runCatching { openContentOutput(uri, start, restart) }.getOrNull()
        var target = uri
        if (opened == null) {
            runCatching { resolver.delete(target, null, null) }
            target = insertMedia(name, folders)
            opened = openContentOutput(target, 0, true)
        }
        return ContentSink(
            target, opened.stream, opened.start,
            onCommit = {
                check(resolver.update(target, ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }, null, null) == 1) { "无法发布下载文件" }
                target.toString()
            },
            onDelete = { runCatching { resolver.delete(target, null, null) } },
        )
    }

    @androidx.annotation.RequiresApi(29)
    private fun insertMedia(name: String, folders: List<String>): Uri {
        val relative = (listOf(Environment.DIRECTORY_DOWNLOADS, PUBLIC_FOLDER) + folders).joinToString("/") + "/"
        return context.contentResolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.RELATIVE_PATH, relative)
                put(MediaStore.Downloads.IS_PENDING, 1)
            },
        ) ?: error("无法创建下载文件")
    }

    private fun createPending(parent: DocumentFile, key: String): DocumentFile =
        parent.createFile("application/octet-stream", ".vibetransfer-$key.part")
            ?: error("无法创建下载文件")

    private fun isPendingName(name: String?): Boolean =
        name.orEmpty().let { it.startsWith(".vibetransfer-") || it.startsWith("vibetransfer-") }

    private class OpenedOutput(val stream: OutputStream, val start: Long)

    private fun openContentOutput(uri: Uri, start: Long, restart: Boolean): OpenedOutput {
        val descriptor = runCatching { context.contentResolver.openFileDescriptor(uri, "rw") }.getOrNull()
        if (descriptor != null) {
            val stream = ParcelFileDescriptor.AutoCloseOutputStream(descriptor)
            try {
                val length = stream.channel.size()
                val position = if (restart) 0L else length
                if (position < length) stream.channel.truncate(position)
                stream.channel.position(position)
                return OpenedOutput(stream, position)
            } catch (_: Exception) {
                runCatching { stream.close() }
            }
        }
        val append = !restart
        val stream = context.contentResolver.openOutputStream(uri, if (append) "wa" else "wt")
            ?: error("无法写入下载文件")
        val position = if (append) {
            lengthOf(uri).takeIf { it >= 0 } ?: run {
                stream.close()
                error("无法确定下载断点")
            }
        } else 0L
        return OpenedOutput(stream, position)
    }

    private fun readAt(uri: Uri, offset: Long, buffer: ByteArray) {
        val descriptor = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (descriptor != null) {
            val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            try {
                stream.channel.position(offset)
                DataInputStream(stream).readFully(buffer)
                return
            } catch (_: Exception) {
                runCatching { stream.close() }
            }
        }
        val input = context.contentResolver.openInputStream(uri) ?: error("无法读取下载文件")
        input.use {
            val data = DataInputStream(it)
            skipFully(data, offset)
            data.readFully(buffer)
        }
    }

    private fun lengthOf(uri: Uri): Long {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) return it.getLong(0)
            }
        }
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
    }

    @androidx.annotation.RequiresApi(29)
    private fun isPendingMedia(uri: Uri): Boolean = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.IS_PENDING), null, null, null)?.use {
            it.moveToFirst() && !it.isNull(0) && it.getInt(0) == 1
        } ?: false
    }.getOrDefault(false)

    private inner class AppSink(
        private val file: File,
        private val directory: File,
        private val name: String,
        private val cacheKey: String,
        start: Long,
    ) : Sink {
        private val output = RandomAccessFile(file, "rw").apply {
            setLength(start)
            seek(start)
        }
        override var position: Long = start
            private set
        private var closed = false
        private var committed = false

        override val location: String get() = file.absolutePath

        override fun write(buffer: ByteArray, offset: Int, count: Int) {
            output.write(buffer, offset, count)
            position += count
        }

        override fun sync() {
            output.fd.sync()
        }

        override fun readAt(offset: Long, buffer: ByteArray) {
            RandomAccessFile(file, "r").use {
                it.seek(offset)
                it.readFully(buffer)
            }
        }

        override fun commit(): String {
            closeOutput()
            val chosen = availableName(cacheKey, name) { File(directory, it).exists() }
            val target = File(directory, chosen)
            Files.move(file.toPath(), target.toPath())
            committed = true
            return target.absolutePath
        }

        override fun abort() {
            closeOutput()
            if (!committed) file.delete()
        }

        override fun close() = closeOutput()

        private fun closeOutput() {
            if (!closed) {
                closed = true
                output.close()
            }
        }
    }

    private inner class ContentSink(
        private val uri: Uri,
        private val output: OutputStream,
        start: Long,
        private val onCommit: () -> String,
        private val onDelete: () -> Unit,
    ) : Sink {
        override var position: Long = start
            private set
        private var closed = false
        private var committed = false

        override val location: String get() = uri.toString()

        override fun write(buffer: ByteArray, offset: Int, count: Int) {
            output.write(buffer, offset, count)
            position += count
        }

        override fun sync() {
            output.flush()
            runCatching { (output as? FileOutputStream)?.fd?.sync() }
        }

        override fun readAt(offset: Long, buffer: ByteArray) {
            this@DownloadPublisher.readAt(uri, offset, buffer)
        }

        override fun commit(): String {
            closeOutput()
            val location = onCommit()
            committed = true
            return location
        }

        override fun abort() {
            closeOutput()
            if (!committed) onDelete()
        }

        override fun close() = closeOutput()

        private fun closeOutput() {
            if (!closed) {
                closed = true
                output.close()
            }
        }
    }

    @Synchronized
    private fun availableName(key: String, name: String, exists: (String) -> Boolean): String {
        val used = nameCache.getOrPut(key) { mutableSetOf() }
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var next = name
        var number = 1
        while (next in used || exists(next)) {
            next = "${name.substring(0, dot)} (${number++})${name.substring(dot)}"
        }
        used.add(next)
        return next
    }

    private fun skipFully(input: DataInputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw IOException("断点超出文件长度")
            remaining -= read
        }
    }

    companion object {
        const val PUBLIC_FOLDER = "Vibetransfer"
    }
}
