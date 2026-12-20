package com.freeftp.app.engine

import android.content.Context
import com.freeftp.core.Credentials
import com.freeftp.core.Protocol
import com.freeftp.core.ServerProfile
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.json.JSONObject

internal fun params(vararg items: Pair<String, Any>): JSONObject = JSONObject(mapOf(*items))

class RcloneProcess(context: Context, private val hostKeys: SshHostKeys, private val globalProxy: () -> String) {
    private val executable = File(context.applicationInfo.nativeLibraryDir, "librclone.so").absolutePath
    private val obscuredPasswords = ConcurrentHashMap<String, String>()
    private val directory = File(context.filesDir, "rclone").apply {
        mkdirs()
        listFiles { file -> file.name.startsWith("pair-") && file.name.endsWith(".conf") }
            ?.forEach { it.delete() }
    }
    val version: String by lazy { start(emptyMap(), listOf("version")).use { it.output() }.lineSequence().first() }

    fun proxy(choice: String) = com.freeftp.core.NetworkProxy.resolve(choice, globalProxy())

    fun remoteEnvironment(profile: ServerProfile): Map<String, String> =
        (if (profile.protocol == Protocol.CLOUD) {
            val key = (profile.credentials as com.freeftp.core.Credentials.Password).password
            cloudEnvironment(key).also { check(cloudFile(key).isFile) { "云存储配置缺失，请重新授权" } }
        } else buildSiteConfig(profile, ::obscure) { hostKeys.publicKey(profile) }
            .mapKeys { "RCLONE_CONFIG_SITE_${it.key}" }) + buildMap {
                putAll(com.freeftp.core.NetworkProxy.environment(proxy(profile.networkProxy), profile.protocol))
                put("RCLONE_CONTIMEOUT", "${profile.connectTimeoutMillis}ms")
                put("RCLONE_TIMEOUT", "${profile.dataTimeoutMillis}ms")
                put("RCLONE_LOW_LEVEL_RETRIES", profile.lowLevelRetries.toString())
                if (profile.protocol == Protocol.WEBDAV && profile.trustAllCertificates) {
                    put("RCLONE_NO_CHECK_CERTIFICATE", "true")
                }
            }

    internal fun cloudFile(key: String): File {
        val id = UUID.nameUUIDFromBytes(key.toByteArray())
        return File(directory, "$id.conf")
    }

    internal fun removeCloud(profile: ServerProfile) {
        if (profile.protocol == Protocol.CLOUD) {
            val key = (profile.credentials as? com.freeftp.core.Credentials.Password)?.password ?: return
            cloudFile(key).delete()
        }
    }

    internal fun cloudEnvironment(key: String) = mapOf("VIBE_CONFIG_KEY" to key)

    internal fun pairedControl(
        source: ServerProfile,
        destination: ServerProfile,
        optimizeDestinationSftpWrites: Boolean = false,
    ): RclonePairControl {
        val sourceName = "vibetransfer_src"
        val destinationName = "vibetransfer_dst"
        val destinationProfile = if (optimizeDestinationSftpWrites) {
            optimizeSftpForCopy(destination)
        } else {
            destination
        }
        val config = buildString {
            append(remoteConfigSection(sourceName, source))
            append(remoteConfigSection(destinationName, destinationProfile))
        }
        val configFile = File(directory, "pair-${UUID.randomUUID()}.conf")
        configFile.writeText(config)
        runCatching { android.system.Os.chmod(configFile.absolutePath, 0x180) }
        try {
            val environment = pairEnvironment(source, destinationProfile, sourceName, destinationName) +
                mapOf("VIBE_CONFIG_PATH" to configFile.absolutePath)
            val timeout = maxOf(
                source.connectTimeoutMillis + source.dataTimeoutMillis,
                destinationProfile.connectTimeoutMillis + destinationProfile.dataTimeoutMillis,
            )
            val control = control(environment, serveFiles = false)
            return RclonePairControl(
                control = control,
                configFile = configFile,
                source = RcloneEndpoint(rcloneRemoteRoot(source, sourceName)),
                destination = RcloneEndpoint(rcloneRemoteRoot(destinationProfile, destinationName)),
                timeoutMillis = timeout,
            )
        } catch (e: Exception) {
            configFile.delete()
            throw e
        }
    }

