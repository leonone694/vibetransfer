package com.freeftp.app.engine

import android.net.Uri
import com.freeftp.core.CancellationSignal
import com.freeftp.core.ProgressListener
import com.freeftp.core.Protocol
import com.freeftp.core.RemoteClient
import com.freeftp.core.RemoteFile
import com.freeftp.core.RemoteFileAlreadyExistsException
import com.freeftp.core.RemoteFileNotFoundException
import com.freeftp.core.RemotePath
import com.freeftp.core.ServerProfile
import com.freeftp.core.UnsupportedFeatureException
import com.freeftp.core.sortedForDisplay
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import org.json.JSONObject

class RcloneRemote(
    val profile: ServerProfile,
    private val engine: RcloneProcess,
    private val serveFiles: Boolean = false,
    private var attempt: com.freeftp.app.ConnectionAttempt? = null,
) : RemoteClient {
    private val environment by lazy {
        val env = engine.remoteEnvironment(profile)
        // The upload bridge is a loopback HTTP server; never send it through a
        // user-configured HTTP/SOCKS proxy.
        if (env.containsKey("HTTP_PROXY")) env + ("NO_PROXY" to "127.0.0.1,localhost") else env
    }
    private var control: RcloneControl? = null

    val root: String get() = rcloneRemoteRoot(profile, "site")

    override val protocol get() = profile.protocol
    override val isConnected get() = control != null

    @Synchronized
    override fun connect() {
        if (control == null) {
            control = engine.control(environment, serveFiles = serveFiles, attempt = attempt)
            attempt = null
        }
    }

    @Synchronized
    override fun disconnect() {
        control?.close()
        control = null
    }

    fun rc(method: String, parameters: JSONObject): JSONObject {
        connect()
        return checkNotNull(control).call(method, parameters, profile.connectTimeoutMillis + profile.dataTimeoutMillis)
    }

    override fun workingDirectory() = "/"

    override fun list(path: String): List<RemoteFile> {
        val array = rc("operations/list", params(
            "fs" to root, "remote" to relative(path),
            "opt" to params("recurse" to false),
        )).optJSONArray("list") ?: return emptyList()
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            entry(RemotePath.join(path, item.getString("Name")), item)
        }.sortedForDisplay()
    }

    fun statOrNull(path: String): RemoteFile? =
        rc("operations/stat", at(path)).optJSONObject("item")?.let { entry(path, it) }

    override fun stat(path: String) = statOrNull(path) ?: throw RemoteFileNotFoundException(path)

    override fun exists(path: String) = statOrNull(path) != null

    internal fun requireWritable(path: String) {
        require(!profile.browsesSmbShares || RemotePath.segments(path).size > 1) {
            "请先进入共享目录"
        }
    }

    override fun makeDirectory(path: String) {
        requireWritable(path)
        rc("operations/mkdir", at(path))
    }

    override fun makeDirectories(path: String) {
        requireWritable(path)
        var current = RemotePath.ROOT
        for (segment in RemotePath.segments(path)) {
            current = RemotePath.join(current, segment)
            if (exists(current)) continue
            try {
                makeDirectory(current)
            } catch (e: Exception) {
                if (!exists(current)) throw e
            }
        }
    }

    override fun deleteFile(path: String) {
        requireWritable(path)
        rc("operations/deletefile", at(path))
    }

    override fun removeDirectory(path: String) {
        requireWritable(path)
        rc("operations/rmdir", at(path))
    }

    override fun deleteRecursively(path: String) {
        requireWritable(path)
        require(path != "/") { "不能删除站点根目录" }
        if (stat(path).isDirectory) rc("operations/purge", at(path)) else deleteFile(path)
    }

    override fun rename(from: String, to: String) {
        requireWritable(from)
        requireWritable(to)
        if (from == to) return
        if (exists(to)) throw RemoteFileAlreadyExistsException(to)
        if (stat(from).isDirectory) {
            engine.start(environment, listOf("moveto", operand(from), operand(to))).use { it.output() }
        } else {
            rc("operations/movefile", params(
                "srcFs" to root, "srcRemote" to relative(from),
                "dstFs" to root, "dstRemote" to relative(to),
            ))
        }
    }

    internal fun readStream(
        path: String,
        offset: Long,
        count: Long = -1,
        onInterrupt: ((() -> Unit)?) -> Unit = {},
        read: (InputStream) -> Unit,
    ) {
        check(serveFiles) { "this rclone session was not started with --rc-serve" }
        connect()
        checkNotNull(control).readFile(
            rcPath(path), offset, count, profile.dataTimeoutMillis, onInterrupt,
        ) { input -> read(input) }
    }

    internal fun uploadFile(
        path: String,
        input: InputStream,
        length: Long,
        timeoutMillis: Int,
        onInterrupt: ((() -> Unit)?) -> Unit = {},
        onChunk: (Int, () -> Unit) -> Unit = { _, _ -> },
        onProgress: (Long) -> Unit = {},
    ) {
        connect()
        checkNotNull(control).uploadFile(
            fs = root,
            remote = relative(RemotePath.parent(path)),
            fileName = RemotePath.name(path),
            input = input,
            length = length,
            timeout = timeoutMillis,
            onInterrupt = onInterrupt,
            onChunk = onChunk,
            onProgress = onProgress,
        )
    }

    internal fun moveFile(from: String, to: String) {
        rc("operations/movefile", params(
            "srcFs" to root, "srcRemote" to relative(from),
            "dstFs" to root, "dstRemote" to relative(to),
        ))
    }

    /**
     * Copies or moves files and whole folders with rclone RC without going through the
     * persistent transfer queue. Jobs run one at a time in a single stats group so the
     * dialog can show aggregate byte progress, while rclone handles recursive folders.
     */
    fun copyOrMove(
        entries: List<RemoteFile>,
        destination: String,
        kind: RcloneCopyMoveKind,
        onProgress: (RcloneFileOperationProgress) -> Unit,
        cancellation: CancellationSignal = CancellationSignal(),
        allowExistingTarget: Boolean = false,
    ) {
        cancellation.throwIfCancelled()
        val plans = planCopyMove(entries, destination)
        requireWritable(destination)
        val destinationEntry = stat(destination)
        require(destinationEntry.isDirectory) { "目标位置不是文件夹：$destination" }
        for (plan in plans) {
            requireWritable(plan.entry.path)
            requireWritable(plan.targetPath)
            if (!allowExistingTarget && exists(plan.targetPath)) throw RemoteFileAlreadyExistsException(plan.targetPath)
        }
        val endpoint = RcloneEndpoint(root)
        executeRcloneCopyMove(
            channel = RcloneTransferChannel(
                rc = { method, arguments -> rc(method, arguments) },
                source = endpoint,
                destination = endpoint,
            ),
            plans = plans,
            kind = kind,
            ensureTargetDirectory = { plan -> makeDirectories(plan.targetPath) },
            removeMovedDirectory = { path ->
                if (exists(path)) removeDirectory(path)
            },
            onProgress = onProgress,
            cancellation = cancellation,
        )
    }

    private fun rcPath(path: String): String {
        val parts = if (protocol == Protocol.SMB) RemotePath.segments(profile.smbPath(path))
            else RemotePath.segments(path)
        val fs = if (protocol == Protocol.SMB) "site:" else root
        return "[$fs]/" + parts.joinToString("/") { Uri.encode(it) }
    }

    override fun download(
        remotePath: String,
        sink: OutputStream,
        offset: Long,
        listener: ProgressListener,
        cancellation: CancellationSignal,
    ) {
        val total = stat(remotePath).size
        readStream(remotePath, offset) { input ->
            val bytes = ByteArray(128 * 1024)
            var copied = offset
            while (true) {
                cancellation.throwIfCancelled()
                val count = input.read(bytes)
                if (count < 0) break
                sink.write(bytes, 0, count)
                copied += count
                listener.onProgress(copied, total)
            }
        }
    }

    override fun touch(path: String): Unit = throw UnsupportedFeatureException("touch")

    override fun setModificationTime(path: String, epochMillis: Long): Unit =
        throw UnsupportedFeatureException("set modification time")

    override fun setPermissions(path: String, mode: Int): Unit = throw UnsupportedFeatureException("chmod")

    override fun upload(
        source: InputStream,
        remotePath: String,
        size: Long,
        offset: Long,
        listener: ProgressListener,
        cancellation: CancellationSignal,
    ): Unit = throw UnsupportedFeatureException("stream upload through the browser")

    private fun entry(path: String, item: JSONObject) = RemoteFile(
        path = path,
        isDirectory = item.getBoolean("IsDir"),
        size = item.optLong("Size", -1),
        mimeType = item.optString("MimeType").takeIf { it.isNotBlank() },
        modifiedEpochMillis = item.optString("ModTime").takeUnless { it.startsWith("0001") }
            ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
    )

    private fun at(path: String) = params("fs" to root, "remote" to relative(path))

    private fun operand(path: String) = root + relative(path)

    companion object {
        fun relative(path: String) = RemotePath.normalize(path).trimStart('/')
    }
}
