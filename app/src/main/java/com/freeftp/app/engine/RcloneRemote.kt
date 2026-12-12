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
    private val uploadLimitKiB: Int = 0,
    private var attempt: com.freeftp.app.ConnectionAttempt? = null,
) : RemoteClient {
    private val environment by lazy { engine.remoteEnvironment(profile) }
    private var control: RcloneControl? = null

    val root: String get() = when (profile.protocol) {
        Protocol.SMB -> if (profile.browsesSmbShares) "site:" else "site:${profile.smbShare}/"
        Protocol.WEBDAV, Protocol.CLOUD -> "site:"
        else -> "site:/"
    }

    override val protocol get() = profile.protocol
    override val isConnected get() = control != null

    override fun connect() {
        if (control == null) {
            val rcEnvironment = if (uploadLimitKiB > 0) environment + ("RCLONE_BWLIMIT" to "${uploadLimitKiB}k")
                else environment
            control = engine.control(rcEnvironment, attempt = attempt)
            attempt = null
        }
    }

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

    override fun makeDirectories(path: String) = makeDirectory(path)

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
        limitKiB: Int = 0,
        watchdog: (RcloneChild, (() -> Unit) -> Unit) -> Unit = { _, read -> read {} },
        read: (InputStream, received: () -> Unit) -> Unit,
    ) {
        if (protocol == Protocol.SMB) {
            // Keep the read within RC. Some SMB servers stall on the CLI's session logoff
            // after already returning every requested byte.
            val env = if (limitKiB > 0) environment + ("RCLONE_BWLIMIT" to "${limitKiB}k") else environment
            val objectPath = RemotePath.segments(profile.smbPath(path)).joinToString("/") { Uri.encode(it) }
            engine.control(env, serveFiles = true).use { rc ->
                watchdog(rc.child) { received ->
                    rc.readFile("[site:]/$objectPath", offset, count, profile.dataTimeoutMillis) {
                        read(it, received)
                    }
                }
            }
            return
        }
        engine.start(environment, listOf("cat", "--offset", offset.toString(), "--count", count.toString(),
            "--bwlimit", "${limitKiB}k", "--", operand(path))).use { child ->
            watchdog(child) { received ->
                try {
                    read(child.process.inputStream, received)
                } catch (e: java.io.EOFException) {
                    child.finish()
                    throw e
                }
                child.finish()
            }
        }
    }

    override fun download(
        remotePath: String,
        sink: OutputStream,
        offset: Long,
        listener: ProgressListener,
        cancellation: CancellationSignal,
    ) {
        val total = stat(remotePath).size
        readStream(remotePath, offset) { input, _ ->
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
