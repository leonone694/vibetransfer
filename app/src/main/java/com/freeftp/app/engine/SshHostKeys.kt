package com.freeftp.app.engine

import android.content.Context
import com.freeftp.core.HostKeyChangedException
import com.freeftp.core.ServerProfile
import com.freeftp.core.UnknownHostKeyException
import com.freeftp.core.sftp.HostKeyStore
import com.freeftp.core.sftp.SshFingerprint
import java.security.PublicKey
import java.util.Base64
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.transport.verification.HostKeyVerifier

class SshHostKeys(context: Context) : HostKeyStore {
    private val keys = context.getSharedPreferences("trusted-ssh-hosts", Context.MODE_PRIVATE)

    fun publicKey(profile: ServerProfile): String =
        keys.getString(HostKeyStore.keyOf(profile.host, profile.port), null)
            ?.substringAfter(' ') ?: error("请先在站点页确认 SSH 主机指纹")

    @Synchronized
    fun confirm(profile: ServerProfile, acceptedFingerprint: String?, proxy: String, request: com.freeftp.app.ConnectionAttempt) {
        val known = fingerprintFor(profile.host, profile.port)
        if (known != null && acceptedFingerprint == null) return

        var failure: Exception? = null
        var record: String? = null
        SSHClient().use { client ->
            if (proxy.isNotEmpty()) client.socketFactory = com.freeftp.core.NetworkProxy.sockets(proxy)
            client.connectTimeout = profile.connectTimeoutMillis
            client.timeout = profile.connectTimeoutMillis
            client.addHostKeyVerifier(object : HostKeyVerifier {
                override fun findExistingAlgorithms(hostname: String, port: Int) = emptyList<String>()

                override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                    val fingerprint = SshFingerprint.sha256(key)
                    val expected = known ?: acceptedFingerprint
                    if (expected == null) {
                        failure = UnknownHostKeyException(profile.host, fingerprint)
                        return false
                    }
                    if (expected != fingerprint) {
                        failure = HostKeyChangedException(profile.host, expected, fingerprint)
                        return false
                    }
                    val wire = Buffer.PlainBuffer().putPublicKey(key).compactData
                    val algorithm = Buffer.PlainBuffer(wire).readString()
                    record = "$fingerprint $algorithm ${Base64.getEncoder().encodeToString(wire)}"
                    return true
                }
            })
            try {
                request.watch { client.socket?.close() }
                client.connect(profile.host, profile.port)
            } catch (e: Exception) {
                throw (failure ?: e)
            }
        }
        check(keys.edit().putString(HostKeyStore.keyOf(profile.host, profile.port), checkNotNull(record)).commit())
    }

    override fun fingerprintFor(host: String, port: Int): String? =
        keys.getString(HostKeyStore.keyOf(host, port), null)?.substringBefore(' ')

    override fun forget(host: String, port: Int) {
        keys.edit().remove(HostKeyStore.keyOf(host, port)).apply()
    }

    override fun remember(host: String, port: Int, fingerprint: String) {
        check(fingerprintFor(host, port) == fingerprint) { "SSH host key must be verified before storing it" }
    }

    override fun entries(): Map<String, String> =
        keys.all.mapValues { (_, value) -> (value as String).substringBefore(' ') }
}
