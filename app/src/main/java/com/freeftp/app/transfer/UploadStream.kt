package com.freeftp.app.transfer

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Serves the upload source to rclone over loopback so `operations/copyurl` can
 * stream it without a second copy in app storage. Only this instance's random
 * path is served, and only to rclone running on the same device.
 */
internal class UploadStream(
    private val source: UploadSource,
    private val rateLimit: (Int) -> Unit = {},
) : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val token = UUID.randomUUID().toString()
    private val sent = AtomicLong(0)
    private val failure = AtomicReference<Throwable?>(null)
    private val closed = AtomicBoolean(false)
    private val worker = thread(name = "upload-stream", isDaemon = true) { serve() }

    @Volatile
    private var client: Socket? = null

    @Volatile
    private var sourceInput: InputStream? = null

    val url: String = "http://127.0.0.1:${server.localPort}/$token"

    private fun serve() {
        try {
            while (!closed.get()) {
                val connection = server.accept()
                client = connection
                connection.use { socket ->
                    socket.soTimeout = 10_000
                    if (!handle(socket)) return@use
                }
                if (sent.get() >= source.length) return
            }
        } catch (e: Throwable) {
            if (!closed.get()) failure.compareAndSet(null, e)
        }
    }

    /** Returns true if the request was a complete GET and the connection may continue. */
    private fun handle(socket: Socket): Boolean {
        val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val request = reader.readLine() ?: return false
        val parts = request.split(' ')
        val method = parts.getOrNull(0)
        val path = parts.getOrNull(1)
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
        if (path != "/$token") {
            respond(socket, "HTTP/1.1 404 Not Found", 0)
            return false
        }
        if (method == "HEAD") {
            respond(socket, "HTTP/1.1 200 OK", source.length)
            return false
        }
        if (method != "GET") {
            respond(socket, "HTTP/1.1 405 Method Not Allowed", 0)
            return false
        }

        val output = socket.getOutputStream()
        output.write(
            ("HTTP/1.1 200 OK\r\n" +
                "Content-Type: application/octet-stream\r\n" +
                "Content-Length: ${source.length}\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
        )
        output.flush()
        sent.set(0)
        val buffer = ByteArray(256 * 1024)
        source.open().use { input ->
            sourceInput = input
            try {
                var remaining = source.length
                while (!closed.get() && remaining > 0) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (count < 0) break
                    rateLimit(count)
                    output.write(buffer, 0, count)
                    sent.addAndGet(count.toLong())
                    remaining -= count
                }
                if (remaining == 0L && input.read() >= 0) {
                    throw IOException("源文件已增长，请从头重试")
                }
                output.flush()
            } catch (e: IOException) {
                // rclone may close the socket after reading the final byte; only a
                // short write is a real source-stream failure.
                if (sent.get() < source.length) throw e
            } finally {
                sourceInput = null
            }
        }
        return true
    }

    private fun respond(socket: Socket, status: String, length: Long) {
        val header = buildString {
            append(status).append("\r\n")
            if (length > 0) append("Content-Length: ").append(length).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        socket.getOutputStream().apply {
            write(header.toByteArray(Charsets.ISO_8859_1))
            flush()
        }
    }

    fun verify() {
        worker.join(1_000)
        failure.get()?.let { throw IOException("读取源文件失败：${it.message}", it) }
        if (sent.get() != source.length) throw RestartRequired("源文件大小已变化，请从头重试")
    }

    fun failure(): Throwable? = failure.get()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { server.close() }
        runCatching { client?.close() }
        runCatching { sourceInput?.close() }
        worker.join(1_000)
    }
}
