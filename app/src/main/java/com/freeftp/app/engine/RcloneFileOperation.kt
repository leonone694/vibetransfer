package com.freeftp.app.engine

import com.freeftp.core.RemoteFile
import com.freeftp.core.RemotePath

/** The two in-browser operations implemented directly with rclone RC. */
enum class RcloneCopyMoveKind { COPY, MOVE }

/** Progress reported by rclone while a copy or move job is running. */
data class RcloneFileOperationProgress(
    val completedBytes: Long,
    val totalBytes: Long,
    val completedEntries: Int,
    val totalEntries: Int,
    val currentEntry: String?,
    val speedBytesPerSecond: Long = 0L,
    val etaSeconds: Long? = null,
)

/** One selected entry and the path it will occupy in the chosen destination folder. */
data class CopyMoveTarget(
    val entry: RemoteFile,
    val targetPath: String,
)

/**
 * Returns why [destination] cannot receive [entries], or null when the obvious path
 * conflicts are absent. Server-side name conflicts are checked separately before start.
 */
internal fun copyMoveDestinationProblem(entries: List<RemoteFile>, destination: String): String? {
    val destinationPath = RemotePath.normalize(destination)
    for (entry in entries) {
        val sourcePath = RemotePath.normalize(entry.path)
        val targetPath = RemotePath.join(destinationPath, entry.name)
        if (targetPath == sourcePath) return "目标位置与源位置相同"
        if (entry.isDirectory && (
                destinationPath == sourcePath ||
                    RemotePath.isAncestorOf(sourcePath, destinationPath) ||
                    RemotePath.isAncestorOf(sourcePath, targetPath)
                )
        ) {
            return "不能将文件夹 ${entry.name} 复制或移动到自身内部"
        }
    }
    return null
}

/** Resolves each selected entry into a stable target below [destination]. */
internal fun planCopyMove(entries: List<RemoteFile>, destination: String): List<CopyMoveTarget> {
    require(entries.isNotEmpty()) { "没有可操作的项目" }
    val destinationPath = RemotePath.normalize(destination)
    val plans = entries.map { entry ->
        copyMoveDestinationProblem(listOf(entry), destinationPath)?.let { throw IllegalArgumentException(it) }
        CopyMoveTarget(entry, RemotePath.join(destinationPath, entry.name))
    }
    require(plans.distinctBy { it.targetPath }.size == plans.size) { "所选项目包含重名目标" }
    return plans
}
