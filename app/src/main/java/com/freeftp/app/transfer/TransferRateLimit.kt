package com.freeftp.app.transfer

import java.util.concurrent.TimeUnit

/** Keeps transfers from one task inside its configured byte rate. */
internal class TransferRateLimit(
    limitKiB: Int,
    private val signal: TransferControl,
) {
    private val bytesPerSecond = limitKiB.coerceAtLeast(0) * 1024L
    private var next = 0L

    fun before(bytes: Int, onWait: () -> Unit = {}) {
        if (bytesPerSecond == 0L || bytes <= 0) return
        val now = System.nanoTime()
        val duration = bytes * 1_000_000_000L / bytesPerSecond
        next = maxOf(now, next) + duration
        while (true) {
            signal.check()
            val remaining = next - System.nanoTime()
            if (remaining <= 0) return
            onWait()
            TimeUnit.NANOSECONDS.sleep(minOf(remaining, 100_000_000))
        }
    }
}
