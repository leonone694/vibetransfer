package com.freeftp.app.transfer

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.freeftp.app.engine.RcloneProcess
import com.freeftp.app.engine.RcloneRemote
import com.freeftp.app.engine.SshHostKeys
import com.freeftp.app.engine.params
import com.freeftp.app.storage.DownloadPublisher
import com.freeftp.core.Protocol
import com.freeftp.core.RemoteFileAlreadyExistsException
import com.freeftp.core.ServerProfile
import com.freeftp.core.sftp.HostKeyPolicy
import com.freeftp.core.sftp.SftpRemoteClient
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import com.freeftp.app.engine.RcloneChild

internal class TransferRunner(
    private val context: Context,
    private val rclone: RcloneProcess,
    private val hostKeys: SshHostKeys,
    private val publisher: DownloadPublisher,
    private val work: File,
) {
    interface Updates {
        fun persist(transform: (TransferTask) -> TransferTask)
        fun progress(bytes: Long, total: Long)
        fun commit()
    }

    fun run(task: TransferTask, profile: ServerProfile, signal: TransferControl, limitKiB: Int, updates: Updates): String? {
        check(work.isDirectory || work.mkdirs()) { "无法创建传输临时目录" }
        val payload = File(work, task.id)
        return when (task.engine) {
            TransferEngine.RCLONE_DOWNLOAD -> download(task, profile, payload, signal, limitKiB, updates)
            TransferEngine.RCLONE_UPLOAD, TransferEngine.SSHJ_UPLOAD -> {
                stageUpload(task, payload, signal, updates)
                if (task.engine == TransferEngine.SSHJ_UPLOAD) {
                    uploadSshj(task, profile, payload, signal, limitKiB, updates)
                } else {
                    uploadRclone(task, profile, payload, signal, limitKiB, updates)
                }
                null
            }
        }
    }

    private fun download(
        task: TransferTask,
        profile: ServerProfile,
        payload: File,
        signal: TransferControl,
        limitKiB: Int,
        updates: Updates,
    ): String {
        RcloneRemote(profile, rclone).use { remote ->
            val source = remote.stat(task.remotePath)
            require(!source.isDirectory && source.size >= 0) { "远端目标不是大小可读取的普通文件" }
            val offset = task.checkpoint
            if (offset > 0) {
                if (source.size != task.total || (task.sourceModified != null &&
                        source.modifiedEpochMillis != task.sourceModified) || payload.length() < offset
                ) throw RestartRequired("源文件或本地断点已变化，请从头重试")
                try {
                    validateTail(remote, task.remotePath, payload, offset, signal)
                } catch (e: Exception) {
                    throw rangeFailure(e, profile, signal)
                }
            }
            updates.persist { it.copy(total = source.size, sourceModified = source.modifiedEpochMillis) }

            if (offset < source.size || !payload.isFile) {
                RandomAccessFile(payload, "rw").use { file ->
                    file.setLength(offset)
                    file.seek(offset)
                    var written = offset
                    var savedAt = SystemClock.elapsedRealtime()
                    fun checkpoint() {
                        file.fd.sync()
                        updates.persist { it.copy(checkpoint = written, transferred = written) }
                    }
                    val buffer = ByteArray(256 * 1024)
                    try {
                        signal.check()
                        if (source.size != 0L) remote.readStream(
                            task.remotePath, offset, limitKiB = limitKiB,
                            watchdog = { child, read -> readFrom(child, signal, rcloneIdleTimeout(profile, limitKiB), read) },
                        ) { input, received ->
                            while (true) {
                                signal.check()
                                val size = input.read(buffer)
                                if (size < 0) break
                                received()
                                if (written + size > source.size) throw RestartRequired("下载时源文件大小变化")
                                file.write(buffer, 0, size)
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
                        throw if (offset > 0) rangeFailure(e, profile, signal) else e
                    } finally {
                        checkpoint()
                    }
                }
            } else if (payload.length() != offset) {
                RandomAccessFile(payload, "rw").use { it.setLength(offset); it.fd.sync() }
            }

            signal.check()
            check(payload.length() == source.size) { "下载长度不一致，已保留断点" }
            val after = remote.stat(task.remotePath)
            if (after.isDirectory || after.size != source.size || after.modifiedEpochMillis != source.modifiedEpochMillis) {
                throw RestartRequired("传输期间源文件发生变化，请从头重试")
            }
            updates.commit()
            return try {
                publisher.publish(payload, task.localPath, checkNotNull(task.treeUri)) { uri ->
                    updates.persist { it.copy(outputUri = uri) }
                }
            } catch (e: Exception) {
                updates.persist { it.copy(committing = false, outputUri = null) }
                throw e
            }
        }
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
        remote: RcloneRemote, path: String, payload: File, offset: Long, signal: TransferControl,
    ) {
        val count = minOf(offset, 64L * 1024).toInt()
        val local = ByteArray(count)
        RandomAccessFile(payload, "r").use {
            it.seek(offset - count)
            it.readFully(local)
        }
        remote.readStream(
            path, offset - count, count.toLong(),
            watchdog = { child, read -> readFrom(child, signal, remote.profile.dataTimeoutMillis, read) },
        ) { input, received ->
            val remoteBytes = ByteArray(count)
            java.io.DataInputStream(input).readFully(remoteBytes)
            received()
            if (!local.contentEquals(remoteBytes)) throw RestartRequired("远端文件与下载断点不一致，请从头重试")
        }
    }

    private fun readFrom(child: RcloneChild, signal: TransferControl, timeout: Int, read: (() -> Unit) -> Unit) {
        val lastData = AtomicLong(SystemClock.elapsedRealtime())
        val expired = AtomicBoolean(false)
        val watch = idleMonitor.scheduleAtFixedRate({
            if (SystemClock.elapsedRealtime() - lastData.get() >= timeout && child.process.isAlive) {
                expired.set(true)
                child.process.destroyForcibly()
            }
        }, 1, 1, TimeUnit.SECONDS)
        signal.onInterrupt { child.process.destroyForcibly() }
        try {
            read { lastData.set(SystemClock.elapsedRealtime()) }
        } catch (e: Exception) {
            if (expired.get()) throw java.io.IOException("下载超时，连续 ${timeout / 1000} 秒没有收到数据", e)
            throw e
        } finally {
            watch.cancel(false)
            signal.onInterrupt(null)
        }
    }

    private fun stageUpload(task: TransferTask, payload: File, signal: TransferControl, updates: Updates) {
        if (task.staged) {
            check(payload.isFile && payload.length() == task.total) { "本地上传副本已丢失，请重新选择文件" }
            return
        }
        val source = context.contentResolver.openInputStream(Uri.parse(task.localPath))
            ?: error("无法读取上传文件，请重新选择文件")
        source.use { input ->
            payload.outputStream().use { output ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    signal.check()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
        }
        updates.persist { it.copy(total = payload.length(), staged = true) }
    }

    private fun uploadRclone(
        task: TransferTask, profile: ServerProfile, payload: File, signal: TransferControl,
        limitKiB: Int, updates: Updates,
    ) {
        RcloneRemote(profile, rclone, uploadLimitKiB = limitKiB).use { remote ->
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
            val job = remote.rc("operations/copyfile", params(
                "srcFs" to work.absolutePath,
                "srcRemote" to payload.name,
                "dstFs" to remote.root,
                "dstRemote" to RcloneRemote.relative(temporary),
                "_async" to true,
                "_group" to group,
            )).getLong("jobid")
            val jobParameters = params("jobid" to job)
            var stopSent = false
            var stopTime = 0L
            var lastData = SystemClock.elapsedRealtime()
            var mostBytes = 0L
            var timedOut = false
            val idleTimeout = rcloneIdleTimeout(profile, limitKiB)
            while (true) {
                val state = remote.rc("job/status", jobParameters)
                if (state.getBoolean("finished")) {
                    if (stopSent || signal.action != null) {
                        runCatching { if (remote.exists(temporary)) remote.deleteFile(temporary) }
                        signal.check()
                        check(!timedOut) { "上传超时，没有检测到传输进度" }
                    }
                    check(state.getBoolean("success")) { state.optString("error", "上传失败") }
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
                    remote.rc("job/stop", jobParameters)
                    stopSent = true
                    stopTime = now
                }
                if (stopSent && now - stopTime > 5_000) {
                    signal.check()
                    error("上传超时，没有检测到传输进度")
                }
                updates.progress(bytes.coerceAtMost(payload.length()), payload.length())
                Thread.sleep(250)
            }
            check(remote.stat(temporary).size == payload.length()) { "远端临时文件大小不一致" }
            if (remote.exists(destination)) throw RemoteFileAlreadyExistsException(destination)
            updates.commit()
            remote.rename(temporary, destination)
        }
    }

    private fun uploadSshj(
        task: TransferTask, profile: ServerProfile, payload: File, signal: TransferControl,
        limitKiB: Int, updates: Updates,
    ) {
        SftpRemoteClient(profile, hostKeys, HostKeyPolicy.STRICT, rclone.proxy(profile.networkProxy)).use { remote ->
            signal.check()
            remote.connect()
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
                val limiter = UploadRateLimit(limitKiB, signal)
                remote.writeUploadPart(payload, temporary, task.checkpoint, signal::check, limiter::beforeWrite) { position ->
                    written = position
                    updates.progress(position, payload.length())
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
                if (e.message.orEmpty().contains("Illegal seek", ignoreCase = true)) {
                    throw RestartRequired("服务器拒绝偏移写入。可用 rclone 从头重试。")
                }
                throw e
            } finally {
                updates.persist { it.copy(checkpoint = written, transferred = written) }
            }
            if (remote.exists(destination)) throw RemoteFileAlreadyExistsException(destination)
            updates.commit()
            remote.rename(temporary, destination)
        }
    }

    private class UploadRateLimit(private val limitKiB: Int, private val signal: TransferControl) {
        private var next = 0L

        fun beforeWrite(bytes: Int) {
            if (limitKiB == 0) return
            val now = System.nanoTime()
            val duration = bytes * 1_000_000_000L / (limitKiB * 1024L)
            next = maxOf(now, next) + duration
            while (true) {
                signal.check()
                val remaining = next - System.nanoTime()
                if (remaining <= 0) return
                TimeUnit.NANOSECONDS.sleep(minOf(remaining, 100_000_000))
            }
        }
    }

    private fun rcloneIdleTimeout(profile: ServerProfile, limitKiB: Int): Int {
        // rclone's accounting can wait for an entire request under its token bucket.
        val rateAllowance = if (limitKiB in 1..1024) 4_096_000 / limitKiB else 0
        return profile.dataTimeoutMillis + rateAllowance
    }

    private companion object {
        val idleMonitor = ScheduledThreadPoolExecutor(1) { work ->
            Thread(work, "rclone-idle").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }

}
