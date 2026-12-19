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
        assertThrows(SshFailure.AlreadyExists::class.java) {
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

    @Test fun `crear y renombrar no pisan lo que ya existe`() = runBlocking {
        trustServer()
        val connection = connect()
        val sftp = connection.sftp()
        sftp.createDirectory("/", "notas")
        sftp.createDirectory("/notas", "sub")
        File(remoteRoot, "notas/a.txt").writeText("a")
        File(remoteRoot, "notas/b.txt").writeText("b")
        java.nio.file.Files.createSymbolicLink(File(remoteRoot, "notas/roto").toPath(), File("nada").toPath())

        suspend fun entry(name: String) = sftp.list("/notas").single { it.name == name }
        val a = entry("a.txt")
        fun occupied(path: String, block: suspend () -> Unit) = assertEquals(
            "Ya existe: $path",
            assertThrows(SshFailure.AlreadyExists::class.java) { runBlocking { block() } }.message,
        )
        occupied("/notas") { sftp.createDirectory("/", "notas") }
        occupied("/notas/b.txt") { sftp.createDirectory("/notas", "b.txt") }
        occupied("/notas/roto") { sftp.createDirectory("/notas", "roto") }
        occupied("/notas/b.txt") { sftp.rename(a, "b.txt") }
        assertThrows(IOException::class.java) { runBlocking { sftp.rename(a, "../fuera.txt") } }
        assertEquals("b", File(remoteRoot, "notas/b.txt").readText())

        sftp.rename(a, "ñandú c.txt")
        assertEquals("a", File(remoteRoot, "notas/ñandú c.txt").readText())
        assertFalse(File(remoteRoot, "notas/a.txt").exists())
        sftp.rename(entry("sub"), "sub2")
        assertTrue(File(remoteRoot, "notas/sub2").isDirectory)
        connection.close()
    }

    @Test fun `una subida con conflictos omite o sobrescribe segun se pida`() = runBlocking {
        trustServer()
        val connection = connect()
        val sftp = connection.sftp()
        val tree = tmp.newFolder("t")
        File(tree, "a.txt").writeText("nuevo")
        File(tree, "b.txt").writeText("b")
        File(tree, "c").writeText("archivo")
        assertEquals(emptyList<String>(), sftp.conflicts(FileSource(tree), "/"))
        File(remoteRoot, "t/c").mkdirs()
        File(remoteRoot, "t/a.txt").writeText("original largo")
        assertEquals(setOf("/t/a.txt", "/t/c"), sftp.conflicts(FileSource(tree), "/").toSet())

        val skipped = sftp.upload(FileSource(tree), "/", OnConflict.SKIP)
        assertEquals(1, skipped.files)
        assertEquals(setOf("/t/a.txt", "/t/c"), skipped.skipped.toSet())
        assertEquals("original largo", File(remoteRoot, "t/a.txt").readText())

        val replaced = sftp.upload(FileSource(tree), "/", OnConflict.OVERWRITE)
        assertEquals(2, replaced.files)
        assertEquals("un archivo no reemplaza a una carpeta", listOf("/t/c"), replaced.skipped)
        assertEquals("nuevo", File(remoteRoot, "t/a.txt").readText())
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