    private fun remoteConfigSection(remoteName: String, profile: ServerProfile): String {
        val values = if (profile.protocol == Protocol.CLOUD) {
            val key = (profile.credentials as? Credentials.Password)?.password
                ?: error("云存储配置缺失，请重新授权")
            check(cloudFile(key).isFile) { "云存储配置缺失，请重新授权" }
            control(cloudEnvironment(key), serveFiles = false).use { control ->
                val response = control.call("config/get", params("name" to "site"))
                buildMap {
                    for (key in response.keys()) {
                        val value = response.opt(key)
                        if (value is String) put(key, value)
                    }
                }
            }
        } else {
            buildSiteConfig(profile, ::obscure) { hostKeys.publicKey(profile) }
        }
        return renderRcloneConfigSection(remoteName, values)
    }

    private fun pairEnvironment(
        source: ServerProfile,
        destination: ServerProfile,
        sourceName: String,
        destinationName: String,
    ): Map<String, String> = buildMap {
        put("RCLONE_CONTIMEOUT", "${maxOf(source.connectTimeoutMillis, destination.connectTimeoutMillis)}ms")
        put("RCLONE_TIMEOUT", "${maxOf(source.dataTimeoutMillis, destination.dataTimeoutMillis)}ms")
        put("RCLONE_LOW_LEVEL_RETRIES", maxOf(source.lowLevelRetries, destination.lowLevelRetries).toString())

        val remotes = listOf(sourceName to source, destinationName to destination)
        for ((name, profile) in remotes) {
            val endpoint = proxy(profile.networkProxy)
            if (endpoint.isNotEmpty() && (profile.protocol.isFtpFamily || profile.protocol == Protocol.SFTP)) {
                put("RCLONE_CONFIG_${name.uppercase()}_SOCKS_PROXY", endpoint)
            }
        }

        val httpRemotes = remotes.filter {
            it.second.protocol == Protocol.WEBDAV || it.second.protocol == Protocol.CLOUD
        }
        val httpProxies = httpRemotes.map { proxy(it.second.networkProxy) }.distinct()
        check(httpProxies.size <= 1) { "跨服务器操作要求两个 HTTP 站点的代理设置一致" }
        if (httpProxies.singleOrNull()?.isNotEmpty() == true) {
            val endpoint = httpProxies.single()
            put("HTTP_PROXY", "socks5://$endpoint")
            put("HTTPS_PROXY", "socks5://$endpoint")
        }

        val smbProxies = remotes.filter { it.second.protocol == Protocol.SMB }
            .map { proxy(it.second.networkProxy) }.distinct()
        check(smbProxies.size <= 1) { "跨服务器操作要求两个 SMB 站点的代理设置一致" }
        if (smbProxies.singleOrNull()?.isNotEmpty() == true) {
            put("VIBE_SMB_SOCKS", smbProxies.single())
        }

        val certificateModes = httpRemotes.map {
            it.second.protocol == Protocol.WEBDAV && it.second.trustAllCertificates
        }.distinct()
        check(certificateModes.size <= 1) { "跨服务器操作要求两个 HTTP 站点的证书校验设置一致" }
        if (certificateModes.singleOrNull() == true) {
            put("RCLONE_NO_CHECK_CERTIFICATE", "true")
        }
    }

    fun control(environment: Map<String, String>, serveFiles: Boolean = false, attempt: com.freeftp.app.ConnectionAttempt? = null): RcloneControl {
        val username = UUID.randomUUID().toString()
        val password = UUID.randomUUID().toString()
        val child = start(
            environment + mapOf("RCLONE_RC_USER" to username, "RCLONE_RC_PASS" to password),
            // Foreground copy/move otherwise inherits rclone's conservative 4-transfer,
            // 16 MiB-buffer defaults. Eight transfers keep read-ahead bounded to 64 MiB.
            listOf(
                "rcd",
                "--rc-addr", "127.0.0.1:0",
                "--log-level", "INFO",
                "--transfers", "8",
                "--checkers", "16",
                "--buffer-size", "8M",
            ) +
                if (serveFiles) listOf("--rc-serve") else emptyList(),
        )
        try {
            attempt?.watch { child.process.destroy() }
            val port = child.controlPort()
            val auth = Base64.getEncoder().encodeToString("$username:$password".toByteArray())
            return RcloneControl(child, port, auth).also { it.call("core/version") }
        } catch (e: Exception) {
            child.close()
            throw e
        }
    }

