package dev.terxminator.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.terxminator.aurx.AurxCli
import dev.terxminator.aurx.AurxEngine
import dev.terxminator.aurx.AurxIo
import dev.terxminator.aurx.AurxPackages
import dev.terxminator.aurx.BundledSource
import dev.terxminator.aurx.Exit
import dev.terxminator.aurx.PublicKey
import dev.terxminator.aurx.SerialStore
import dev.terxminator.aurx.TRUSTED_KEYS
import dev.terxminator.aurx.parseIndex
import dev.terxminator.aurx.verifyIndex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile

/** El índice y el paquete piloto que viajan en el APK. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class AurxPilotTest {
    @get:Rule val folder = TemporaryFolder()

    private val assets = File("src/main/assets/aurx")
    private val port = File("../tools/aurx/piloto")
    private val index by lazy { parseIndex(File(assets, "index.json").readBytes()) }
    private val pilot by lazy { index.packages.single() }
    private val archive by lazy { File(assets, pilot.archive.path) }

    private fun entries() = ZipFile(archive).use { zip ->
        zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes() }
    }

    @Test
    fun theIndexDescribesThePackageThatShips() {
        assertEquals("mksh-utils", pilot.name)
        assertEquals(pilot.archive.size, archive.length())
        val sha256 = MessageDigest.getInstance("SHA-256").digest(archive.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals(pilot.archive.sha256, sha256)
        assertEquals(pilot.archive.installedSize, entries().values.sumOf { it.size }.toLong())
        assertEquals(listOf(archive.name), File(assets, "packages").list()!!.toList())
    }

    @Test
    fun itsEntriesAreTheSourcesUnderHome() {
        val entries = entries()
        val sources = mapOf(
            "home/.config/mksh-utils/config" to "config",
            "home/.local/share/mksh-utils/extraer.sh" to "extraer.sh",
            "home/.local/share/mksh-utils/notas.sh" to "notas.sh",
        )
        assertEquals(sources.keys.toList(), entries.keys.toList())
        sources.forEach { (entry, source) -> assertArrayEquals(entry, File(port, "src/$source").readBytes(), entries[entry]) }
        pilot.commands.values.forEach { assertTrue(it, "home/$it" in entries) }
    }

    /** El piloto de verdad, con su firma de verdad, de principio a fin. */
    @Test
    fun itInstallsVerifiesAndUninstalls() {
        val root = folder.root.canonicalFile
        val home = File(root, "home").apply { mkdirs() }
        val state = File(root, "aurx")
        val engine = AurxEngine(
            BundledSource { File(assets, it).inputStream() }, TRUSTED_KEYS, SerialStore(File(state, "repos.json")), 6,
        )
        val cli = AurxCli(engine, AurxPackages(engine, home, state, { File("/lib/libaurx.so") }, LOCAL_TOOLS.keys, emptyList()))
        val output = StringBuilder()
        val io = object : AurxIo {
            override val interactive = false
            override fun out(text: String) { output.appendLine(text) }
            override fun err(text: String) { output.appendLine(text) }
            override fun ask(question: String) = ""
            override fun checkCancelled() = Unit
        }
        fun run(vararg args: String) = assertEquals(output.toString(), Exit.OK, cli.run(args.toList(), root, io))

        run("install", "mksh-utils")
        for (source in listOf("notas.sh", "extraer.sh")) {
            assertArrayEquals(File(port, "src/$source").readBytes(), File(home, ".local/share/mksh-utils/$source").readBytes())
        }
        assertEquals(File("/lib/libaurx.so").toPath(), Files.readSymbolicLink(File(home, ".local/bin/notas").toPath()))
        assertTrue(File(state, "commands/extraer").isFile)
        run("verify")
        run("list")
        assertTrue(output.toString(), "mksh-utils 1.0.0-1  piloto" in output)
        run("remove", "mksh-utils")
        assertEquals(listOf(".local", ".local/bin"), home.walk().drop(1).map { it.relativeTo(home).path }.toList())
    }

    @Test
    fun thisVersionCanUseIt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        assertTrue(pilot.minApp <= version)
    }

    /** Falla hasta que el índice se firme con la llave real y su pública esté en TrustedKeys.kt. */
    @Test
    fun theIndexIsSignedWithATrustedKey() {
        val signature = File(assets, "index.json.sig")
        assertTrue("Falta firmar el piloto (tools/aurx/firmar.py)", signature.isFile)
        verifyIndex(File(assets, "index.json").readBytes(), signature.readText(), TRUSTED_KEYS.map(PublicKey::parse))
    }
}
