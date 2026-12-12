package com.freeftp.app.transfer

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.EOFException
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** A read-only view of the original picked document. No upload payload is staged. */
internal class UploadSource(
    private val resolver: ContentResolver,
    private val task: TransferTask,
) {
    private val uri: Uri = Uri.parse(task.localPath)

    val length: Long
    val modified: Long?

    init {
        val (reportedSize, reportedModified) = query(uri)
        length = reportedSize ?: descriptorLength(uri)
            ?: throw IOException("无法读取源文件大小：${task.localPath}")
        modified = reportedModified
    }

    fun open(): InputStream = resolver.openInputStream(uri)
        ?: throw FileNotFoundException("无法打开源文件：${task.localPath}")

    /**
     * Opens the source positioned at [offset]. Local files and seekable content
     * providers seek without reading the prefix; the fallback skips on the stream.
     */
    fun openAt(offset: Long): InputStream {
        if (offset <= 0) return open()
        val descriptor = runCatching { resolver.openAssetFileDescriptor(uri, "r") }.getOrNull()
        if (descriptor != null) {
            val stream = try {
                descriptor.createInputStream()
            } catch (e: Exception) {
                descriptor.close()
                throw e
            }
            try {
                stream.channel.position(offset)
                return stream
            } catch (_: Exception) {
                stream.close()
            }
        }
        val stream = open()
        try {
            stream.skipFully(offset)
            return stream
        } catch (e: Exception) {
            stream.close()
            throw e
        }
    }

    fun verify() {
        val (reportedLength, currentModified) = query(uri)
        val currentLength = reportedLength ?: descriptorLength(uri)
        if (currentLength != length) {
            throw RestartRequired("源文件大小已变化，请从头重试")
        }
        if (modified != null && currentModified != null && currentModified != modified) {
            throw RestartRequired("源文件已修改，请从头重试")
        }
    }

    private fun query(target: Uri): Pair<Long?, Long?> {
        return runCatching {
            resolver.query(
                target,
                arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null, null, null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val size = if (cursor.isNull(0)) null else cursor.getLong(0).takeIf { it >= 0 }
                val modified = if (cursor.isNull(1)) null else cursor.getLong(1)
                size to modified
            }
        }.getOrNull() ?: (null to null)
    }

    private fun descriptorLength(target: Uri): Long? =
        runCatching {
            resolver.openAssetFileDescriptor(target, "r")?.use { descriptor ->
                descriptor.length.takeIf { it >= 0 }
            }
        }.getOrNull()

    private fun InputStream.skipFully(count: Long) {
        var remaining = count
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val read = read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw EOFException("源文件比断点短")
            remaining -= read
        }
    }
}
