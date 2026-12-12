package com.freeftp.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.freeftp.app.AppContainer
import com.freeftp.core.Credentials
import com.freeftp.core.FtpOptions
import com.freeftp.core.SftpOptions
import com.freeftp.core.Protocol
import com.freeftp.core.RemotePath
import com.freeftp.core.ServerProfile
import com.freeftp.core.ValidationError
import com.freeftp.core.WebDavServer
import com.freeftp.core.parseWebDavUrl
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AuthMode(val label: String) {
    PASSWORD("密码"),
    KEY("私钥"),
    ANONYMOUS("匿名"),
    ;

    /** SFTP has no anonymous login, and FTP cannot use an SSH key. */
    fun isAvailableFor(protocol: Protocol): Boolean = when (this) {
        PASSWORD -> true
        KEY -> protocol == Protocol.SFTP
        ANONYMOUS -> protocol.isFtpFamily || protocol == Protocol.WEBDAV
    }
}

data class ServerForm(
    val id: String = UUID.randomUUID().toString(),
    val isNew: Boolean = true,
    val name: String = "",
    val protocol: Protocol = Protocol.SFTP,
    val host: String = "",
    val port: String = Protocol.SFTP.defaultPort.toString(),
    val authMode: AuthMode = AuthMode.PASSWORD,
    val username: String = "",
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = "",
    val initialPath: String = RemotePath.ROOT,
    val resumableSftpUploads: Boolean = false,
    val showHiddenFiles: Boolean = false,
    val trustAllCertificates: Boolean = false,
    val connectTimeoutSeconds: Int = 15,
    val dataTimeoutSeconds: Int = 30,
    val lowLevelRetries: Int = 3,
    val sftpOptions: SftpOptions = SftpOptions(),
    val ftpOptions: FtpOptions = FtpOptions(),
    val webDavServer: WebDavServer = WebDavServer.GENERIC,
    val smbShare: String = "",
    val smbDomain: String = "",
    val networkProxy: String = com.freeftp.core.NetworkProxy.GLOBAL,
    val errors: List<ValidationError> = emptyList(),
) {
    fun errorFor(field: String): String? = errors.firstOrNull { it.field == field }?.message
}

