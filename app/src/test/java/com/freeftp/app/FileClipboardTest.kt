package com.freeftp.app

import com.freeftp.app.engine.RcloneCopyMoveKind
import com.freeftp.core.RemoteFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FileClipboardTest {

    @Test
    fun `clipboard carries source, operation and entries until cleared`() {
        val store = FileClipboardStore()
        val clipboard = FileClipboard(
            sourceProfileId = "a",
            sourceProfileName = "Server A",
            kind = RcloneCopyMoveKind.MOVE,
            entries = listOf(RemoteFile("/docs", isDirectory = true)),
        )

        store.put(clipboard)
        assertEquals(clipboard, store.current)

        store.clear()
        assertNull(store.current)
    }
}
