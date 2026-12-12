package com.freeftp.app.transfer

import android.content.Context
import android.os.SystemClock
import com.freeftp.app.engine.RcloneRemote
import com.freeftp.app.engine.params
import com.freeftp.app.storage.DownloadPublisher
import com.freeftp.core.Protocol
import com.freeftp.core.RemoteFileAlreadyExistsException
import com.freeftp.core.ServerProfile
import com.freeftp.core.sftp.SftpRemoteClient

internal class TransferRunner(
    private val context: Context,
    private val sessions: TransferSessions,
    private val publisher: DownloadPublisher,
) {
    interface Updates {
        fun persist(transform: (TransferTask) -> TransferTask)
        fun progress(bytes: Long, total: Long)
        fun commit()
    }

    fun run(task: TransferTask, profile: ServerProfile, signal: TransferControl, limitKiB: Int, updates: Updates): String? {
        return when (task.engine) {
            TransferEngine.RCLONE_DOWNLOAD -> download(task, profile, signal, limitKiB, updates)
            TransferEngine.RCLONE_UPLOAD, TransferEngine.SSHJ_UPLOAD -> {
                signal.check()
                val source = UploadSource(context.contentResolver, task)
                if (task.engine == TransferEngine.SSHJ_UPLOAD && task.abandonedRemotePart) {
                    val sizeChanged = task.total != source.length
                    val timeChanged = task.sourceModified != null && source.modified != null &&
                        task.sourceModified != source.modified
                    if (sizeChanged || timeChanged) throw RestartRequired("源文件已变化，请从头重试")
                }
                updates.persist { it.copy(total = source.length, sourceModified = source.modified) }
                if (task.engine == TransferEngine.SSHJ_UPLOAD) {
                    uploadSshj(task, profile, source, signal, limitKiB, updates)
                } else {
                    uploadRclone(task, profile, source, signal, limitKiB, updates)
                }
                null
            }
        }
    }

    private fun download(
        task: TransferTask,
        profile: ServerProfile,
        signal: TransferControl,
        limitKiB: Int,
        updates: Updates,
    ): String {
        return sessions.withRclone(profile) { remote ->
            val source = remote.stat(task.remotePath)
            require(!source.isDirectory && source.size >= 0) { "远端目标不是大小可读取的普通文件" }
            val sink = publisher.open(
                task.localPath,
                checkNotNull(task.treeUri) { "保存位置无效" },
                task.id,
                source.size,
                task.outputUri.takeIf { task.outputPending },
                task.restartRequired,
            )
            try {
                var offset = sink.position
                updates.persist {
                    it.copy(
                        checkpoint = offset, transferred = offset,
                        outputUri = sink.location, outputPending = true,
                    )
                }
                if (offset > source.size) {
                    resetOutput(sink, updates)
                    throw RestartRequired("本地断点超出源文件大小，请从头重试")
                }
                if (offset > 0) {
                    if (source.size != task.total || (task.sourceModified != null &&
                            source.modifiedEpochMillis != task.sourceModified)) {
                        resetOutput(sink, updates)
                        throw RestartRequired("源文件或本地断点已变化，请从头重试")
                    }
                    try {
                        validateTail(remote, task.remotePath, sink, offset, signal)
                    } catch (e: Exception) {
                        val failure = rangeFailure(e, profile, signal)
                        if (failure is RestartRequired) resetOutput(sink, updates)
                        throw failure
                    }
                }
                updates.persist {
                    it.copy(
                        total = source.size, sourceModified = source.modifiedEpochMillis,
                        checkpoint = offset, transferred = offset,
                    )
                }

                var written = offset
                var savedAt = SystemClock.elapsedRealtime()
                var reset = false
                fun checkpoint() {
                    sink.sync()
                    updates.persist { it.copy(checkpoint = written, transferred = written) }
                }
                val buffer = ByteArray(256 * 1024)
                try {
                    signal.check()
                    val limiter = TransferRateLimit(limitKiB, signal)
                    if (offset < source.size) remote.readStream(
                        task.remotePath, offset, onInterrupt = signal::onInterrupt,
                    ) { input ->
                        while (true) {
                            signal.check()
                            val size = input.read(buffer)
                            if (size < 0) break
                            limiter.before(size)
                            if (written + size > source.size) throw RestartRequired("下载时源文件大小变化")
                            sink.write(buffer, 0, size)
                            written += size
                            updates.progress(written, source.size)
                            val now = SystemClock.elapsedRealtime()
                            if (now - savedAt >= 2_000) {
                                checkpoint()
                                savedAt = now
                            }
                        }
                    }
                } catch (e: Exception) {
                    val failure = if (offset > 0) rangeFailure(e, profile, signal) else e
                    if (failure is RestartRequired) {
                        reset = true
                        resetOutput(sink, updates)
                    }
                    throw failure
                } finally {
                    if (!reset) {
                        try {
                            checkpoint()
                        } catch (e: Exception) {
                            if (signal.action == null) throw e
                        }
                    }
                }

                signal.check()
                check(sink.position == source.size) { "下载长度不一致，已保留断点" }
                val after = remote.stat(task.remotePath)
                if (after.isDirectory || after.size != source.size ||
                    after.modifiedEpochMillis != source.modifiedEpochMillis
                ) {
                    resetOutput(sink, updates)
                    throw RestartRequired("传输期间源文件发生变化，请从头重试")
                }
                updates.commit()
                return@withRclone try {
                    val location = sink.commit()
                    updates.persist { it.copy(outputUri = location, outputPending = false) }
                    location
                } catch (e: Exception) {
                    updates.persist { it.copy(committing = false) }
                    throw e
                }
            } finally {
                runCatching { sink.close() }
            }
        }
    }

    private fun resetOutput(sink: DownloadPublisher.Sink, updates: Updates) {
        sink.abort()
        updates.persist { it.copy(
            checkpoint = 0, transferred = 0, outputUri = null,
            outputPending = false, restartRequired = true,
        ) }
    }

    private fun rangeFailure(error: Exception, profile: ServerProfile, signal: TransferControl): Exception =
        if (profile.protocol == Protocol.WEBDAV && signal.action == null &&
            error.message.orEmpty().contains("range", ignoreCase = true)
        ) {
            RestartRequired("WebDAV 服务器未提供有效的范围读取，请从头重试")
        } else {
            error
        }

    private fun validateTail(
        remote: RcloneRemote, path: String, sink: DownloadPublisher.Sink, offset: Long, signal: TransferControl,
    ) {
        val count = minOf(offset, 64L * 1024).toInt()
        val local = ByteArray(count)
        try {
            sink.readAt(offset - count, local)
        } catch (e: Exception) {
            throw RestartRequired("本地下载断点不可读，请从头重试")
        }
        remote.readStream(
            path, offset - count, count.toLong(),
            onInterrupt = signal::onInterrupt,
        ) { input ->
            val remoteBytes = ByteArray(count)
            java.io.DataInputStream(input).readFully(remoteBytes)
            if (!local.contentEquals(remoteBytes)) throw RestartRequired("远端文件与下载断点不一致，请从头重试")
        }
    }

    private fun uploadRclone(
        task: TransferTask, profile: ServerProfile, source: UploadSource, signal: TransferControl,
        limitKiB: Int, updates: Updates,
    ) {
        sessions.withRclone(profile) { remote ->
            val destination = task.remotePath
            val temporary = task.remotePart
            remote.requireWritable(destination)
            if (remote.exists(destination)) throw RemoteFileAlreadyExistsException(destination)
            val temporaryExists = remote.exists(temporary)
            check(!temporaryExists || task.abandonedRemotePart) { "远端临时文件名冲突" }
            if (temporaryExists) remote.deleteFile(temporary)
            signal.check()
            updates.persist { it.copy(abandonedRemotePart = true) }
            val group = "transfer/${task.id}"
            val limiter = TransferRateLimit(limitKiB, signal)
            UploadStream(source, limiter::before).use { stream ->
                val job = remote.rc("operations/copyurl", params(
                    "url" to stream.url,
                    "fs" to remote.root,
                    "remote" to RcloneRemote.relative(temporary),
                    "_async" to true,
                    "_group" to group,
                )).getLong("jobid")
                val jobParameters = params("jobid" to job)
                var stopSent = false
                var stopTime = 0L
                var lastData = SystemClock.elapsedRealtime()
                var mostBytes = 0L
                var timedOut = false
                val idleTimeout = profile.dataTimeoutMillis
                while (true) {
                    val state = remote.rc("job/status", jobParameters)
                    if (state.getBoolean("finished")) {
                        if (stopSent || signal.action != null) {
                            runCatching { if (remote.exists(temporary)) remote.deleteFile(temporary) }
                            signal.check()
                            check(!timedOut) { "上传超时，没有检测到传输进度" }
                        }
                        if (!state.getBoolean("success")) {
                            stream.failure()?.let {
                                throw java.io.IOException("读取源文件失败：${it.message}", it)
                            }
                            error(state.optString("error", "上传失败"))
                        }
                        break
                    }
                    val now = SystemClock.elapsedRealtime()
                    val stats = remote.rc("core/stats", params("group" to group))
                    val bytes = stats.optLong("bytes")
                    if (bytes > mostBytes) {
                        mostBytes = bytes
                        lastData = now
                    }
                    if (!stopSent && (signal.action != null || now - lastData >= idleTimeout)) {
                        timedOut = signal.action == null
                        runCatching { remote.rc("job/stop", jobParameters) }
                        stream.close()
                        stopSent = true
                        stopTime = now
                    }
                    if (stopSent && now - stopTime > 5_000) {
                        signal.check()
                        error("上传超时，没有检测到传输进度")
                    }
                    updates.progress(bytes.coerceAtMost(source.length), source.length)
                    Thread.sleep(250)
                }
                stream.verify()
            }
            source.verify()
            check(remote.stat(temporary).size == source.length) { "远端临时文件大小不一致" }
            if (remote.exists(destination)) throw RemoteFileAlreadyExistsException(destination)
            updates.commit()
            remote.rename(temporary, destination)
        }
    }

    private fun uploadSshj(
        task: TransferTask, profile: ServerProfile, source: UploadSource, signal: TransferControl,
        limitKiB: Int, updates: Updates,
    ) {
        sessions.withSftp(profile) { remote ->
            signal.check()
            val destination = task.remotePath
            val temporary = task.remotePart
            if (remote.exists(destination)) throw RemoteFileAlreadyExistsException(destination)
            val exists = remote.exists(temporary)
            check(!exists || task.abandonedRemotePart) { "远端临时文件名冲突" }
            if (exists && task.restartRequired) remote.deleteFile(temporary)
            updates.persist { it.copy(abandonedRemotePart = true, restartRequired = false) }
            var written = task.checkpoint
            var savedAt = SystemClock.elapsedRealtime()
            try {
                val limiter = TransferRateLimit(limitKiB, signal)
                val validationStart = maxOf(0L, task.checkpoint - SftpRemoteClient.VERIFY_WINDOW)
                remote.writeUploadPart(
                    source.openAt(validationStart), validationStart, source.length,
                    temporary, task.checkpoint, signal::check, limiter::before,
                ) { position ->
                    written = position
                    updates.progress(position, source.length)
                    val now = SystemClock.elapsedRealtime()
                    if (now - savedAt >= 2_000) {
                        updates.persist { it.copy(checkpoint = position) }
                        savedAt = now
                    }
                }
            } catch (e: Exception) {
                if (signal.action == TransferControl.Action.CANCEL) {
                    runCatching { remote.deleteFile(temporary) }
                }
                if (e.message.orEmpty().contains("从头重试")) throw RestartRequired(e.message.orEmpty())
                if (e.message.orEmpty().contains("Illegal seek", ignoreCase = true)) {
                    throw RestartRequired("服务器拒绝偏移写入。可用 rclone 从头重试。")
                }
                throw e
            } finally {
                updates.persist { it.copy(checkpoint = written, transferred = written) }
            }
            source.verify()
            if (remote.exists(destination)) throw RemoteFileAlreadyExistsException(destination)
            updates.commit()
            remote.rename(temporary, destination)
        }
    }

}
