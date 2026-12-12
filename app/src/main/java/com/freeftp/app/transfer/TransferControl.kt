package com.freeftp.app.transfer

import com.freeftp.core.TransferCancelledException

internal class TransferControl {
    enum class Action { PAUSE, CANCEL }

    @Volatile
    var action: Action? = null
        private set

    private var interrupt: (() -> Unit)? = null

    @Synchronized
    fun request(value: Action) {
        if (action == Action.CANCEL) return
        action = value
        interrupt?.invoke()
    }

    @Synchronized
    fun onInterrupt(callback: (() -> Unit)?) {
        interrupt = callback
        if (action != null) callback?.invoke()
    }

    fun check() {
        if (action != null) throw TransferCancelledException()
    }
}

internal class RestartRequired(message: String) : java.io.IOException(message)
