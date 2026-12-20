package com.freeftp.app.engine

import com.freeftp.core.CancellationSignal
import com.freeftp.core.Protocol
import com.freeftp.core.RemoteFile
import com.freeftp.core.RemotePath
import com.freeftp.core.ServerProfile
import com.freeftp.core.TransferCancelledException
import java.io.IOException
import java.util.UUID
import org.json.JSONObject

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

internal data class RcloneEndpoint(val root: String) {
    fun operand(path: String): String = root + RcloneRemote.relative(path)
    fun at(path: String): JSONObject = params("fs" to root, "remote" to RcloneRemote.relative(path))
}

/** The RC callback and source/destination roots used by one transfer session. */
internal data class RcloneTransferChannel(
    val rc: (String, JSONObject) -> JSONObject,
    val source: RcloneEndpoint,
    val destination: RcloneEndpoint,
)

internal fun rcloneRemoteRoot(profile: ServerProfile, remoteName: String): String = when (profile.protocol) {
    Protocol.SMB -> if (profile.browsesSmbShares) "$remoteName:" else "$remoteName:${profile.smbShare}/"
    Protocol.WEBDAV, Protocol.CLOUD -> "$remoteName:"
    else -> "$remoteName:/"
}

/** Copy/move to SFTP benefits heavily from rclone's concurrent-write path. */
internal fun needsSftpCopyOptimization(profile: ServerProfile): Boolean =
    profile.protocol == Protocol.SFTP && !profile.sftpOptions.concurrentWrites

internal fun optimizeSftpForCopy(profile: ServerProfile): ServerProfile =
    if (needsSftpCopyOptimization(profile)) {
        profile.copy(sftpOptions = profile.sftpOptions.copy(concurrentWrites = true))
    } else {
        profile
    }

/**
 * Returns why [destination] cannot receive [entries] on the same server, or null when
 * the obvious path conflicts are absent. Name conflicts are checked separately.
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

/** Resolves each selected entry into a stable target below [destination] on the same server. */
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

/** Cross-server paths are independent, so only target-name collisions matter. */
internal fun planCrossServerCopyMove(entries: List<RemoteFile>, destination: String): List<CopyMoveTarget> {
    require(entries.isNotEmpty()) { "没有可操作的项目" }
    val destinationPath = RemotePath.normalize(destination)
    val plans = entries.map { entry -> CopyMoveTarget(entry, RemotePath.join(destinationPath, entry.name)) }
    require(plans.distinctBy { it.targetPath }.size == plans.size) { "所选项目包含重名目标" }
    return plans
}

private const val PROGRESS_POLL_MILLIS = 350L

/**
 * Runs one rclone copy/move job at a time in a single stats group and publishes aggregate
 * byte progress. Both the normal browser session and a two-remote paired session use this
 * same execution and cancellation path.
 */