    fun start(environment: Map<String, String>, arguments: List<String>, watch: Boolean = true): RcloneChild {
        check(File(executable).canExecute()) { "这个 APK 缺少适合此设备的 rclone 引擎" }
        val configPath = environment["VIBE_CONFIG_PATH"]
            ?: environment["VIBE_CONFIG_KEY"]?.let { cloudFile(it).absolutePath }
            ?: "/dev/null"
        val builder = ProcessBuilder(
            listOf(executable, "--config", configPath, "--cache-dir", directory.absolutePath,
                "--retries", "1") + arguments,
        ).directory(directory)
        builder.environment().apply {
            keys.removeAll { it.startsWith("RCLONE_") }
            keys.removeAll { it.lowercase() in setOf("http_proxy", "https_proxy", "all_proxy", "no_proxy") }
            putAll(environment)
            put("VIBETRANSFER_WATCH_STDIN", if (watch) "1" else "0")
        }
        return RcloneChild(builder.start())
    }

    internal fun obscure(password: String): String {
        if (password.isEmpty()) return ""
        require(password.none { it == '\n' || it == '\r' }) { "rclone 密码不能包含换行" }
        return obscuredPasswords.getOrPut(password) {
            start(emptyMap(), listOf("obscure", "-"), watch = false).use { child ->
                child.process.outputStream.use { it.write("$password\n".toByteArray()) }
                child.output().trimEnd()
            }
        }
    }
}

class RcloneChild(val process: Process) : Closeable {
    internal val authUrls = LinkedBlockingQueue<String>(1)
    private val port = LinkedBlockingQueue<Int>(1)
    private val diagnostics = ArrayDeque<String>(8)
    private val stderr = thread(name = "rclone-stderr", isDaemon = true) {
        try {
            process.errorStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.startsWith("VIBE_AUTH ")) {
                        authUrls.offer(line.removePrefix("VIBE_AUTH "))
                        return@forEach
                    }
                    CONTROL_PORT.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { port.offer(it) }
                    synchronized(diagnostics) {
                        if (diagnostics.size == 8) diagnostics.removeFirst()
                        diagnostics.addLast(line.take(512))
                    }
                }
            }
        } catch (_: java.io.IOException) {
            // Expected when the application terminates the child.
        } finally {
            port.offer(0)
        }
    }

    fun controlPort(): Int =
        port.poll(10, TimeUnit.SECONDS)?.takeIf { it > 0 } ?: error(errorText("rclone RC 无法启动"))

    fun output(): String {
        val result = process.inputStream.bufferedReader().use { it.readText() }
        finish()
        return result
    }

    fun finish() {
        val exit = process.waitFor()
        stderr.join(1000)
        check(exit == 0) { errorText("rclone 退出，状态 $exit") }
    }

    private fun errorText(fallback: String): String =
        synchronized(diagnostics) { diagnostics.lastOrNull()?.ifBlank { fallback } ?: fallback }

    override fun close() {
        if (process.isAlive) process.destroyForcibly()
        runCatching { process.outputStream.close() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        process.waitFor(5, TimeUnit.SECONDS)
    }

    private companion object {
        val CONTROL_PORT = Regex("Serving remote control on http://127\\.0\\.0\\.1:(\\d+)")
    }
}

