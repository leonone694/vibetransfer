package com.freeftp.core.sftp

import com.freeftp.core.Credentials
import com.freeftp.core.Protocol
import com.freeftp.core.RemoteException
import com.freeftp.core.ServerProfile
import com.freeftp.core.testing.EmbeddedSftpServer
import com.freeftp.core.testing.randomBytes
import java.io.ByteArrayInputStream
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class SftpUploadPartTest {

    @TempDir
    lateinit var workspace: Path

    private lateinit var root: Path
    private lateinit var server: EmbeddedSftpServer
    private lateinit var client: SftpRemoteClient

    @BeforeEach
    fun setUp() {
        root = workspace.resolve("served").also { it.createDirectories() }
        server = EmbeddedSftpServer(root, hostKeyFile = workspace.resolve("hostkey.ser")).start()
        client = SftpRemoteClient(
            ServerProfile(
                id = "sftp",
                name = "Test SFTP",
                protocol = Protocol.SFTP,
                host = "127.0.0.1",
                port = server.port,
                credentials = Credentials.Password(EmbeddedSftpServer.USER, EmbeddedSftpServer.PASSWORD),
            )
        )
        client.connect()
    }

    @AfterEach
    fun tearDown() {
        runCatching { client.disconnect() }
        server.close()
    }

    @Test
    fun `resume validates only a bounded tail and appends the rest`() {
        val content = randomBytes(300 * 1024)
        val checkpoint = 180L * 1024
        root.resolve("upload.part").writeBytes(content.copyOf(checkpoint.toInt()))
        val start = checkpoint - 64L * 1024

        client.writeUploadPart(
            ByteArrayInputStream(content, start.toInt(), content.size - start.toInt()),
            start, content.size.toLong(), "/upload.part", checkpoint, {}, progress = {},
        )

        assertArrayEquals(content, root.resolve("upload.part").readBytes())
    }

    @Test
    fun `a corrupted remote tail requires a restart`() {
        val content = randomBytes(300 * 1024)
        val checkpoint = 180L * 1024
        val partial = content.copyOf(checkpoint.toInt())
        partial[partial.lastIndex] = (partial.last().toInt() xor 0xff).toByte()
        root.resolve("upload.part").writeBytes(partial)
        val start = checkpoint - 64L * 1024

        val error = assertThrows<RemoteException> {
            client.writeUploadPart(
                ByteArrayInputStream(content, start.toInt(), content.size - start.toInt()),
                start, content.size.toLong(), "/upload.part", checkpoint, {}, progress = {},
            )
        }
        assertTrue(error.message.orEmpty().contains("内容不一致"))
    }

    @Test
    fun `a source that shrank requires a restart`() {
        val content = randomBytes(300 * 1024)
        val checkpoint = 180L * 1024
        root.resolve("upload.part").writeBytes(content.copyOf(checkpoint.toInt()))
        val start = checkpoint - 64L * 1024
        val shorter = content.copyOf(200 * 1024)

        val error = assertThrows<RemoteException> {
            client.writeUploadPart(
                ByteArrayInputStream(shorter, start.toInt(), shorter.size - start.toInt()),
                start, content.size.toLong(), "/upload.part", checkpoint, {}, progress = {},
            )
        }
        assertTrue(error.message.orEmpty().contains("缩短"))
    }
}
