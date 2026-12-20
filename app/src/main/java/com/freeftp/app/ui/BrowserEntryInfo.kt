package com.freeftp.app.ui

import com.freeftp.core.RemoteFile
import com.freeftp.core.bulk.RemoteTreeScan

/** Metadata shown by the single-item details dialog. */
data class RemoteEntryDetails(
    val entry: RemoteFile,
    /** Recursive contents for a folder; null for a file. */
    val scan: RemoteTreeScan? = null,
)

/** Aggregate size and item counts for the current multi-selection. */
data class SelectionSizeSummary(
    val selectedItemCount: Int,
    val scan: RemoteTreeScan,
)

/** Counts for the entries currently visible in the browser. */
data class DirectoryContentCounts(
    val files: Int,
    val folders: Int,
)

internal fun directoryContentCounts(entries: List<RemoteFile>): DirectoryContentCounts =
    DirectoryContentCounts(
        files = entries.count { !it.isDirectory },
        folders = entries.count { it.isDirectory },
    )
