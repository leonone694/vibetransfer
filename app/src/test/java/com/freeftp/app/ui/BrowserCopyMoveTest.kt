package com.freeftp.app.ui

import com.freeftp.app.engine.RcloneCopyMoveKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BrowserCopyMoveTest {

    private fun progress(
        completedBytes: Long = 0,
        totalBytes: Long = 0,
        finished: Boolean = false,
        succeeded: Boolean = false,
    ) = CopyMoveProgressState(
        kind = RcloneCopyMoveKind.COPY,
        destination = "/backup",
        completedBytes = completedBytes,
        totalBytes = totalBytes,
        totalEntries = 2,
        finished = finished,
        succeeded = succeeded,
    )

    @Test
    fun `byte progress uses a determinate fraction once rclone knows the total`() {
        assertEquals(0.5f, progress(completedBytes = 50, totalBytes = 100).progressFraction)
    }

    @Test
    fun `unknown totals stay indeterminate until completion`() {
        assertNull(progress().progressFraction)
        assertEquals(1f, progress(finished = true, succeeded = true).progressFraction)
    }

    @Test
    fun `a completion callback cannot push the bar past full`() {
        assertEquals(1f, progress(completedBytes = 120, totalBytes = 100).progressFraction)
    }

    @Test
    fun `a cancelled operation finishes without reporting success`() {
        val cancelled = progress(completedBytes = 50, totalBytes = 100, finished = true)
            .copy(cancelled = true)

        assertEquals(true, cancelled.finished)
        assertEquals(false, cancelled.succeeded)
        assertEquals(true, cancelled.cancelled)
    }
}
