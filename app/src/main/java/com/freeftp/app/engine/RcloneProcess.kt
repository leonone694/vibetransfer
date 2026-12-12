package com.freeftp.app.engine

import android.content.Context
import com.freeftp.core.Protocol
import com.freeftp.core.ServerProfile
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Base64
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.json.JSONObject

internal fun params(vararg items: Pair<String, Any>): JSONObject = JSONObject(mapOf(*items))

class RcloneProcess(context: Context, private val hostKeys: SshHostKeys, private val globalProxy: () -> String) {
    private val executable = File(context.applicationInfo.nativeLibraryDir, "librclone.so").absolutePath
    private val directory = File(context.filesDir, "rclone").apply { mkdirs() }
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

    fun control(environment: Map<String, String>, serveFiles: Boolean = false, attempt: com.freeftp.app.ConnectionAttempt? = null): RcloneControl {
        val username = UUID.randomUUID().toString()
        val password = UUID.randomUUID().toString()
        val child = start(
            environment + mapOf("RCLONE_RC_USER" to username, "RCLONE_RC_PASS" to password),
            listOf("rcd", "--rc-addr", "127.0.0.1:0", "--log-level", "INFO") +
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
        val builder = ProcessBuilder(
            listOf(executable, "--config", environment["VIBE_CONFIG_KEY"]?.let { cloudFile(it).absolutePath } ?: "/dev/null", "--cache-dir", directory.absolutePath,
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
        return start(emptyMap(), listOf("obscure", "-"), watch = false).use { child ->
            child.process.outputStream.use { it.write("$password\n".toByteArray()) }
            child.output().trimEnd()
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
