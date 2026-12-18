package com.freeftp.app.transfer

import com.freeftp.core.RemotePath
import com.freeftp.core.transfer.TransferDirection
import org.json.JSONObject

enum class TransferState {
    QUEUED, RUNNING, STOPPING, PAUSED, STOPPED, SAVING, COMPLETED, SKIPPED, FAILED, CANCELLED;

    val isActive get() = this == QUEUED || this == RUNNING || this == STOPPING || this == SAVING
    val isTerminal get() = this == COMPLETED || this == SKIPPED || this == FAILED || this == CANCELLED
    val canCancel get() = !isTerminal && this != SAVING
}

enum class TransferEngine { RCLONE_DOWNLOAD, RCLONE_UPLOAD, SSHJ_UPLOAD }

data class TransferTask(
    val id: String,
    val profileId: String,
    val profileRevision: String,
    val siteName: String,
    val remotePath: String,
    val localPath: String,
    val engine: TransferEngine,
    val state: TransferState = TransferState.QUEUED,
    val treeUri: String? = null,
    val outputUri: String? = null,
    val outputPending: Boolean = false,
    val sourceModified: Long? = null,
    val checkpoint: Long = 0,
    val total: Long = -1,
    val transferred: Long = checkpoint,
    val speed: Long = 0,
    val error: String? = null,
    val restartRequired: Boolean = false,
    val committing: Boolean = false,
    val abandonedRemotePart: Boolean = false,
) {
    val displayName: String get() = RemotePath.name(remotePath)
    val direction: TransferDirection get() = if (engine == TransferEngine.RCLONE_DOWNLOAD) {
        TransferDirection.DOWNLOAD
    } else {
        TransferDirection.UPLOAD
    }
    val resumable get() = engine != TransferEngine.RCLONE_UPLOAD
    val remotePart: String get() = RemotePath.join(RemotePath.parent(remotePath), ".vibetransfer-$id.part")

    fun toJson() = JSONObject().apply {
        put("id", id)
        put("profile", profileId)
        put("revision", profileRevision)
        put("site", siteName)
        put("remote", remotePath)
        put("local", localPath)
        put("engine", engine.name)
        put("state", state.name)
        put("tree", treeUri)
        put("output", outputUri)
        put("outputPending", outputPending)
        put("modified", sourceModified)
        put("checkpoint", checkpoint)
        put("total", total)
        put("error", error)
        put("restart", restartRequired)
        put("committing", committing)
        put("abandonedRemotePart", abandonedRemotePart)
    }

    companion object {
        fun fromJson(json: JSONObject) = with(json) {
            TransferTask(
                id = getString("id"),
                profileId = getString("profile"),
                profileRevision = getString("revision"),
                siteName = getString("site"),
                remotePath = getString("remote"),
                localPath = getString("local"),
                engine = TransferEngine.valueOf(getString("engine")),
                state = TransferState.valueOf(getString("state")),
                treeUri = optionalString("tree"),
                outputUri = optionalString("output"),
                outputPending = optBoolean("outputPending"),
                sourceModified = if (isNull("modified")) null else getLong("modified"),
                checkpoint = getLong("checkpoint"),
                total = getLong("total"),
                error = optionalString("error"),
                restartRequired = optBoolean("restart"),
                committing = optBoolean("committing"),
                abandonedRemotePart = optBoolean("abandonedRemotePart"),
            )
        }

        private fun JSONObject.optionalString(field: String) = if (isNull(field)) null else getString(field)
    }
}
