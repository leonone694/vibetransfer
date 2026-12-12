package com.freeftp.core

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import javax.net.SocketFactory

object NetworkProxy {
    const val GLOBAL = "global"
    fun resolve(choice: String, global: String): String =
        (if (choice == GLOBAL) global else choice).also { require(valid(it)) { "SOCKS5 代理地址无效" } }

    fun valid(endpoint: String): Boolean = endpoint.isEmpty() || runCatching {
        val uri = URI("socks5://$endpoint")
        uri.host != null && uri.port in 1..65535 && endpoint == "${uri.host}:${uri.port}"
    }.getOrDefault(false)

    fun environment(endpoint: String, protocol: Protocol): Map<String, String> {
        require(valid(endpoint)) { "SOCKS5 代理地址无效" }
        if (endpoint.isEmpty()) return emptyMap()
        return when {
            protocol.isFtpFamily || protocol == Protocol.SFTP -> mapOf("RCLONE_CONFIG_SITE_SOCKS_PROXY" to endpoint)
            protocol == Protocol.SMB -> mapOf("VIBE_SMB_SOCKS" to endpoint)
            else -> mapOf("HTTP_PROXY" to "socks5://$endpoint", "HTTPS_PROXY" to "socks5://$endpoint")
        }
    }

    fun sockets(endpoint: String): SocketFactory {
        require(valid(endpoint) && endpoint.isNotEmpty())
        val uri = URI("socks5://$endpoint")
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(uri.host, uri.port))
        return object : SocketFactory() {
            override fun createSocket() = Socket(proxy)
            override fun createSocket(h: String, p: Int) = createSocket().apply { connect(InetSocketAddress.createUnresolved(h, p)) }
            override fun createSocket(h: InetAddress, p: Int) = createSocket(h.hostAddress!!, p)
            override fun createSocket(h: String, p: Int, l: InetAddress, lp: Int) = createSocket().apply {
                bind(InetSocketAddress(l, lp))
                connect(InetSocketAddress.createUnresolved(h, p))
            }
            override fun createSocket(h: InetAddress, p: Int, l: InetAddress, lp: Int) = createSocket(h.hostAddress!!, p, l, lp)
        }
    }
}
