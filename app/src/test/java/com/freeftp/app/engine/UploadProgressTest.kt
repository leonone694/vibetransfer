package com.freeftp.app.engine

import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UploadProgressTest {
    private var seconds = 0L
    private fun upload() = UploadProgress(12L, 30_000) { TimeUnit.SECONDS.toNanos(seconds) }

    @Test
    fun backendKeepsAdvancingAfterRequestBodyIsWritten() {
        val active = upload()
        val stalled = upload()
        val updates = mutableListOf<Long>()
        for (chunk in 1L..12L) {
            seconds = chunk * 4
            active.sample(chunk, updates::add)
            stalled.sample(0, updates::add)
            assertFalse(active.idle())
        }
        assertTrue(stalled.idle())
        assertEquals((1L..12L).toList(), updates)
    }

    @Test
    fun repeatedStatsAndRetriesDoNotExtendIdleDeadline() {
        val upload = upload()
        val updates = mutableListOf<Long>()
        upload.sample(7, updates::add)
        seconds = 29
        upload.sample(7, updates::add)
        upload.sample(0, updates::add)
        seconds = 30
        assertTrue(upload.idle())
        assertEquals(listOf(7L), updates)
    }

    @Test
    fun rateLimitWaitKeepsWriterAliveWithoutReportingLocalBytes() {
        val upload = upload()
        seconds = 25
        upload.activity()
        seconds = 50
        assertFalse(upload.idle())
        val updates = mutableListOf<Long>()
        upload.sample(15, updates::add)
        upload.sample(12, updates::add)
        assertEquals(listOf(12L), updates)
    }
}
