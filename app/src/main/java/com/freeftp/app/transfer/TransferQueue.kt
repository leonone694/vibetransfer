package com.freeftp.app.transfer

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.AtomicFile
import android.widget.Toast
import com.freeftp.app.engine.RcloneProcess
import com.freeftp.app.engine.SshHostKeys
import com.freeftp.app.settings.AppSettingsStore
import com.freeftp.app.storage.DownloadLocation
import com.freeftp.app.storage.DownloadLocationStore
import com.freeftp.app.storage.DownloadPublisher
import com.freeftp.core.Protocol
import com.freeftp.core.RemotePath
import com.freeftp.core.ServerProfile
import com.freeftp.core.store.ServerProfileRepository
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class TransferQueue(
    private val context: Context,
    private val profiles: ServerProfileRepository,
    private val downloads: DownloadLocationStore,
    private val settings: AppSettingsStore,
    engine: RcloneProcess,
    hostKeys: SshHostKeys,
) {
    private val file = AtomicFile(File(context.filesDir, "transfers.json"))
    private val publisher = DownloadPublisher(context, downloads)
    private val sessions = TransferSessions(engine, hostKeys)
    private val runner = TransferRunner(context, sessions, publisher)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val actions = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val lock = Any()
    private val writerLock = ReentrantLock()
    private val writerReady = writerLock.newCondition()
    private val writer = Executors.newSingleThreadExecutor { work ->
        Thread(work, "transfer-queue-writer").apply { isDaemon = true }
    }

    private val migrated = mutableListOf<TransferTask>()
    private val restored = restore()
    private val _tasks = MutableStateFlow(restored.first)
    val transfers = _tasks.asStateFlow()
    private val _isPaused = MutableStateFlow(restored.second)
    val isPaused = _isPaused.asStateFlow()

    private val running = mutableMapOf<String, RunningTask>()
    private var cachedSitesRevision = -1L
    private var cachedSites = emptyMap<String, ServerProfile>()
    private var queuedWrite: QueuedWrite? = null
    private var writeVersion = 0L
    private var persistedVersion = 0L
    private var writeFailure: Throwable? = null
    private var writerActive = false
    private var flushRequested = false

    init {
        File(context.filesDir, "transfer-work").deleteRecursively()
        if (migrated.isNotEmpty()) modify(start = false) {
            save(_tasks.value)
            discardBatch(migrated)
            migrated.clear()
        }
    }

    private data class RunningTask(val remoteTarget: RemoteTarget?, val signal: TransferControl)

    private data class RemoteTarget(val service: String, val host: String, val port: Int, val path: String)

    private data class QueuedWrite(val version: Long, val tasks: List<TransferTask>, val paused: Boolean)

    private enum class Persistence { NONE, ASYNC, SYNC }

    fun download(profile: ServerProfile, files: List<Pair<String, String>>) {
        val destination = when (val current = downloads.current) {
            DownloadLocation.PublicDownloads -> "downloads"
            DownloadLocation.AppStorage -> "app"
            is DownloadLocation.UserFolder -> current.treeUri.toString()
        }
        modify {
            val tasks = files.map { (remote, relativePath) ->
                task(profile, remote, relativePath, TransferEngine.RCLONE_DOWNLOAD).copy(treeUri = destination)
            }
            save(_tasks.value + tasks)
        }
    }

    fun upload(profile: ServerProfile, uri: Uri, remotePath: String) {
        enqueueUploads(profile, uri, listOf(remotePath to uri), false)
    }

    fun uploadFolder(profile: ServerProfile, folder: FolderUpload) {
        if (folder.files.isNotEmpty()) enqueueUploads(profile, folder.tree, folder.files, true)
    }

    private fun enqueueUploads(profile: ServerProfile, uri: Uri, files: List<Pair<String, Uri>>, tree: Boolean) {
        val engine = if (profile.protocol == Protocol.SFTP && profile.resumableSftpUploads) {
            TransferEngine.SSHJ_UPLOAD
        } else {
            TransferEngine.RCLONE_UPLOAD
        }
        modify {
            val grant = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, grant)
            val shared = if (tree) uri.toString() else null
            save(_tasks.value + files.map { (path, source) ->
                task(profile, path, source.toString(), engine).copy(treeUri = shared)
            })
        }
    }

    private fun task(profile: ServerProfile, remote: String, local: String, engine: TransferEngine): TransferTask {
        val row = TransferTask(
            id = UUID.randomUUID().toString(),
            profileId = profile.id,
            profileRevision = profile.transferRevision,
            siteName = profile.name,
            remotePath = RemotePath.normalize(remote),
            localPath = local,
            engine = engine,
        )
        return if (_isPaused.value || !settings.current.startOnEnqueue) row.copy(state = heldState(row)) else row
    }

    fun pauseAll() = holdQueue(forceStop = false)

    internal fun onServiceTimeout() = holdQueue(forceStop = true)

    private fun holdQueue(forceStop: Boolean) = modify(start = false) {
        val pending = _tasks.value.map { task ->
            when (task.state) {
                TransferState.RUNNING -> if (forceStop || task.resumable) task.copy(state = TransferState.STOPPING) else task
                TransferState.QUEUED -> task.copy(state = heldState(task))
                else -> task
            }
        }
        save(pending, paused = true)
        pending.filter { it.state == TransferState.STOPPING && (forceStop || it.resumable) }.forEach {
            running[it.id]?.signal?.request(TransferControl.Action.PAUSE)
        }
    }

    fun resumeAll() = modify {
        if (_tasks.value.any { it.state == TransferState.STOPPING }) return@modify
        save(_tasks.value.map {
            if (it.state == TransferState.PAUSED) it.requeued() else it
        }, paused = false)
    }

    fun pause(id: String) = modify(start = false) {
        val task = current(id)
        if (task.resumable || task.state == TransferState.QUEUED) interrupt(id, TransferControl.Action.PAUSE)
    }

    fun stopUpload(id: String) = modify(start = false) {
        interrupt(id, TransferControl.Action.PAUSE)
    }

    fun cancel(id: String) = modify(start = false) { interrupt(id, TransferControl.Action.CANCEL) }

    fun cancelAll(ids: Set<String>) = modify(start = false) {
        val pending = _tasks.value.filter { it.state.canCancel && it.id in ids }
        val stopped = pending.filterNot { it.id in running }
        save(_tasks.value.map {
            when {
                !it.state.canCancel || it.id !in ids -> it
                it.id in running -> it.copy(state = TransferState.STOPPING)
                else -> it.copy(state = TransferState.CANCELLED, speed = 0)
            }
        })
        pending.forEach { running[it.id]?.signal?.request(TransferControl.Action.CANCEL) }
        discardBatch(stopped)
    }

    private fun interrupt(id: String, action: TransferControl.Action) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        val cancellation = action == TransferControl.Action.CANCEL
        when (task.state) {
            TransferState.RUNNING, TransferState.STOPPING -> {
                put(task.copy(state = TransferState.STOPPING))
                running[id]?.signal?.request(action)
            }
            TransferState.QUEUED, TransferState.PAUSED, TransferState.STOPPED -> {
                val state = if (cancellation) TransferState.CANCELLED else heldState(task)
                put(task.copy(state = state))
                if (cancellation) discardLocal(task)
            }
            else -> Unit
        }
    }

    fun retry(id: String, fromStart: Boolean = false) = modify {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return@modify
        if (task.state !in setOf(TransferState.PAUSED, TransferState.STOPPED, TransferState.FAILED)) return@modify
        if (task.committing || (task.restartRequired && !fromStart)) return@modify
        if (fromStart && task.outputPending) publisher.abort(task.outputUri)
        save(_tasks.value.map { if (it.id == id) task.requeued(fromStart) else it }, paused = false)
    }

    fun retryFailed(ids: Set<String>, includeRestarts: Boolean) = modify {
        val before = _tasks.value
        val after = before.retryFailures(ids, includeRestarts, publisher::abort)
        if (before != after) save(after, paused = false)
    }

    fun clearHistory(state: TransferState, ids: Set<String>) = modify(start = false) {
        if (state.isTerminal) removeIf { it.state == state && it.id in ids }
    }

    fun remove(id: String) = modify(start = false) { removeIf { it.id == id && it.state.isTerminal } }

    private fun removeIf(predicate: (TransferTask) -> Boolean) {
        val (removed, retained) = _tasks.value.partition(predicate)
        if (removed.isEmpty()) return
        save(retained)
        // Completed, cancelled and skipped tasks already released their grants.
        discardBatch(removed.filter { it.state == TransferState.FAILED })
    }

    private val TransferTask.grantUri get() = treeUri ?: localPath
    private val TransferTask.needsGrant get() = engine != TransferEngine.RCLONE_DOWNLOAD &&
        (!state.isTerminal || state == TransferState.FAILED)

    private fun discardBatch(tasks: List<TransferTask>) {
        if (tasks.isEmpty()) return
        val grants = mutableSetOf<String>()
        for (task in tasks) {
            if (task.outputPending) publisher.abort(task.outputUri)
            if (task.engine != TransferEngine.RCLONE_DOWNLOAD) grants.add(task.grantUri)
        }
        // Thousands of files from one folder share a single SAF permission.
        for (task in _tasks.value) if (task.needsGrant) grants.remove(task.grantUri)
        grants.forEach(::releaseGrant)
    }

    private fun discardLocal(task: TransferTask) {
        if (task.outputPending) publisher.abort(task.outputUri)
        if (task.engine == TransferEngine.RCLONE_DOWNLOAD) return
        val grant = task.grantUri
        if (_tasks.value.none { it.needsGrant && it.grantUri == grant }) releaseGrant(grant)
    }

    private fun releaseGrant(grant: String) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(grant), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun heldState(task: TransferTask): TransferState = if (task.resumable || task.state == TransferState.QUEUED) {
        TransferState.PAUSED
    } else {
        TransferState.STOPPED
    }

    private fun modify(start: Boolean = true, change: () -> Unit) {
        actions.launch {
            try {
                val ready = synchronized(lock) {
                    change()
                    start && !_isPaused.value && _tasks.value.any { it.state == TransferState.QUEUED }
                }
                if (ready) withContext(Dispatchers.Main) { TransferService.start(context) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, e.message ?: "无法更新传输队列", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    internal fun startWorkers() = synchronized(lock) { scheduleLocked() }

    private fun scheduleLocked() {
        val preferences = settings.current
        var slots = preferences.parallelTasks - running.size
        if (_isPaused.value || slots <= 0) return
        val candidates = _tasks.value
        val sites = cachedSitesLocked()
        val occupied = running.values.mapNotNull { it.remoteTarget }.toMutableSet()
        for (next in candidates) {
            if (next.state != TransferState.QUEUED || next.id in running) continue
            val site = sites[next.profileId]
            val target = site?.let {
                val service = if (it.protocol.isFtpFamily) "ftp" else it.protocol.name
                when (it.protocol) {
                    Protocol.SMB -> RemoteTarget(service, it.host.lowercase(), it.port,
                        it.smbPath(next.remotePath).lowercase())
                    Protocol.WEBDAV -> {
                        val url = com.freeftp.core.parseWebDavUrl(it.host)
                        if (url == null) null else RemoteTarget(
                            url.scheme.lowercase(), url.host.lowercase(), if (url.port > 0) url.port else it.port,
                            url.path.trimEnd('/') + next.remotePath,
                        )
                    }
                    else -> RemoteTarget(service, it.host.lowercase(), it.port, next.remotePath)
                }
            }
            if (target != null && target in occupied) continue
            val signal = TransferControl()
            put(next.copy(state = TransferState.RUNNING), Persistence.ASYNC)
            running[next.id] = RunningTask(target, signal)
            if (target != null) occupied.add(target)
            val limit = if (next.engine == TransferEngine.RCLONE_DOWNLOAD) {
                preferences.downloadKiBPerSecond
            } else {
                preferences.uploadKiBPerSecond
            }
            scope.launch { run(next, site, signal, limit) }
            if (--slots == 0) break
        }
    }

    private fun run(task: TransferTask, profile: ServerProfile?, signal: TransferControl, limit: Int) {
        val id = task.id
        val updates = object : TransferRunner.Updates {
            private var lastTime = SystemClock.elapsedRealtime()
            private var lastBytes = task.transferred

            override fun persist(transform: (TransferTask) -> TransferTask) {
                synchronized(lock) {
                    put(transform(current(id)), Persistence.ASYNC)
                }
            }

            override fun progress(bytes: Long, total: Long) {
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastTime
                if (elapsed < 350) return
                val speed = ((bytes - lastBytes).coerceAtLeast(0) * 1_000) / elapsed
                synchronized(lock) { put(current(id).copy(transferred = bytes, total = total, speed = speed), Persistence.NONE) }
                lastTime = now
                lastBytes = bytes
            }

            override fun commit() {
                synchronized(lock) {
                    signal.check()
                    put(current(id).copy(state = TransferState.SAVING, committing = true, speed = 0), Persistence.ASYNC)
                }
            }
        }
        try {
            checkNotNull(profile) { "站点已删除，请重新创建任务" }
            check(task.profileRevision == profile.transferRevision) { "站点连接配置已变化，请重新创建任务" }
            val output = runner.run(task, profile, signal, limit, updates)
            synchronized(lock) {
                val row = current(id)
                val completed = row.copy(
                    state = TransferState.COMPLETED, checkpoint = row.total, transferred = row.total,
                    outputUri = output, outputPending = false, committing = false,
                    abandonedRemotePart = false, speed = 0,
                )
                put(completed, Persistence.ASYNC)
                discardLocal(completed)
            }
        } catch (e: Exception) {
            synchronized(lock) {
                val row = current(id)
                val intent = signal.action
                val state = when (intent) {
                    TransferControl.Action.PAUSE -> heldState(row)
                    TransferControl.Action.CANCEL -> TransferState.CANCELLED
                    null -> if (row.isDuplicate(e)) TransferState.SKIPPED else TransferState.FAILED
                }
                val error = when {
                    row.committing -> "无法确认提交结果，请在目标目录检查文件。"
                    state == TransferState.SKIPPED -> null
                    intent == null -> e.message?.take(1000) ?: "传输失败"
                    else -> null
                }
                val updated = row.copy(
                    state = state, error = error, speed = 0,
                    restartRequired = e is RestartRequired || row.restartRequired,
                    transferred = if (row.resumable) row.checkpoint else row.transferred,
                )
                if (state == TransferState.FAILED && settings.current.holdQueueOnFailure) {
                    save(_tasks.value.map {
                        when {
                            it.id == id -> updated
                            it.state == TransferState.QUEUED -> it.copy(state = heldState(it))
                            else -> it
                        }
                    }, paused = true)
                } else {
                    put(updated, Persistence.ASYNC)
                }
                if (state == TransferState.CANCELLED || state == TransferState.SKIPPED) discardLocal(updated)
            }
        } finally {
            synchronized(lock) {
                running.remove(id)
                scheduleLocked()
            }
        }
    }

    private fun current(id: String) = _tasks.value.first { it.id == id }

    private fun put(task: TransferTask, persistence: Persistence = Persistence.SYNC): Long? {
        val tasks = _tasks.value.map { if (it.id == task.id) task else it }
        _tasks.value = tasks
        if (persistence == Persistence.NONE) return null
        val version = queueWrite(tasks, _isPaused.value, flush = persistence == Persistence.SYNC)
        if (persistence == Persistence.SYNC) awaitWrite(version)
        return version
    }

    private fun save(tasks: List<TransferTask>, paused: Boolean = _isPaused.value): Long {
        _tasks.value = tasks
        _isPaused.value = paused
        val version = queueWrite(tasks, paused, flush = true)
        awaitWrite(version)
        return version
    }

    private fun queueWrite(tasks: List<TransferTask>, paused: Boolean, flush: Boolean): Long = writerLock.withLock {
        val version = ++writeVersion
        queuedWrite = QueuedWrite(version, tasks, paused)
        if (flush) flushRequested = true
        if (!writerActive) {
            writerActive = true
            writer.execute(::drainWrites)
        }
        writerReady.signalAll()
        version
    }

    private fun awaitWrite(version: Long) = writerLock.withLock {
        while (persistedVersion < version) writerReady.await()
        writeFailure?.let { throw java.io.IOException("无法保存传输队列", it) }
    }

    private fun drainWrites() {
        while (true) {
            val next = writerLock.withLock {
                if (queuedWrite == null) {
                    writerActive = false
                    flushRequested = false
                    writerReady.signalAll()
                    return
                }
                val deadline = System.nanoTime() + 500_000_000L
                while (!flushRequested) {
                    val remaining = deadline - System.nanoTime()
                    if (remaining <= 0) break
                    writerReady.awaitNanos(remaining)
                }
                val pending = queuedWrite
                if (pending == null) {
                    writerActive = false
                    writerReady.signalAll()
                    return
                }
                flushRequested = false
                queuedWrite = null
                pending
            }
            try {
                writeSnapshot(next.tasks, next.paused)
                writerLock.withLock {
                    persistedVersion = next.version
                    writeFailure = null
                    writerReady.signalAll()
                }
            } catch (error: Throwable) {
                writerLock.withLock {
                    persistedVersion = next.version
                    writeFailure = error
                    writerReady.signalAll()
                }
                android.util.Log.e("Vibetransfer", "Could not save the transfer queue", error)
            }
        }
    }

    private fun writeSnapshot(tasks: List<TransferTask>, paused: Boolean) {
        val contents = JSONObject().put("paused", paused).put("tasks", JSONArray(tasks.map { it.toJson() }))
        val output = file.startWrite()
        try {
            output.write(contents.toString().toByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }

    private fun cachedSitesLocked(): Map<String, ServerProfile> {
        if (cachedSitesRevision != profiles.revision) {
            cachedSites = profiles.load().associateBy { it.id }
            cachedSitesRevision = profiles.revision
        }
        return cachedSites
    }

    private fun restore(): Pair<List<TransferTask>, Boolean> {
        val contents = try {
            JSONObject(String(file.readFully()))
        } catch (_: FileNotFoundException) {
            return emptyList<TransferTask>() to false
        } catch (e: Exception) {
            android.util.Log.e("Vibetransfer", "Could not read the transfer queue", e)
            return emptyList<TransferTask>() to false
        }
        val entries = contents.getJSONArray("tasks")
        val tasks = List(entries.length()) { index ->
            val task = TransferTask.fromJson(entries.getJSONObject(index))
            if (task.isLegacyDuplicate()) {
                migrated.add(task)
                task.copy(state = TransferState.SKIPPED, error = null)
            } else when (task.state) {
                TransferState.SAVING -> task.copy(
                    state = TransferState.FAILED,
                    error = "保存过程被中断，请在目标目录核对文件。",
                )
                TransferState.QUEUED, TransferState.RUNNING, TransferState.STOPPING ->
                    task.copy(state = heldState(task), error = "应用退出，等待手动继续")
                else -> task
            }
        }
        return tasks to contents.optBoolean("paused")
    }
}