class ServerEditViewModel(
    private val container: AppContainer,
    profileId: String?,
) : ViewModel() {

    val wizard = CloudWizard(container.rclone)
    override fun onCleared() = wizard.close()

    private val _form = MutableStateFlow(load(profileId))
    val form: StateFlow<ServerForm> = _form.asStateFlow()

    private fun load(profileId: String?): ServerForm {
        val existing = profileId?.let { container.profiles.find(it) } ?: return ServerForm()
        return ServerForm(
            id = existing.id,
            isNew = false,
            name = existing.name,
            protocol = existing.protocol,
            host = existing.host,
            port = existing.port.toString(),
            authMode = when (existing.credentials) {
                is Credentials.Anonymous -> AuthMode.ANONYMOUS
                is Credentials.Password -> AuthMode.PASSWORD
                is Credentials.PrivateKey -> AuthMode.KEY
            },
            username = existing.credentials.username,
            password = (existing.credentials as? Credentials.Password)?.password
                ?: (existing.credentials as? Credentials.PrivateKey)?.password.orEmpty(),
            privateKey = (existing.credentials as? Credentials.PrivateKey)?.privateKey.orEmpty(),
            passphrase = (existing.credentials as? Credentials.PrivateKey)?.passphrase.orEmpty(),
            initialPath = existing.initialPath,
            resumableSftpUploads = existing.resumableSftpUploads,
            showHiddenFiles = existing.showHiddenFiles,
            trustAllCertificates = existing.trustAllCertificates,
            connectTimeoutSeconds = existing.connectTimeoutMillis / 1000,
            dataTimeoutSeconds = existing.dataTimeoutMillis / 1000,
            lowLevelRetries = existing.lowLevelRetries,
            sftpOptions = existing.sftpOptions,
            ftpOptions = existing.ftpOptions,
            webDavServer = existing.webDavServer,
            smbShare = existing.smbShare,
            smbDomain = existing.smbDomain,
            networkProxy = existing.networkProxy,
        )
    }

    fun setName(value: String) = update { it.copy(name = value) }
    fun setHost(value: String) = update { it.copy(host = value) }
    fun setPort(value: String) = update { it.copy(port = value.filter(Char::isDigit)) }
    fun setUsername(value: String) = update { it.copy(username = value) }
    fun setPassword(value: String) = update { it.copy(password = value) }
    fun setPrivateKey(value: String) = update { it.copy(privateKey = value) }
    fun setPassphrase(value: String) = update { it.copy(passphrase = value) }
    fun setInitialPath(value: String) = update { it.copy(initialPath = value) }
    fun setResumableSftpUploads(value: Boolean) = update { it.copy(resumableSftpUploads = value) }
    fun setShowHiddenFiles(value: Boolean) = update { it.copy(showHiddenFiles = value) }
    fun setTrustAllCertificates(value: Boolean) = update { it.copy(trustAllCertificates = value) }

    /** Switching protocol moves the port to the new default, unless it was customised. */
    fun setProtocol(protocol: Protocol) = update { current ->
        if (protocol == current.protocol) return@update current
        if (protocol == Protocol.CLOUD || current.protocol == Protocol.CLOUD) {
            wizard.reset()
            return@update current.copy(protocol = protocol, host = "", username = "", password = "",
                authMode = AuthMode.PASSWORD, port = protocol.defaultPort.toString(), trustAllCertificates = false)
        }
        val portWasDefault = current.port == current.protocol.defaultPort.toString()
        current.copy(
            protocol = protocol,
            port = if (portWasDefault || current.protocol == Protocol.WEBDAV || protocol == Protocol.WEBDAV)
                protocol.defaultPort.toString() else current.port,
            host = if (protocol == Protocol.WEBDAV) {
                if (current.host.isBlank()) "" else "https://${current.host}"
            } else if (current.protocol == Protocol.WEBDAV) {
                parseWebDavUrl(current.host)?.host.orEmpty()
            } else current.host,
            authMode = if (current.authMode.isAvailableFor(protocol)) current.authMode else AuthMode.PASSWORD,
        )
    }

    fun setAuthMode(mode: AuthMode) = update { it.copy(authMode = mode) }

    /** Validates and persists. Returns false and surfaces field errors when invalid. */
    fun save(): Boolean {
        val profile = toProfile()
        val errors = profile.validate() + extraErrors()
        if (errors.isNotEmpty()) {
            // Set directly: update() clears errors, which is what should happen on the
            // next keystroke but not when they have just been produced.
            _form.value = _form.value.copy(errors = errors)
            return false
        }
        val previous = container.profiles.find(profile.id)
        val revision = if (previous != null && previous.protocol == profile.protocol &&
            previous.host == profile.host && previous.port == profile.port && previous.credentials == profile.credentials &&
            previous.trustAllCertificates == profile.trustAllCertificates &&
            previous.smbShare == profile.smbShare && previous.smbDomain == profile.smbDomain
        ) {
            previous.transferRevision
        } else {
            UUID.randomUUID().toString()
        }
        container.profiles.save(profile.copy(transferRevision = revision))
        if (profile.protocol == Protocol.CLOUD) wizard.saved()
        if (previous?.protocol == Protocol.CLOUD && previous.credentials != profile.credentials) {
            container.rclone.removeCloud(previous)
        }
        return true
    }

    private fun extraErrors(): List<ValidationError> = buildList {
        val form = _form.value
        if (form.protocol != Protocol.WEBDAV && form.port.toIntOrNull() == null) add(ValidationError("port", "Port must be a number"))
        if (form.authMode == AuthMode.KEY && form.privateKey.isBlank()) {
            add(ValidationError("privateKey", "Paste the private key"))
        }
    }

    private fun toProfile(): ServerProfile {
        val form = _form.value
        val credentials = when (form.authMode) {
            AuthMode.ANONYMOUS -> Credentials.Anonymous
            AuthMode.PASSWORD -> Credentials.Password(form.username, form.password)
            AuthMode.KEY -> Credentials.PrivateKey(
                username = form.username,
                privateKey = form.privateKey,
                passphrase = form.passphrase.ifBlank { null },
                password = form.password.ifBlank { null },
            )
        }
        return ServerProfile(
            id = form.id,
            name = form.name.trim(),
            protocol = form.protocol,
            host = form.host.trim(),
            port = when (form.protocol) {
                Protocol.WEBDAV -> parseWebDavUrl(form.host)?.let {
                    if (it.port != -1) it.port else if (it.scheme.equals("http", ignoreCase = true)) 80 else 443
                } ?: Protocol.WEBDAV.defaultPort
                else -> form.port.toIntOrNull() ?: form.protocol.defaultPort
            },
            credentials = credentials,
            initialPath = RemotePath.normalize(form.initialPath),
            resumableSftpUploads = form.protocol == Protocol.SFTP && form.resumableSftpUploads,
            showHiddenFiles = form.showHiddenFiles,
            trustAllCertificates = form.trustAllCertificates,
            connectTimeoutMillis = form.connectTimeoutSeconds * 1000,
            dataTimeoutMillis = form.dataTimeoutSeconds * 1000,
            lowLevelRetries = form.lowLevelRetries,
            sftpOptions = form.sftpOptions,
            ftpOptions = form.ftpOptions,
            webDavServer = form.webDavServer,
            networkProxy = form.networkProxy,
            smbShare = form.smbShare.trim().takeIf { form.protocol == Protocol.SMB }.orEmpty(),
            smbDomain = form.smbDomain.trim().takeIf { form.protocol == Protocol.SMB }.orEmpty(),
        )
    }

    fun update(transform: (ServerForm) -> ServerForm) {
        _form.value = transform(_form.value).copy(errors = emptyList())
    }

    class Factory(
        private val container: AppContainer,
        private val profileId: String?,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            ServerEditViewModel(container, profileId) as T
    }
}