class RcloneControl(
    internal val child: RcloneChild,
    private val port: Int,
    private val auth: String,
) : Closeable {
    internal fun uploadFile(
        fs: String,
        remote: String,
        fileName: String,
        input: java.io.InputStream,
        length: Long,
        timeout: Int,
        onInterrupt: ((() -> Unit)?) -> Unit = {},
        onChunk: (Int, () -> Unit) -> Unit = { _, _ -> },
        onProgress: (Long) -> Unit = {},
    ) {
        require(fileName.none { it == '\r' || it == '\n' }) { "文件名不能包含换行" }
        val boundary = "----Vibetransfer${UUID.randomUUID().toString().replace("-", "")}"
        val escapedName = fileName.replace("\\", "\\\\").replace("\"", "\\\"")
        val header = (
            "--$boundary\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"$escapedName\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
            ).toByteArray(Charsets.UTF_8)
        val footer = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val query = "fs=${URLEncoder.encode(fs, "UTF-8")}&remote=${URLEncoder.encode(remote, "UTF-8")}"
        // One rcd is shared by concurrent transfers. Only this upload's stats
        // may advance its progress or extend its idle deadline.
        val group = "upload-${UUID.randomUUID()}"
        val groupArgs = params("group" to group)
        // The synchronous RC response is silent until the backend finishes.
        // Enforce inactivity below instead of timing out the entire response.
        val connection = connect("operations/uploadfile?$query&_group=$group", 0)
        val finished = CountDownLatch(1)
        val timedOut = AtomicBoolean(false)
        val progress = UploadProgress(length, timeout)
        val watchdog = thread(name = "rclone-upload-watchdog", isDaemon = true) {
            while (!finished.await(500, TimeUnit.MILLISECONDS)) {
                // Rcat counts bytes consumed by the backend after read-ahead.
                // A successful stats request alone is not transfer activity.
                val bytes = runCatching {
                    call("core/stats", groupArgs, 1_000).optLong("bytes", 0L)
                }.getOrDefault(0L)
                if (finished.count == 0L) break
                progress.sample(bytes, onProgress)
                if (progress.idle()) {
                    timedOut.set(true)
                    runCatching { call("job/stopgroup", groupArgs, 1_000) }
                    connection.disconnect()
                    return@thread
                }
            }
        }
        try {
            onInterrupt { connection.disconnect() }
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(header.size.toLong() + length + footer.size)
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use { output ->
                output.write(header)
                val buffer = ByteArray(256 * 1024)
                var written = 0L
                while (written < length) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), length - written).toInt())
                    if (count < 0) throw java.io.EOFException("源文件比记录的长度短")
                    onChunk(count, progress::activity)
                    output.write(buffer, 0, count)
                    written += count
                    progress.activity()
                }
                if (input.read() >= 0) throw java.io.IOException("源文件已增长，请从头重试")
                output.write(footer)
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (timedOut.get()) throw java.net.SocketTimeoutException()
            if (code !in 200..299) {
                val message = runCatching { JSONObject(body).optString("error") }.getOrNull()
                    .orEmpty().ifBlank { "rclone 上传失败，HTTP $code" }
                error(message.take(1000))
            }
        } catch (e: java.io.IOException) {
            if (timedOut.get()) throw java.io.IOException("上传超时，没有检测到传输进度", e)
            throw e
        } finally {
            finished.countDown()
            onInterrupt(null)
            connection.disconnect()
            watchdog.join()
        }
        progress.sample(length, onProgress)
    }

    internal fun readFile(
        path: String,
        offset: Long,
        count: Long,
        timeout: Int,
        onInterrupt: ((() -> Unit)?) -> Unit = {},
        read: (java.io.InputStream) -> Unit,
    ) {
        val connection = connect(path, timeout)
        try {
            onInterrupt { connection.disconnect() }
            val ranged = offset > 0 || count >= 0
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (ranged) {
                val end = if (count >= 0) (offset + count - 1).toString() else ""
                connection.setRequestProperty("Range", "bytes=$offset-$end")
            }
            val status = connection.responseCode
            check(status == if (ranged) 206 else 200) { "rclone 文件读取失败，HTTP $status" }
            if (ranged) {
                check(connection.getHeaderField("Content-Range").orEmpty().startsWith("bytes $offset-")) {
                    "rclone 返回的读取位置不匹配"
                }
            }
            connection.inputStream.use(read)
        } finally {
            onInterrupt(null)
            connection.disconnect()
        }
    }

    private fun connect(path: String, timeout: Int): HttpURLConnection {
        val connection = URL("http://127.0.0.1:$port/$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
        connection.connectTimeout = 3_000
        connection.readTimeout = timeout
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Authorization", "Basic $auth")
        return connection
    }

    fun call(method: String, arguments: JSONObject = JSONObject(), timeout: Int = 40_000): JSONObject {
        val connection = connect(method, timeout)
        try {
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/json")
            connection.doOutput = true
            connection.outputStream.use { it.write(arguments.toString().toByteArray()) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val result = if (body.isBlank()) JSONObject() else JSONObject(body)
            check(code in 200..299) { result.optString("error", "rclone RC HTTP $code").take(1000) }
            return result
        } finally {
            connection.disconnect()
        }
    }

    override fun close() = child.close()
}
