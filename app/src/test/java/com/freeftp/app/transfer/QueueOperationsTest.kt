package com.freeftp.app.transfer

import com.freeftp.core.RemoteFileAlreadyExistsException
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class QueueOperationsTest {
    private fun row(id: Int, state: TransferState = TransferState.FAILED) = TransferTask(
        id.toString(), "site", "1", "MyFilen", "/photos/$id.jpg", "uri/$id",
        TransferEngine.RCLONE_UPLOAD, state,
    )

    @Test
    fun skipOnlyConfirmedDestinationConflicts() {
        for (engine in listOf(TransferEngine.RCLONE_UPLOAD, TransferEngine.SSHJ_UPLOAD)) {
            val task = row(1).copy(engine = engine)
            val conflict = RemoteFileAlreadyExistsException(task.remotePath)
            assertTrue(task.isDuplicate(conflict))
            assertTrue(task.copy(error = conflict.message).isLegacyDuplicate())
            assertFalse(task.isDuplicate(RemoteFileAlreadyExistsException(task.remotePart)))
            assertFalse(task.isDuplicate(IllegalStateException(conflict.message)))
            assertFalse(task.copy(error = "Already exists: /other").isLegacyDuplicate())
            assertFalse(task.copy(committing = true).isDuplicate(conflict))
            assertFalse(task.copy(committing = true, error = conflict.message).isLegacyDuplicate())
            assertFalse(task.copy(engine = TransferEngine.RCLONE_DOWNLOAD).isDuplicate(conflict))
        }
        assertTrue(TransferState.SKIPPED.isTerminal)
        assertFalse(TransferState.SKIPPED.canCancel)
    }

    @Test
    fun allStatesHaveExactlyOneTabAndWorkersAreVisibleFirst() {
        val tasks = TransferState.entries.map { row(it.ordinal, it) }
        val view = QueueView(tasks, "")
        val visible = TransferTab.entries.flatMap { view[it] }
        assertEquals(tasks.size, visible.size)
        assertEquals(tasks.toSet(), visible.toSet())
        val queue = view[TransferTab.QUEUE]
        assertTrue(queue.take(3).all { it.state.isActive && it.state != TransferState.QUEUED })
        assertEquals(TransferState.QUEUED, queue[3].state)
        assertTrue(queue.takeLast(2).all { !it.state.isActive })
        for (tab in TransferTab.entries.drop(1)) assertEquals(tab.terminal, view[tab].single().state)
    }

    @Test
    fun retryThousandsWithoutTouchingOtherCategoriesOrNewFailures() {
        val tasks = List(6000) { row(it, when (it % 3) {
            0 -> TransferState.FAILED
            1 -> TransferState.SKIPPED
            else -> TransferState.COMPLETED
        }) }
        val view = QueueView(tasks, "FILEN")
        assertEquals(2000, view[TransferTab.SKIPPED].size)
        val ids = view[TransferTab.FAILED].mapTo(hashSetOf()) { it.id }
        val live = tasks + row(6000)
        val retried = live.retryFailures(ids, true) { fail<Unit>("unexpected abort") }
        assertEquals(2000, retried.count { it.state == TransferState.QUEUED })
        assertEquals(live.map { it.id }, retried.map { it.id })
        for (i in live.indices) if (live[i].id !in ids) assertSame(live[i], retried[i])
        assertEquals(retried, retried.retryFailures(ids, true) { error("unexpected abort") })
    }

    @Test
    fun filteredRetryRetainsCheckpointsAndExcludesUncertainCommits() {
        val resumable = row(1).copy(engine = TransferEngine.RCLONE_DOWNLOAD, checkpoint = 99,
            outputPending = true, outputUri = "temp1", error = "Timeout")
        val other = row(2).copy(error = "Permission denied")
        val uncertain = row(3).copy(committing = true, error = "Timeout")
        val tasks = listOf(resumable, other, uncertain)
        val shown = QueueView(tasks, " timeout ")[TransferTab.FAILED]
        assertEquals(listOf(uncertain, resumable), shown)
        val result = tasks.retryFailures(shown.mapTo(hashSetOf()) { it.id }, true) { error("unexpected abort") }
        assertEquals(resumable.copy(state = TransferState.QUEUED, error = null, transferred = 99), result[0])
        assertSame(other, result[1])
        assertSame(uncertain, result[2])
        assertEquals(listOf(other), QueueView(tasks, "photos/2")[TransferTab.FAILED])
    }

    @Test
    fun discardsOnlyExplicitlyApprovedInvalidCheckpoints() {
        val download = row(1).copy(engine = TransferEngine.RCLONE_DOWNLOAD, checkpoint = 12,
            outputPending = true, outputUri = "temp1", restartRequired = true)
        val ssh = row(2).copy(engine = TransferEngine.SSHJ_UPLOAD, checkpoint = 5, restartRequired = true)
        val tasks = listOf(download, ssh, row(3).copy(transferred = 222), row(4, TransferState.PAUSED))
        val ids = tasks.mapTo(hashSetOf()) { it.id }
        val aborted = mutableListOf<String?>()
        val safe = tasks.retryFailures(ids, false, aborted::add)
        assertTrue(aborted.isEmpty())
        assertSame(download, safe[0])
        assertSame(ssh, safe[1])
        assertEquals(0L, safe[2].transferred)
        assertEquals(TransferState.PAUSED, safe[3].state)
        val all = tasks.retryFailures(ids, true, aborted::add)
        assertEquals(listOf("temp1"), aborted)
        assertFalse(all[0].outputPending)
        assertNull(all[0].outputUri)
        assertEquals(TransferEngine.RCLONE_UPLOAD, all[1].engine)
        assertTrue(all.take(3).all { it.checkpoint == 0L && !it.restartRequired && it.state == TransferState.QUEUED })
    }
}