internal fun executeRcloneCopyMove(
    channel: RcloneTransferChannel,
    plans: List<CopyMoveTarget>,
    kind: RcloneCopyMoveKind,
    ensureTargetDirectory: (CopyMoveTarget) -> Unit,
    removeMovedDirectory: (String) -> Unit,
    onProgress: (RcloneFileOperationProgress) -> Unit,
    cancellation: CancellationSignal = CancellationSignal(),
) {
    val group = "vibetransfer-${kind.name.lowercase()}-${UUID.randomUUID()}"
    val groupArgs = params("group" to group)
    val label = if (kind == RcloneCopyMoveKind.COPY) "复制" else "移动"
    try {
        plans.forEachIndexed { index, plan ->
            cancellation.throwIfCancelled()
            if (plan.entry.isDirectory) ensureTargetDirectory(plan)
            val jobId = startRcloneCopyMoveJob(channel, plan, kind, group)
            var latest = RcloneFileOperationProgress(
                completedBytes = 0L,
                totalBytes = 0L,
                completedEntries = index,
                totalEntries = plans.size,
                currentEntry = plan.entry.name,
            )
            onProgress(latest)

            while (true) {
                cancellation.throwIfCancelled()
                val status = channel.rc("job/status", params("jobid" to jobId))
                val stats = runCatching {
                    channel.rc("core/stats", params("group" to group, "short" to true))
                }.getOrNull()
                if (stats != null) {
                    latest = rcloneProgressSnapshot(stats, index, plans.size, plan.entry.name)
                    onProgress(latest)
                }
                if (status.optBoolean("finished")) {
                    cancellation.throwIfCancelled()
                    if (!status.optBoolean("success")) {
                        val detail = status.optString("error").trim().ifBlank { "rclone 作业失败" }
                        throw IOException("$label ${plan.entry.name} 失败：${detail.take(1000)}")
                    }
                    break
                }
                try {
                    Thread.sleep(PROGRESS_POLL_MILLIS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    cancellation.throwIfCancelled()
                    throw e
                }
            }

            // sync/move leaves the source root directory behind even with
            // deleteEmptySrcDirs enabled. Remove it only when it is actually empty.
            if (kind == RcloneCopyMoveKind.MOVE && plan.entry.isDirectory) {
                runCatching { removeMovedDirectory(plan.entry.path) }
            }
            onProgress(latest.copy(completedEntries = index + 1))
        }

        val finalStats = runCatching {
            channel.rc("core/stats", params("group" to group, "short" to true))
        }.getOrNull()
        val finalProgress = finalStats?.let {
            rcloneProgressSnapshot(it, plans.size, plans.size, currentEntry = null)
        } ?: RcloneFileOperationProgress(0, 0, plans.size, plans.size, null)
        onProgress(
            finalProgress.copy(
                completedBytes = maxOf(finalProgress.completedBytes, finalProgress.totalBytes),
                totalBytes = maxOf(finalProgress.completedBytes, finalProgress.totalBytes),
                completedEntries = plans.size,
                totalEntries = plans.size,
                currentEntry = null,
                speedBytesPerSecond = 0L,
                etaSeconds = 0L,
            )
        )
    } catch (e: Exception) {
        runCatching { channel.rc("job/stopgroup", groupArgs) }
        if (cancellation.isCancelled) throw TransferCancelledException()
        throw e
    } finally {
        runCatching { channel.rc("core/stats-delete", groupArgs) }
    }
}

private fun startRcloneCopyMoveJob(
    channel: RcloneTransferChannel,
    plan: CopyMoveTarget,
    kind: RcloneCopyMoveKind,
    group: String,
): Long {
    val response = if (plan.entry.isDirectory) {
        val arguments = params(
            "srcFs" to channel.source.operand(plan.entry.path),
            "dstFs" to channel.destination.operand(plan.targetPath),
            "createEmptySrcDirs" to true,
            "_async" to true,
            "_group" to group,
        )
        if (kind == RcloneCopyMoveKind.MOVE) arguments.put("deleteEmptySrcDirs", true)
        channel.rc(if (kind == RcloneCopyMoveKind.COPY) "sync/copy" else "sync/move", arguments)
    } else {
        channel.rc(
            if (kind == RcloneCopyMoveKind.COPY) "operations/copyfile" else "operations/movefile",
            params(
                "srcFs" to channel.source.root,
                "srcRemote" to RcloneRemote.relative(plan.entry.path),
                "dstFs" to channel.destination.root,
                "dstRemote" to RcloneRemote.relative(plan.targetPath),
                "_async" to true,
                "_group" to group,
            ),
        )
    }
    return response.optLong("jobid").takeIf { it > 0 }
        ?: throw IOException("rclone 未返回有效的作业编号")
}

internal fun rcloneProgressSnapshot(
    stats: JSONObject,
    completedEntries: Int,
    totalEntries: Int,
    currentEntry: String?,
): RcloneFileOperationProgress {
    val bytes = maxOf(
        stats.optLong("bytes", 0L),
        stats.optLong("serverSideCopyBytes", 0L),
        stats.optLong("serverSideMoveBytes", 0L),
    ).coerceAtLeast(0L)
    val total = maxOf(stats.optLong("totalBytes", 0L), bytes).coerceAtLeast(0L)
    val speed = stats.optDouble("speed", 0.0)
        .takeIf { it.isFinite() && it > 0 }?.toLong() ?: 0L
    val eta = if (stats.isNull("eta")) null else stats.optDouble("eta", Double.NaN)
        .takeIf { it.isFinite() && it >= 0 }?.toLong()
    return RcloneFileOperationProgress(
        completedBytes = bytes,
        totalBytes = total,
        completedEntries = completedEntries,
        totalEntries = totalEntries,
        currentEntry = currentEntry,
        speedBytesPerSecond = speed,
        etaSeconds = eta,
    )
}
