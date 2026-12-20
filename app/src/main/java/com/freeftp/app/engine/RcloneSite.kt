package com.freeftp.app.engine

import com.freeftp.core.Credentials
import com.freeftp.core.Protocol
import com.freeftp.core.ServerProfile
import com.freeftp.core.parseWebDavUrl

internal fun buildSiteConfig(
    profile: ServerProfile,
    encodePassword: (String) -> String,
    hostKey: () -> String,
): Map<String, String> = buildMap {
    val protocol = profile.protocol
    put("TYPE", when (protocol) {
        Protocol.SFTP -> "sftp"
        Protocol.WEBDAV -> "webdav"
        Protocol.SMB -> "smb"
        else -> "ftp"
    })
    if (protocol != Protocol.WEBDAV) {
        put("HOST", profile.host)
        put("PORT", profile.port.toString())
    }
    when (val credentials = profile.credentials) {
        is Credentials.Anonymous -> if (protocol.isFtpFamily) {
            put("USER", credentials.username)
            put("PASS", encodePassword(Credentials.Anonymous.PASSWORD))
        }
        is Credentials.Password -> {
            put("USER", credentials.username)
            put("PASS", encodePassword(credentials.password))
        }
        is Credentials.PrivateKey -> {
            put("USER", credentials.username)
            put("KEY_PEM", credentials.privateKey.trim().replace("\r\n", "\n").replace("\n", "\\n"))
            credentials.passphrase?.let { put("KEY_FILE_PASS", encodePassword(it)) }
            credentials.password?.let { put("PASS", encodePassword(it)) }
        }
    }
    when (protocol) {
        Protocol.SFTP -> {
            put("HOST_KEYS", hostKey())
            put("SHELL_TYPE", "none")
            put("DISABLE_HASHCHECK", "true")
            val options = profile.sftpOptions
            put("DISABLE_CONCURRENT_READS", (!options.concurrentReads).toString())
            put("DISABLE_CONCURRENT_WRITES", (!options.concurrentWrites).toString())
            put("USE_FSTAT", options.useFstat.toString())
            put("SKIP_LINKS", options.skipSymlinks.toString())
            put("CHUNK_SIZE", "${options.packetKiB}k")
            put("CONCURRENCY", options.outstandingRequests.toString())
        }
        Protocol.WEBDAV -> {
            put("URL", checkNotNull(parseWebDavUrl(profile.host)) { "WebDAV 地址无效" }.toASCIIString())
            put("VENDOR", profile.webDavServer.backendVendor)
        }
        Protocol.SMB -> {
            if (profile.smbDomain.isNotBlank()) put("DOMAIN", profile.smbDomain)
        }
        else -> {
            put("TLS", (protocol == Protocol.FTPS_IMPLICIT).toString())
            put("EXPLICIT_TLS", (protocol == Protocol.FTPS_EXPLICIT).toString())
            put("NO_CHECK_CERTIFICATE", profile.trustAllCertificates.toString())
            put("FORCE_LIST_HIDDEN", profile.showHiddenFiles.toString())
            put("DISABLE_EPSV", profile.ftpOptions.disableEpsv.toString())
            put("DISABLE_MLSD", profile.ftpOptions.disableMlsd.toString())
        }
    }
}

/** Renders one rclone INI section without allowing a value to escape onto another line. */
internal fun renderRcloneConfigSection(remoteName: String, values: Map<String, String>): String = buildString {
    require(remoteName.isNotBlank() && '[' !in remoteName && ']' !in remoteName && '\n' !in remoteName) {
        "无效的 rclone remote 名称"
    }
    append('[').append(remoteName).append("]\n")
    for ((key, value) in values) {
        append(key.lowercase()).append(" = ")
            .append(value.replace("\r", "").replace("\n", "\\n"))
            .append('\n')
    }
    append('\n')
}
