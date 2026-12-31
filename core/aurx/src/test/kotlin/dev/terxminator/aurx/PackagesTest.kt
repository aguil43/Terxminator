package dev.terxminator.aurx

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/** install, list, remove y verify, con sus conflictos. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class PackagesTest {
    @get:Rule val folder = TemporaryFolder()

    private val tablet by lazy { Tablet(folder.root) }
    private val script = ".local/share/demo/hola.sh"
    private val config = ".config/demo/config"
    private val files = mapOf(script to "echo hola\n", config to "A=1\n")
    private val backups = ".local/state/aurx/backups/demo/20261222-103000"

    private fun publish(files: Map<String, String> = this.files, version: String = "1.0.0") =
        tablet.publish(files = files, version = version, commands = mapOf("hola" to script))

    private fun records() = JSONObject(File(tablet.state, "installed.json").readText())
        .getJSONArray("packages").getJSONObject(0).getJSONArray("files")
        .let { list -> (0 until list.length()).map { list.getJSONObject(it) } }
        .associateBy { it.getString("path") }

    private fun origin(path: String) = records().getValue(path).getString("origin")

    private fun yes() = RecordingIo { "s" }

    @Test
    fun installsListsVerifiesAndRemovesWithoutLeavingAnything() {
        publish()
        assertEquals("No hay ningún paquete instalado.\n", tablet.ok("list").out)
        val result = tablet.ok("install", "demo")
        assertTrue(result.out, "Instalado demo 1.0.0-1." in result.out)
        assertEquals("echo hola\n", tablet.read(script))
        assertEquals(tablet.client.toPath(), Files.readSymbolicLink(tablet.file(".local/bin/hola").toPath()))
        assertEquals("echo hola\n", File(tablet.state, "commands/hola").readText())
        assertEquals("created", origin(config))
        assertEquals("demo 1.0.0-1  piloto\n", tablet.ok("list").out)
        assertTrue("correcto   comando hola" in tablet.ok("verify").out)
        assertTrue("ya está instalado" in tablet.ok("install", "demo").out)
        val saved = JSONObject(File(tablet.state, "installed.json").readText())
        assertTrue(saved.getString("transaction").isNotEmpty())
        tablet.assertSettled()

        tablet.ok("remove", "demo")
        // ~/.local/bin no se quita: la usa la app.
        assertEquals(mapOf(".local" to "carpeta", ".local/bin" to "carpeta"), tablet.snapshot())
        assertFalse(File(tablet.state, "commands/hola").exists())
        tablet.fails(Exit.ERROR, "no está instalado", "remove", "demo")
        tablet.fails(Exit.ERROR, "no está instalado", "verify", "demo")
    }

    @Test
    fun keepsFoldersThatWereThereOrHaveOtherThings() {
        publish()
        tablet.file(".config").mkdirs()
        tablet.ok("install", "demo")
        tablet.write(".local/share/demo/mio", "mío")
        tablet.ok("remove", "demo")
        assertTrue(tablet.exists(".config"))
        assertFalse(tablet.exists(".config/demo"))
        assertEquals("mío", tablet.read(".local/share/demo/mio"))
    }

    @Test
    fun anIdenticalFileStaysTheUsers() {
        publish()
        tablet.write(config, "A=1\n")
        tablet.ok("install", "demo")
        assertEquals("existing", origin(config))
        tablet.ok("remove", "demo")
        assertEquals("A=1\n", tablet.read(config))
    }

    @Test
    fun asksOnceBeforeReplacingAndRestoresOnRemove() {
        publish()
        tablet.write(config, "mío\n")
        tablet.write(script, "mi script\n")
        val before = tablet.snapshot()

        for (answer in listOf("", "n", "no", "x")) {
            val io = RecordingIo { answer }
            val result = tablet.fails(Exit.CONFLICT, "Cancelado", "install", "demo", io = io)
            assertEquals(1, io.questions)
            assertTrue("~/$config" in result.err && "~/$script" in result.err)
            assertEquals(before, tablet.snapshot())
        }
        val silent = RecordingIo(interactive = false) { "s" }
        tablet.fails(Exit.CONFLICT, "--backup", "install", "demo", io = silent)
        assertEquals(0, silent.questions)
        assertEquals(before, tablet.snapshot())
        tablet.assertSettled()

        val result = tablet.ok("install", "demo", io = RecordingIo { " Sí " })
        assertTrue("respaldado en ~/$backups/$config" in result.out)
        assertEquals("A=1\n", tablet.read(config))
        assertEquals("mío\n", tablet.read("$backups/$config"))
        assertEquals("replaced", origin(config))
        assertEquals("$backups/$config", records().getValue(config).getString("backup"))

        tablet.ok("remove", "demo")
        assertEquals("mío\n", tablet.read(config))
        assertEquals("mi script\n", tablet.read(script))
        assertFalse(tablet.exists(".local/state/aurx"))
    }

    @Test
    fun backupDoesNotAskAndNeverOverwritesAnOlderBackup() {
        publish()
        tablet.write(config, "nuevo\n")
        tablet.write("$backups/$config", "antiguo\n")
        val io = RecordingIo(interactive = false)
        tablet.ok("install", "demo", "--backup", io = io)
        assertEquals(0, io.questions)
        assertEquals("antiguo\n", tablet.read("$backups/$config"))
        assertEquals("nuevo\n", tablet.read("$backups-2/$config"))
    }

    @Test
    fun whatCannotBeReplacedStopsEverything() {
        publish()
        fun blocked(message: String, prepare: () -> Unit) {
            tablet.home.deleteRecursively()
            tablet.home.mkdirs()
            prepare()
            val before = tablet.snapshot()
            tablet.fails(Exit.CONFLICT, message, "install", "demo")
            tablet.fails(Exit.CONFLICT, message, "install", "demo", "--backup")
            assertEquals(before, tablet.snapshot())
            tablet.assertSettled()
        }
        blocked("no es un archivo") { tablet.file(config).mkdirs() }
        blocked("no es un archivo") { tablet.link(config, File(tablet.home, "otro")) }
        blocked("ocupa el sitio de una carpeta") { tablet.write(".config", "x") }
        blocked("fuera de ~") { tablet.link(".config", tablet.outside) }
        blocked("fuera de ~") { tablet.link(".config", File(tablet.home, "roto")) }
        blocked("reservado") {
            tablet.file(".ssh").mkdirs()
            tablet.link(".config/demo", tablet.file(".ssh"))
        }
        blocked("comando hola") { tablet.write(".local/bin/hola", "mío") }
        blocked("comando hola") { tablet.file(".local/bin/hola").mkdirs() }
        blocked("comando hola") { tablet.link(".local/bin/hola", File("/system/bin/ls")) }
        blocked(".local/bin/hola") { tablet.link(".local/bin", tablet.outside) }
        assertEquals(emptyList<String>(), tablet.outside.list()!!.toList())
        File(tablet.system, "hola").apply { writeText("x"); setExecutable(true) }
        blocked("Android ya tiene") {}
    }

    @Test
    fun theLongestPathsCanStillBeBackedUp() {
        val long = "a".repeat(120) + "/" + "b".repeat(120)
        tablet.publish(files = mapOf(long to "1"))
        tablet.write(long, "mío")
        tablet.ok("install", "demo", "--backup")
        tablet.ok("verify")
        tablet.ok("remove", "demo")
        assertEquals("mío", tablet.read(long))
    }

    @Test
    fun backupsNeverLeaveHome() {
        publish()
        for (prepare in listOf<() -> Unit>(
            { tablet.link(".local/state", tablet.outside) },
            { tablet.write(".local/state", "un archivo") },
        )) {
            tablet.home.deleteRecursively()
            tablet.write(config, "mío")
            prepare()
            val before = tablet.snapshot()
            tablet.fails(Exit.CONFLICT, "No se puede respaldar", "install", "demo", "--backup")
            assertEquals(before, tablet.snapshot())
        }
        assertEquals(emptyList<String>(), tablet.outside.list()!!.toList())
    }

    @Test
    fun aFileChangedJustAsItWasSetAsideIsKept() {
        publish()
        tablet.ok("install", "demo")
        // Como un editor que sigue escribiendo en el archivo ya apartado, justo antes de limpiar.
        tablet.checkpoint = {
            File(tablet.state, "staging").walkTopDown()
                .filter { it.parentFile?.name == "old" && it.readText() == "A=1\n" }
                .forEach { it.writeText("escrito tarde\n") }
        }
        val result = tablet.run("remove", "demo", cli = tablet.engine().first)
        assertEquals(result.all, Exit.OK, result.code)
        assertEquals("escrito tarde\n", tablet.read("$backups/$config"))
        tablet.assertSettled()
    }

    @Test
    fun aFolderThatLinksInsideHomeIsFollowed() {
        publish()
        tablet.file("dotfiles").mkdirs()
        tablet.link(".config", tablet.file("dotfiles"))
        tablet.ok("install", "demo")
        assertEquals("A=1\n", tablet.read("dotfiles/demo/config"))
        tablet.ok("remove", "demo")
        assertTrue(tablet.exists(".config"))
        assertFalse(tablet.exists("dotfiles/demo/config"))
    }

    @Test
    fun allConflictsAreShownTogether() {
        publish()
        tablet.file(config).mkdirs()
        tablet.write(".local/bin/hola", "mío")
        val result = tablet.fails(Exit.CONFLICT, "comando hola", "install", "demo")
        assertTrue(result.err, "~/$config" in result.err)
    }

    @Test
    fun commandsOfTheAppOrOfOtherPackagesAreTaken() {
        tablet.publish("uno", mapOf("uno.sh" to "1"), commands = mapOf("hola" to "uno.sh"))
        tablet.publish("dos", mapOf("dos.sh" to "2"), commands = mapOf("hola" to "dos.sh"))
        tablet.publish("tres", mapOf("tres.sh" to "3"), commands = mapOf("nvim" to "tres.sh"))
        tablet.publish("cuatro", mapOf("uno.sh" to "1"))
        tablet.ok("install", "uno")
        tablet.fails(Exit.CONFLICT, "es del paquete uno", "install", "dos")
        tablet.fails(Exit.CONFLICT, "es de la app", "install", "tres")
        tablet.fails(Exit.CONFLICT, "~/uno.sh es del paquete uno", "install", "cuatro", "--backup")
        tablet.file("uno.sh").delete() // aunque falte en el disco
        tablet.fails(Exit.CONFLICT, "es del paquete uno", "install", "cuatro", "--backup")
    }

    @Test
    fun whatCannotBeUsedIsNotInstalled() {
        tablet.publish("raro", mapOf("a" to "1"), type = "binario")
        tablet.fails(Exit.ERROR, "versión más nueva", "install", "raro")
        tablet.fails(Exit.ERROR, "No hay ningún paquete", "install", "nada")
        publish()
        File(folder.root, "repo/packages/demo-1.0.0.zip").appendText("x")
        tablet.fails(Exit.UNTRUSTED, "tamaño", "install", "demo")
        File(folder.root, "repo/packages/demo-1.0.0.zip").delete()
        tablet.fails(Exit.ERROR, "No se encuentra el paquete", "install", "demo")
        assertEquals(emptyMap<String, String>(), tablet.snapshot())
        tablet.assertSettled()
    }

    @Test
    fun nativePackagesAreInstalledLikeTheOthers() {
        tablet.publish("nativo", mapOf(".local/share/n/n" to "echo n"), commands = mapOf("n" to ".local/share/n/n"), type = NATIVE_OVERLAY)
        tablet.ok("install", "nativo")
        tablet.ok("verify", "nativo")
        tablet.ok("remove", "nativo")
        assertTrue(!tablet.file(".local/share/n").exists())
    }

    @Test
    fun installsFromAFolderIndex() {
        publish()
        tablet.ok("install", "demo", "--index", "repo/index.json")
        assertEquals("A=1\n", tablet.read(config))
    }

    @Test
    fun repairsMissingAndChangedFiles() {
        publish()
        tablet.ok("install", "demo")
        tablet.file(script).delete()
        tablet.file(".local/bin/hola").delete()
        val broken = tablet.fails(Exit.MODIFIED, "falta      ~/$script", "verify", "demo")
        assertTrue("falta      comando hola" in broken.out)
        tablet.ok("install", "demo")
        tablet.ok("verify")

        tablet.write(config, "cambiado\n")
        tablet.fails(Exit.MODIFIED, "modificado ~/$config", "verify")
        tablet.fails(Exit.CONFLICT, "Cancelado", "install", "demo")
        assertEquals("cambiado\n", tablet.read(config))
        tablet.ok("install", "demo", io = yes())
        assertEquals("A=1\n", tablet.read(config))
        assertEquals("cambiado\n", tablet.read("$backups/$config"))
        assertEquals("created", origin(config))
        tablet.ok("remove", "demo")
        assertEquals("cambiado\n", tablet.read("$backups/$config"))
    }

    @Test
    fun verifyNoticesForeignCommandLinks() {
        publish()
        tablet.ok("install", "demo")
        tablet.file(".local/bin/hola").delete()
        tablet.write(".local/bin/hola", "mío")
        tablet.fails(Exit.MODIFIED, "ajeno", "verify")
        tablet.ok("remove", "demo")
        assertEquals("mío", tablet.read(".local/bin/hola"))
    }

    @Test
    fun updatingReplacesUntouchedFilesAndDropsOldOnes() {
        publish(files + mapOf("viejo/a" to "a", "viejo/b" to "b", "mio" to "ya estaba").also { tablet.write("mio", "ya estaba") })
        tablet.ok("install", "demo")
        tablet.write("viejo/b", "b cambiado")
        publish(mapOf(script to "echo adiós\n", config to "A=1\n", "nuevo/c" to "c"), version = "2.0.0")
        val io = RecordingIo()
        val result = tablet.ok("install", "demo", io = io)
        assertEquals(0, io.questions)
        assertTrue(result.out, "demo 1.0.0-1 → 2.0.0-1" in result.out)
        assertTrue(result.out, "Se conserva ~/viejo/b" in result.out)
        assertEquals("echo adiós\n", tablet.read(script))
        assertFalse(tablet.exists("viejo/a"))
        assertEquals("b cambiado", tablet.read("viejo/b"))
        assertEquals("ya estaba", tablet.read("mio"))
        assertEquals(setOf(script, config, "nuevo/c"), records().keys)
        tablet.ok("verify")
        tablet.ok("remove", "demo")
        assertFalse(tablet.exists("nuevo"))
        assertEquals("b cambiado", tablet.read("viejo/b"))
    }

    @Test
    fun updatingKeepsTheOriginalBackup() {
        publish()
        tablet.write(config, "original\n")
        tablet.write(script, "original script\n")
        tablet.ok("install", "demo", "--backup")
        tablet.write(config, "retocado\n")
        tablet.publish(files = mapOf(config to "A=2\n"), version = "2.0.0")
        val result = tablet.ok("install", "demo", io = yes())
        // El script que ya no viene, intacto, deja paso otra vez al del usuario.
        assertEquals("original script\n", tablet.read(script))
        assertEquals("retocado\n", tablet.read("$backups-2/$config"))
        assertTrue(result.out, "$backups-2/$config" in result.out)
        assertEquals("$backups/$config", records().getValue(config).getString("backup"))
        tablet.ok("remove", "demo")
        assertEquals("original\n", tablet.read(config))
        assertEquals("retocado\n", tablet.read("$backups-2/$config"))
    }

    @Test
    fun updatingAsksBeforeChangingAFileThatWasAlreadyThere() {
        publish()
        tablet.write(config, "A=1\n")
        tablet.ok("install", "demo")
        publish(files + (config to "A=2\n"), version = "2.0.0")
        tablet.fails(Exit.CONFLICT, "Cancelado", "install", "demo")
        assertEquals("A=1\n", tablet.read(config))
        tablet.ok("install", "demo", io = yes())
        assertEquals("replaced", origin(config))
        tablet.ok("remove", "demo")
        assertEquals("A=1\n", tablet.read(config))
    }

    @Test
    fun removeKeepsWhatTheUserChanged() {
        publish()
        tablet.write(config, "original\n")
        tablet.ok("install", "demo", "--backup")
        tablet.write(config, "retocado\n")
        tablet.write(script, "retocado\n")
        val result = tablet.ok("remove", "demo")
        assertEquals("retocado\n", tablet.read(config))
        assertEquals("retocado\n", tablet.read(script))
        assertEquals("original\n", tablet.read("$backups/$config"))
        assertTrue(result.out, "Tu archivo original está en ~/$backups/$config" in result.out)
        assertFalse(tablet.exists(".local/bin/hola"))
    }

    @Test
    fun removeRestoresWhenTheFileIsGoneAndNeedsNoIndex() {
        publish()
        tablet.write(config, "original\n")
        tablet.ok("install", "demo", "--backup")
        tablet.file(".config").deleteRecursively()
        File(folder.root, "repo").deleteRecursively()
        tablet.ok("remove", "demo")
        assertEquals("original\n", tablet.read(config))
    }

    @Test
    fun removeNeverFollowsAFolderThatNowLeadsOutside() {
        publish()
        tablet.ok("install", "demo")
        tablet.file(".config").deleteRecursively()
        File(tablet.outside, "demo").mkdirs()
        File(tablet.outside, "demo/config").writeText("A=1\n")
        tablet.link(".config", tablet.outside)
        val result = tablet.ok("remove", "demo")
        assertTrue(result.out, "No se toca ~/$config" in result.out)
        assertEquals("A=1\n", File(tablet.outside, "demo/config").readText())
    }

    @Test
    fun linksAreRebuiltWhenTheAppMovesButNeverOverTheUsers() {
        publish()
        tablet.ok("install", "demo")
        tablet.client = File(folder.root, "lib-2/libaurx.so")
        assertEquals(emptyList<String>(), tablet.engine().second.openShell())
        assertEquals(tablet.client.toPath(), Files.readSymbolicLink(tablet.file(".local/bin/hola").toPath()))
        tablet.file(".local/bin/hola").delete()
        tablet.write(".local/bin/hola", "mío")
        assertTrue("ya está ocupado" in tablet.engine().second.openShell().single())
        assertEquals("mío", tablet.read(".local/bin/hola"))
    }

    @Test
    fun damagedStateIsNeverOverwritten() {
        publish()
        tablet.ok("install", "demo")
        val before = tablet.snapshot()
        for (name in listOf("installed.json", "transaction.json")) {
            val file = File(tablet.state, name)
            val good = if (file.exists()) file.readText() else null
            for (content in listOf("basura", """{"schema":1}""")) {
                file.writeText(content)
                for (args in listOf(listOf("list"), listOf("remove", "demo"), listOf("install", "demo"), listOf("verify"))) {
                    tablet.fails(Exit.ERROR, "está dañado", *args.toTypedArray())
                }
                assertEquals(content, file.readText())
                assertEquals(before, tablet.snapshot())
            }
            if (good == null) file.delete() else file.writeText(good)
        }
        tablet.ok("verify")
    }

    @Test
    fun onlyOneOperationAtATime() {
        publish()
        tablet.write(config, "mío")
        val (cli, packages) = tablet.engine()
        var second: Tablet.Result? = null
        val io = RecordingIo {
            // La primera está esperando la respuesta.
            Thread {
                second = tablet.run("list", cli = cli)
                assertEquals(emptyList<String>(), packages.openShell())
            }.apply { start(); join() }
            "s"
        }
        val first = tablet.run("install", "demo", io = io, cli = cli)
        assertEquals(first.all, Exit.OK, first.code)
        assertEquals(second!!.all, Exit.ERROR, second!!.code)
        assertTrue("otra operación" in second!!.err)
    }

    @Test
    fun changesMadeWhileAskingUndoEverything() {
        publish()
        fun interfere(change: () -> Unit) {
            tablet.home.deleteRecursively()
            tablet.home.mkdirs()
            tablet.write(config, "mío\n")
            var expected = emptyMap<String, String>()
            val io = RecordingIo {
                change()
                expected = tablet.snapshot()
                "s"
            }
            tablet.fails(Exit.CONFLICT, "cambió mientras", "install", "demo", io = io)
            assertEquals(expected, tablet.snapshot())
            tablet.assertSettled()
            tablet.ok("list").also { assertTrue("No hay ningún paquete" in it.out) }
        }
        interfere { tablet.write(config, "otra vez mío\n") }
        interfere { tablet.file(config).delete() }
        interfere { tablet.write(script, "creado entretanto") }
        interfere {
            tablet.file(config).delete()
            tablet.link(config, File(tablet.outside, "x"))
        }
        interfere { tablet.link(".local/share", tablet.outside) }
        assertEquals(emptyList<String>(), tablet.outside.list()!!.toList())
    }

    @Test
    fun aLinkThatAppearsJustBeforeAStepStopsIt() {
        publish()
        var calls = 0
        tablet.checkpoint = {
            // Antes del primer paso, con el diario ya escrito.
            if (calls++ == 1) tablet.link(".config", tablet.outside)
        }
        tablet.fails(Exit.CONFLICT, "cambió mientras", "install", "demo")
        assertEquals(emptyList<String>(), tablet.outside.list()!!.toList())
        tablet.assertSettled()
    }
}
