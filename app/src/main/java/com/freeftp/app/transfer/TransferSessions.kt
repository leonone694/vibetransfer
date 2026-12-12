package com.freeftp.app.transfer

import com.freeftp.app.engine.RcloneProcess
import com.freeftp.app.engine.RcloneRemote
import com.freeftp.app.engine.SshHostKeys
import com.freeftp.core.NotConnectedException
import com.freeftp.core.ServerProfile
import com.freeftp.core.TransportException
import com.freeftp.core.sftp.HostKeyPolicy
import com.freeftp.core.sftp.SftpRemoteClient
import java.io.Closeable
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Per-site transfer sessions. rclone gets one shared rcd per site; SFTP gets a
 * small reusable SSH pool instead of a new handshake for every file.
 */
internal class TransferSessions(
    private val rclone: RcloneProcess,
    private val hostKeys: SshHostKeys,
) : Closeable {
    private class RcloneEntry(val remote: RcloneRemote) {
        var users: Int = 0
        var lastUsed: Long = System.currentTimeMillis()
    }

    private val rcloneLock = ReentrantLock()
    private val rcloneSessions = mutableMapOf<String, RcloneEntry>()

    private val sftpLock = ReentrantLock()
    private val sftpAvailable = sftpLock.newCondition()
    private val sftpPools = mutableMapOf<String, ArrayDeque<SftpRemoteClient>>()
    private val sftpCounts = mutableMapOf<String, Int>()
    private val sftpLastUsed = mutableMapOf<SftpRemoteClient, Long>()

    private val cleanup = Executors.newSingleThreadScheduledExecutor { work ->
        Thread(work, "transfer-sessions").apply { isDaemon = true }
    }.apply {
        scheduleAtFixedRate({ runCatching { closeIdle() } }, IDLE_SCAN_SECONDS, IDLE_SCAN_SECONDS, TimeUnit.SECONDS)
    }

    fun <T> withRclone(profile: ServerProfile, block: (RcloneRemote) -> T): T {
        val entry = rcloneLock.withLock {
            val current = rcloneSessions.getOrPut(key(profile)) {
                RcloneEntry(RcloneRemote(profile, rclone, serveFiles = true))
            }
            current.users++
            current.lastUsed = System.currentTimeMillis()
            current
        }
        try {
            return block(entry.remote)
        } finally {
            rcloneLock.withLock {
                entry.users--
                entry.lastUsed = System.currentTimeMillis()
            }
        }
    }

    fun <T> withSftp(profile: ServerProfile, block: (SftpRemoteClient) -> T): T {
        val key = key(profile)
        var client: SftpRemoteClient? = null
        val leased = sftpLock.withLock {
            val pool = sftpPools.getOrPut(key) { ArrayDeque() }
            while (client == null) {
                client = if (pool.isEmpty()) null else pool.removeFirst()
                if (client == null) {
                    val count = sftpCounts.getOrDefault(key, 0)
                    if (count < MAX_SFTP_SESSIONS) {
                        sftpCounts[key] = count + 1
                        try {
                            client = createSftp(profile)
                        } catch (e: Exception) {
                            sftpCounts[key] = count
                            throw e
                        }
                    } else {
                        sftpAvailable.await(1, TimeUnit.SECONDS)
                    }
                }
            }
            checkNotNull(client).also { sftpLastUsed[it] = System.currentTimeMillis() }
        }

        var healthy = false
        try {
            leased.connect()
            val result = block(leased)
            healthy = leased.isConnected
            return result
        } catch (e: Exception) {
            healthy = leased.isConnected && e !is TransportException && e !is NotConnectedException
            throw e
        } finally {
            sftpLock.withLock {
                if (healthy) {
                    sftpPools.getOrPut(key) { ArrayDeque() }.addLast(leased)
                    sftpLastUsed[leased] = System.currentTimeMillis()
                } else {
                    sftpCounts[key] = (sftpCounts[key] ?: 1) - 1
                    runCatching { leased.disconnect() }
                }
                sftpAvailable.signal()
            }
        }
    }

    private fun createSftp(profile: ServerProfile): SftpRemoteClient =
        SftpRemoteClient(profile, hostKeys, HostKeyPolicy.STRICT, rclone.proxy(profile.networkProxy))

    private fun closeIdle() {
        val cutoff = System.currentTimeMillis() - IDLE_TIMEOUT_MILLIS
        val rcloneClose = rcloneLock.withLock {
            val expired = rcloneSessions.entries
                .filter { it.value.users == 0 && it.value.lastUsed < cutoff }
                .map { it.key to it.value }
            expired.forEach { rcloneSessions.remove(it.first) }
            expired.map { it.second }
        }
        rcloneClose.forEach { runCatching { it.remote.close() } }

        val sftpClose = mutableListOf<SftpRemoteClient>()
        sftpLock.withLock {
            for ((site, pool) in sftpPools) {
                val iterator = pool.iterator()
                while (iterator.hasNext()) {
                    val client = iterator.next()
                    if ((sftpLastUsed[client] ?: 0) < cutoff) {
                        iterator.remove()
                        sftpLastUsed.remove(client)
                        sftpCounts[site] = (sftpCounts[site] ?: 1) - 1
                        sftpClose += client
                    }
                }
            }
            sftpAvailable.signalAll()
        }
        sftpClose.forEach { runCatching { it.disconnect() } }
    }

    private fun key(profile: ServerProfile): String = "${profile.id}:${profile.transferRevision}"

    override fun close() {
        cleanup.shutdownNow()
        val rcloneClose = rcloneLock.withLock {
            rcloneSessions.values.toList().also { rcloneSessions.clear() }
        }
        rcloneClose.forEach { runCatching { it.remote.close() } }
        val sftpClose = sftpLock.withLock {
            sftpPools.values.flatten().also {
                sftpPools.clear()
                sftpCounts.clear()
                sftpLastUsed.clear()
            }
        }
        sftpClose.forEach { runCatching { it.disconnect() } }
    }

    private companion object {
        const val MAX_SFTP_SESSIONS = 64
        const val IDLE_TIMEOUT_MILLIS = 60_000L
        const val IDLE_SCAN_SECONDS = 30L
    }
}
