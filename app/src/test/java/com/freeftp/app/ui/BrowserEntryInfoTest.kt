package com.freeftp.app.ui

import com.freeftp.core.RemoteFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BrowserEntryInfoTest {

    @Test
    fun `visible directory contents are split into files and subfolders`() {
        val entries = listOf(
            RemoteFile("/alpha", isDirectory = true),
            RemoteFile("/one.txt", isDirectory = false, size = 10),
            RemoteFile("/nested-link", isDirectory = true, isSymlink = true),
            RemoteFile("/two.bin", isDirectory = false, size = 20),
        )

        assertEquals(
            DirectoryContentCounts(files = 2, folders = 2),
            directoryContentCounts(entries),
        )
    }

    @Test
    fun `an empty directory has zero counts`() {
        assertEquals(DirectoryContentCounts(0, 0), directoryContentCounts(emptyList()))
    }
}
