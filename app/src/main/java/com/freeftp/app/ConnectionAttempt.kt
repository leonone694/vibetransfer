package com.freeftp.app

import kotlinx.coroutines.CancellationException
import kotlin.concurrent.thread

class ConnectionAttempt {
    private var cancelled = false
    private var committed = false
    private var abort: (() -> Unit)? = null

    @Synchronized fun watch(close: () -> Unit) {
        if (cancelled) throw CancellationException()
        abort = close
    }

    @Synchronized fun commit() {
        if (cancelled) throw CancellationException()
        committed = true
        abort = null
    }

    @Synchronized fun cancel(): Boolean {
        if (committed || cancelled) return false
        cancelled = true
        abort?.let { close -> thread(isDaemon = true) { runCatching(close) } }
        abort = null
        return true
    }
}
