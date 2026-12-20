package com.freeftp.app.engine

import com.freeftp.core.RemoteFile
import com.freeftp.core.Protocol
import com.freeftp.core.Credentials
import com.freeftp.core.SftpOptions
import com.freeftp.core.ServerProfile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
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

    @Test
    fun `cross server planning keeps matching absolute paths because the trees are separate`() {
        val file = RemoteFile("/docs/report.txt", isDirectory = false, size = 12)

        val plan = planCrossServerCopyMove(listOf(file), "/docs").single()

        assertEquals("/docs/report.txt", plan.targetPath)
    }

    @Test
    fun `rclone config sections use lowercase keys and keep values on one line`() {
        val section = renderRcloneConfigSection(
            "vibetransfer_src",
            linkedMapOf("TYPE" to "sftp", "KEY_PEM" to "line1\nline2"),
        )

        assertTrue(section.startsWith("[vibetransfer_src]\n"))
        assertTrue(section.contains("type = sftp\n"))
        assertTrue(section.contains("key_pem = line1\\nline2\n"))
    }

    @Test
    fun `remote roots preserve each protocol's path convention`() {
        val sftp = ServerProfile(
            id = "sftp",
            name = "SFTP",
            protocol = Protocol.SFTP,
            host = "example.test",
            credentials = Credentials.Password("user", "secret"),
        )
        val smb = sftp.copy(
            id = "smb",
            protocol = Protocol.SMB,
            port = 445,
            smbShare = "Share",
        )

        assertEquals("vibetransfer_src:/", rcloneRemoteRoot(sftp, "vibetransfer_src"))
        assertEquals("vibetransfer_dst:Share/", rcloneRemoteRoot(smb, "vibetransfer_dst"))
        assertEquals("site:", rcloneRemoteRoot(sftp.copy(protocol = Protocol.CLOUD), "site"))
    }

    @Test
    fun `sftp copy optimization enables concurrent writes while ftp is unchanged`() {
        val sftp = ServerProfile(
            id = "sftp",
            name = "SFTP",
            protocol = Protocol.SFTP,
            host = "example.test",
            credentials = Credentials.Password("user", "secret"),
            sftpOptions = SftpOptions(concurrentWrites = false),
        )
        val ftp = sftp.copy(protocol = Protocol.FTP, port = 21)

        assertTrue(needsSftpCopyOptimization(sftp))
        assertTrue(optimizeSftpForCopy(sftp).sftpOptions.concurrentWrites)
        val config = buildSiteConfig(optimizeSftpForCopy(sftp), { it }, { "host-key" })
        assertEquals("false", config["DISABLE_CONCURRENT_WRITES"])
        assertFalse(needsSftpCopyOptimization(ftp))
        assertEquals(ftp, optimizeSftpForCopy(ftp))
    }
}
