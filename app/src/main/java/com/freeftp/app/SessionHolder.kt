package com.freeftp.app

import com.freeftp.app.engine.RcloneProcess
import com.freeftp.app.engine.RcloneRemote
import com.freeftp.app.engine.SshHostKeys
import com.freeftp.app.transfer.TransferQueue
import com.freeftp.core.Protocol
import com.freeftp.core.RemoteClient
import com.freeftp.core.ServerProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SessionHolder(
    private val hostKeys: SshHostKeys,
    private val rclone: RcloneProcess,
    val transfers: TransferQueue,
) {
    private val _profile = MutableStateFlow<ServerProfile?>(null)
    val profile: StateFlow<ServerProfile?> = _profile.asStateFlow()

    private val browseMutex = Mutex()
    private var browseClient: RcloneRemote? = null
    @Volatile
    var connectionId: Long = 0
        private set

    suspend fun connect(profile: ServerProfile, acceptedFingerprint: String?, request: ConnectionAttempt) = browseMutex.withLock {
        request.watch {}
        if (profile.protocol == Protocol.SFTP) hostKeys.confirm(profile, acceptedFingerprint, rclone.proxy(profile.networkProxy), request)
        val client = RcloneRemote(profile, rclone, serveFiles = true, attempt = request)
        try {
            client.list(profile.initialPath)
            request.commit()
        } catch (e: Exception) {
            client.close()
            throw e
        }
        browseClient?.close()
        browseClient = client
        connectionId++
        _profile.value = profile
    }

    suspend fun <T> withClient(expectedConnectionId: Long, block: (RemoteClient) -> T): T = browseMutex.withLock {
        check(connectionId == expectedConnectionId) { "浏览连接已切换，请重新打开服务器" }
        block(browseClient ?: error("请先连接站点"))
    }

    fun updateProfile(profile: ServerProfile) {
        if (_profile.value?.id == profile.id) _profile.value = profile
    }

    suspend fun disconnect(expectedConnectionId: Long) = browseMutex.withLock {
        if (connectionId == expectedConnectionId) closeBrowser()
    }

    private fun closeBrowser() {
        browseClient?.close()
        browseClient = null
        connectionId++
        _profile.value = null
    }
}
