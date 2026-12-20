package com.freeftp.app.ui

import com.freeftp.app.engine.RcloneCopyMoveKind
import com.freeftp.core.RemoteFile

/** The destination picker shown before a copy or move starts. */
data class DestinationPickerState(
    val kind: RcloneCopyMoveKind,
    val entries: List<RemoteFile>,
    val path: String,
    val directories: List<RemoteFile> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

/** Live state of the copy/move progress dialog. */
data class CopyMoveProgressState(
    val kind: RcloneCopyMoveKind,
    val destination: String,
    val completedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val completedEntries: Int = 0,
    val totalEntries: Int,
    val currentEntry: String? = null,
    val speedBytesPerSecond: Long = 0L,
    val etaSeconds: Long? = null,
    val finished: Boolean = false,
    val succeeded: Boolean = false,
    val error: String? = null,
) {
    /** Null means the total is not known yet and the bar should animate indefinitely. */
    val progressFraction: Float?
        get() = when {
            finished && succeeded -> 1f
            totalBytes > 0L -> (completedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            else -> null
        }
}
