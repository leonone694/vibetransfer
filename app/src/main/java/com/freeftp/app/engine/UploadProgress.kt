package com.freeftp.app.engine

import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Writer activity keeps the bridge alive. Only the watchdog publishes backend progress. */
internal class UploadProgress(
    private val length: Long,
    timeoutMillis: Int,
    private val now: () -> Long = System::nanoTime,
) {
    private val timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis.toLong())
    private val lastActivity = AtomicLong(now())
    private var reported = 0L

    fun activity() = lastActivity.set(now())

    fun idle() = now() - lastActivity.get() >= timeoutNanos

    fun sample(bytes: Long, onProgress: (Long) -> Unit) {
        val current = minOf(bytes, length)
        if (current <= reported) return
        activity()
        reported = current
        onProgress(current)
    }
}
