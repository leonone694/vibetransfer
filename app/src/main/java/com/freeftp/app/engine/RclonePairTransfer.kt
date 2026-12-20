package com.freeftp.app.engine

import com.freeftp.core.CancellationSignal
import com.freeftp.core.RemoteFile
import com.freeftp.core.RemoteFileAlreadyExistsException
import java.io.Closeable
import java.io.File
import org.json.JSONObject

/** A dedicated rclone RC process with both source and destination remotes configured. */
internal class RclonePairControl(
    private val control: RcloneControl,
    private val configFile: File,
    private val source: RcloneEndpoint,
    private val destination: RcloneEndpoint,
    private val timeoutMillis: Int,
) : Closeable {

    fun copyOrMove(
        entries: List<RemoteFile>,
        destinationPath: String,
        kind: RcloneCopyMoveKind,
        onProgress: (RcloneFileOperationProgress) -> Unit,
        cancellation: CancellationSignal = CancellationSignal(),
        allowExistingTarget: Boolean = false,
    ) {
        cancellation.throwIfCancelled()
        val plans = planCrossServerCopyMove(entries, destinationPath)
        val destinationItem = call("operations/stat", destination.at(destinationPath)).optJSONObject("item")
        require(destinationItem?.optBoolean("IsDir") == true) { "目标位置不是文件夹：$destinationPath" }
        if (!allowExistingTarget) {
            for (plan in plans) {
                cancellation.throwIfCancelled()
                if (call("operations/stat", destination.at(plan.targetPath)).optJSONObject("item") != null) {
                    throw RemoteFileAlreadyExistsException(plan.targetPath)
                }
            }
        }

        executeRcloneCopyMove(
            channel = RcloneTransferChannel(::call, source, destination),
            plans = plans,
            kind = kind,
            ensureTargetDirectory = { plan ->
                call("operations/mkdir", destination.at(plan.targetPath))
            },
            removeMovedDirectory = { path ->
                call("operations/rmdir", source.at(path))
            },
            onProgress = onProgress,
            cancellation = cancellation,
        )
    }

    private fun call(method: String, arguments: JSONObject): JSONObject =
        control.call(method, arguments, timeoutMillis)

    override fun close() {
        runCatching { control.close() }
        configFile.delete()
    }
}
