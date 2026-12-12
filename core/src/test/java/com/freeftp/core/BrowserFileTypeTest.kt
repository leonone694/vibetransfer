package com.freeftp.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BrowserFileTypeTest {
    @Test
    fun `specific MIME identifies files with no usable extension`() {
        val file = RemoteFile("/photo", isDirectory = false, mimeType = " Image/PNG; charset=utf-8 ")
        assertEquals(BrowserFileType.IMAGE, BrowserFileType.of(file))
        assertEquals(BrowserFileType.PDF, BrowserFileType.of(file.copy(path = "/report.bin", mimeType = "application/pdf")))
    }

    @Test
    fun `generic MIME uses case insensitive extensions`() {
        val file = RemoteFile("/bundle.TAR.GZ", isDirectory = false, mimeType = "application/octet-stream")
        assertEquals(BrowserFileType.ARCHIVE, BrowserFileType.of(file))
        assertEquals(BrowserFileType.CODE, BrowserFileType.of(file.copy(path = "/config.YAML", mimeType = "text/plain")))
        assertEquals(BrowserFileType.OTHER, BrowserFileType.of(file.copy(path = "/file.bin")))
    }
}
