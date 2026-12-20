package com.freeftp.app

import com.freeftp.app.engine.RcloneCopyMoveKind
import com.freeftp.core.RemoteFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Files staged for Paste, including across different servers. */
data class FileClipboard(
    val sourceProfileId: String,
    val sourceProfileName: String,
    val kind: RcloneCopyMoveKind,
    val entries: List<RemoteFile>,
)

class FileClipboardStore {
    private val _state = MutableStateFlow<FileClipboard?>(null)
    val state: StateFlow<FileClipboard?> = _state.asStateFlow()
    val current: FileClipboard? get() = _state.value

    fun put(clipboard: FileClipboard) {
        _state.value = clipboard
    }

    fun clear() {
        _state.value = null
    }
}
