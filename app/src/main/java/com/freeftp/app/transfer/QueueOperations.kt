package com.freeftp.app.transfer

import com.freeftp.core.RemoteFileAlreadyExistsException

internal enum class TransferTab(val label: String, val terminal: TransferState?) {
    QUEUE("队列", null),
    FAILED("失败", TransferState.FAILED),
    SKIPPED("已跳过", TransferState.SKIPPED),
    COMPLETED("已完成", TransferState.COMPLETED),
    CANCELLED("已取消", TransferState.CANCELLED),
}

internal val TransferState.tab: TransferTab get() = when (this) {
    TransferState.FAILED -> TransferTab.FAILED
    TransferState.SKIPPED -> TransferTab.SKIPPED
    TransferState.COMPLETED -> TransferTab.COMPLETED
    TransferState.CANCELLED -> TransferTab.CANCELLED
    else -> TransferTab.QUEUE
}

/** Keep workers visible above queued and paused items. Preserve FIFO within each group. */
internal class QueueView(tasks: List<TransferTask>, query: String) {
    private val lists = TransferTab.entries.associateWith { mutableListOf<TransferTask>() }
    operator fun get(tab: TransferTab): List<TransferTask> = lists.getValue(tab)

    init {
        val filter = query.trim()
        val waiting = mutableListOf<TransferTask>()
        val held = mutableListOf<TransferTask>()
        for (task in tasks) {
            if (filter.isNotEmpty() && !task.remotePath.contains(filter, ignoreCase = true) &&
                !task.siteName.contains(filter, ignoreCase = true) &&
                task.error?.contains(filter, ignoreCase = true) != true) continue
            when (task.state) {
                TransferState.QUEUED -> waiting.add(task)
                TransferState.PAUSED, TransferState.STOPPED -> held.add(task)
                else -> lists.getValue(task.state.tab).add(task)
            }
        }
        lists.getValue(TransferTab.QUEUE).apply {
            addAll(waiting)
            addAll(held)
        }
        for ((tab, list) in lists) if (tab != TransferTab.QUEUE) list.reverse()
    }
}

internal fun TransferTask.isDuplicate(error: Exception): Boolean =
    engine != TransferEngine.RCLONE_DOWNLOAD && !committing &&
        error is RemoteFileAlreadyExistsException && error.path == remotePath

// Older snapshots contain only the message. Match the exact pre-commit destination
// check, never a generic backend error or a collision involving the temporary path.
internal fun TransferTask.isLegacyDuplicate(): Boolean =
    state == TransferState.FAILED && engine != TransferEngine.RCLONE_DOWNLOAD &&
        !committing && error == "Already exists: $remotePath"

internal val TransferTask.canRetryFailure: Boolean
    get() = state == TransferState.FAILED && !committing

internal fun TransferTask.requeued(fromStart: Boolean = false): TransferTask {
    val resetDownload = fromStart && engine == TransferEngine.RCLONE_DOWNLOAD
    return copy(
        state = TransferState.QUEUED, error = null, speed = 0,
        engine = if (fromStart && engine == TransferEngine.SSHJ_UPLOAD) TransferEngine.RCLONE_UPLOAD else engine,
        transferred = if (fromStart || !resumable) 0 else checkpoint,
        checkpoint = if (fromStart) 0 else checkpoint,
        sourceModified = if (fromStart) null else sourceModified,
        restartRequired = !fromStart && restartRequired,
        outputUri = if (resetDownload) null else outputUri,
        outputPending = !resetDownload && outputPending,
    )
}

// Recheck the live state. A second tap or a worker finishing during the dialog
// must not enqueue a duplicate, discard a new checkpoint or restart an unrelated task.
internal fun List<TransferTask>.retryFailures(
    ids: Set<String>,
    includeRestarts: Boolean,
    abortPending: (String?) -> Unit,
): List<TransferTask> = map { task ->
    if (task.id !in ids || !task.canRetryFailure || (task.restartRequired && !includeRestarts)) task
    else {
        if (task.restartRequired && task.outputPending) abortPending(task.outputUri)
        task.requeued(fromStart = task.restartRequired)
    }
}
