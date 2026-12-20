package com.freeftp.app.engine

import com.freeftp.core.RemoteFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RcloneFileOperationTest {

    @Test
    fun `files and folders keep their names inside the destination`() {
        val file = RemoteFile("/docs/report.txt", isDirectory = false, size = 12)
        val folder = RemoteFile("/docs/archive", isDirectory = true)

        val plans = planCopyMove(listOf(file, folder), "/backup/2026/")

        assertEquals(
            listOf("/backup/2026/report.txt", "/backup/2026/archive"),
            plans.map { it.targetPath },
        )
    }

    @Test
    fun `copying into the source folder would overwrite the same name and is rejected`() {
        val file = RemoteFile("/docs/report.txt", isDirectory = false, size = 12)
        val folder = RemoteFile("/docs/archive", isDirectory = true)

        assertEquals("目标位置与源位置相同", copyMoveDestinationProblem(listOf(file), "/docs"))
        assertEquals("目标位置与源位置相同", copyMoveDestinationProblem(listOf(folder), "/docs"))
        assertThrows<IllegalArgumentException> { planCopyMove(listOf(file), "/docs") }
    }

    @Test
    fun `a folder cannot be copied or moved into itself or a descendant`() {
        val folder = RemoteFile("/docs", isDirectory = true)

        assertEquals(
            "不能将文件夹 docs 复制或移动到自身内部",
            copyMoveDestinationProblem(listOf(folder), "/docs"),
        )
        assertEquals(
            "不能将文件夹 docs 复制或移动到自身内部",
            copyMoveDestinationProblem(listOf(folder), "/docs/nested"),
        )
        assertThrows<IllegalArgumentException> { planCopyMove(listOf(folder), "/docs/nested") }
    }

    @Test
    fun `a sibling with a matching name prefix is a valid destination`() {
        val folder = RemoteFile("/docs", isDirectory = true)

        assertNull(copyMoveDestinationProblem(listOf(folder), "/documents"))
        assertEquals("/documents/docs", planCopyMove(listOf(folder), "/documents").single().targetPath)
    }

    @Test
    fun `an empty operation is rejected`() {
        assertThrows<IllegalArgumentException> { planCopyMove(emptyList(), "/backup") }
    }
}
