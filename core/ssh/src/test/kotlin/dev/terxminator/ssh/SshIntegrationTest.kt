package dev.terxminator.ssh

import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.server.shell.ProcessShellFactory
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Ejercita la capa de red real contra un servidor SSH embebido. Requiere /bin/sh. */
class SshIntegrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: SshServer
    private lateinit var remoteRoot: File
    private val hostKeys = MemoryHostKeys()
    private val connector = SshConnector(hostKeys)

    @Before fun startServer() {
        remoteRoot = tmp.newFolder("remote")
        server = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider()
            setPasswordAuthenticator { user, password, _ -> user == "ana" && password == "secreta" }
            shellFactory = ProcessShellFactory("/bin/sh", "/bin/sh")
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(remoteRoot.toPath())
            start()
        }
    }

    @After fun stopServer() = server.stop(true)

    private suspend fun connect(password: String = "secreta") =
        connector.connect("127.0.0.1", server.port, "ana", SshCredentials.Password(password.toCharArray()))

    private suspend fun trustServer() {
        try {
            connect()
        } catch (e: SshFailure.HostKeyUnknown) {
            hostKeys.trust(e.key)
        }
    }

    @Test fun `un host desconocido se rechaza hasta confiar en su clave`() {
        val failure = assertThrows(SshFailure.HostKeyUnknown::class.java) { runBlocking { connect() } }
        assertTrue(failure.key.fingerprint.startsWith("SHA256:"))
        runBlocking {
            hostKeys.trust(failure.key)
            connect().close()
        }
    }

    @Test fun `una clave de host distinta se rechaza`() {
        runBlocking { trustServer() }
        hostKeys.entries.replaceAll { it.copy(blob = "AAAA") }
        assertThrows(SshFailure.HostKeyChanged::class.java) { runBlocking { connect() } }
    }

    @Test fun `una password incorrecta es un fallo de autenticacion`() {
        runBlocking { trustServer() }
        assertThrows(SshFailure.AuthenticationFailed::class.java) { runBlocking { connect("mala") } }
    }

    @Test fun `la shell entrega su salida y el codigo de salida`() = runBlocking {
        trustServer()
        val connection = connect()
        val shell = connection.openShell(TermSize(80, 24))
        val output = StringBuilder()
        shell.write("echo hola\$((1+1)); exit 3\n".toByteArray())
        val status = shell.pump { output.append(it.decodeToString()) }
        connection.close()
        assertTrue(output.toString(), "hola2" in output)
        assertEquals(3, status)
    }

    @Test fun `un arbol sube y baja sin cambios`() = runBlocking {
        trustServer()
        val connection = connect()
        val sftp = connection.sftp()
        val content = ByteArray(300_000) { (it * 31).toByte() }
        val tree = tmp.newFolder("proyecto")
        File(tree, "sub").mkdir()
        File(tree, "sub/datos.bin").writeBytes(content)
        File(tree, "vacio.txt").createNewFile()

        assertEquals(2, sftp.upload(FileSource(tree), sftp.home()).files)
        assertArrayEquals(content, File(remoteRoot, "proyecto/sub/datos.bin").readBytes())
        assertThrows(IOException::class.java) {
            runBlocking { sftp.upload(FileSource(File(tree, "vacio.txt")), "/proyecto") }
        }

        val downloads = tmp.newFolder("descargas")
        val remoteTree = sftp.list(sftp.home()).single { it.name == "proyecto" }
        assertEquals(content.size.toLong(), sftp.download(remoteTree, FileDirectory(downloads)).bytes)
        assertArrayEquals(content, File(downloads, "proyecto/sub/datos.bin").readBytes())

        sftp.delete(remoteTree)
        assertFalse(File(remoteRoot, "proyecto").exists())
        connection.close()
    }

    @Test fun `los nombres remotos no pueden salir del destino`() {
        for (name in listOf("..", ".", "", "../x", "a/b")) {
            assertThrows(IOException::class.java) { SftpSession.requireSafeName(name) }
        }
    }

    private class MemoryHostKeys : HostKeyStore {
        val entries = mutableListOf<HostKey>()
        override suspend fun find(host: String, port: Int) = entries.toList()
        override suspend fun trust(key: HostKey) { entries += key }
        override suspend fun forget(host: String, port: Int) = entries.clear()
    }

    private class FileSource(private val file: File) : LocalSource {
        override val name: String get() = file.name
        override val isDirectory get() = file.isDirectory
        override val size get() = file.length()
        override fun children() = file.listFiles().orEmpty().map(::FileSource)
        override fun open() = file.inputStream()
    }

    private class FileDirectory(private val dir: File) : LocalDirectory {
        override fun directory(name: String) = FileDirectory(File(dir, name).apply { mkdirs() })
        override fun createFile(name: String) = object : LocalFile {
            private val file = File(dir, name)
            override fun open() = file.outputStream()
            override fun delete() { file.delete() }
        }
    }
}
