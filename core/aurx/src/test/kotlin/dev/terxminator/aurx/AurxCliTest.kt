package dev.terxminator.aurx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class AurxCliTest {
    @get:Rule val folder = TemporaryFolder()

    private val key = TestKey()
    private val repo by lazy { folder.newFolder("app") }
    private val serials by lazy { File(folder.root, "aurx/repos.json") }

    private fun cli(trusted: List<TrustedKey> = listOf(TrustedKey(key.line))): AurxCli {
        val engine = AurxEngine(trusted, SerialStore(serials), appVersion = 6)
        val packages = AurxPackages(
            engine, File(folder.root, "home"), File(folder.root, "aurx"), { File("/libaurx.so") }, emptySet(), emptyList(),
        )
        return AurxCli(engine, packages, repository = Repository("piloto", File(repo, "index.json").path))
    }

    private fun bundle(content: String = indexJson().toString()) = writeSigned(repo, key, content)

    private class Result(val code: Int, val out: String, val err: String)

    private fun run(vararg args: String, cli: AurxCli = cli(), directory: File = folder.root): Result {
        val io = RecordingIo()
        val code = cli.run(args.toList(), directory, io)
        return Result(code, io.out.toString(), io.err.toString())
    }

    private fun assertFails(code: Int, message: String, result: Result) {
        assertEquals(result.err, code, result.code)
        assertTrue(result.err, message in result.err)
    }

    @Test
    fun searchLooksInNamesAndSummariesIgnoringCase() {
        bundle(indexJson(1, packageJson(), packageJson("otro", "Un tema oscuro")).toString())
        assertEquals("mksh-utils 1.0.0-1  Notas y extracción\notro 1.0.0-1  Un tema oscuro\n", run("search").out)
        assertEquals("mksh-utils 1.0.0-1  Notas y extracción\n", run("search", "MKSH").out)
        assertEquals("otro 1.0.0-1  Un tema oscuro\n", run("search", "OSCURO").out)
        val nothing = run("search", "zzz")
        assertEquals(Exit.OK, nothing.code)
        assertEquals("No se encontró ningún paquete.\n", nothing.out)
    }

    @Test
    fun inspectShowsThePackage() {
        bundle()
        val result = run("inspect", "mksh-utils")
        assertEquals(Exit.OK, result.code)
        for (line in listOf(
            "Paquete: mksh-utils", "Versión: 1.0.0-1", "Licencia: MIT", "Web: https://example.org",
            "Descarga: 2,0 KB (instalado: 4,0 KB)", "  notas -> ~/.local/share/mksh-utils/notas.sh",
        )) {
            assertTrue(line, line in result.out.lines())
        }
        assertEquals("", result.err)
    }

    @Test
    fun inspectWarnsWhenTheAppIsTooOld() {
        bundle(indexJson(1, packageJson().put("min_app", 7), packageJson("nuevo").put("type", "binario")).toString())
        for (name in listOf("mksh-utils", "nuevo")) {
            val result = run("inspect", name)
            assertEquals(Exit.OK, result.code)
            assertTrue(result.err, "versión más nueva de Terxminator" in result.err)
        }
    }

    @Test
    fun usageErrorsExitWith2() {
        bundle()
        assertFails(Exit.USAGE, "falta la orden", run())
        assertFails(Exit.USAGE, "orden desconocida", run("borrar"))
        assertFails(Exit.USAGE, "opción desconocida", run("search", "--sin-firma"))
        assertFails(Exit.USAGE, "necesita el nombre", run("inspect"))
        assertFails(Exit.USAGE, "un solo texto", run("search", "a", "b"))
        assertFails(Exit.USAGE, "necesita una ruta", run("search", "--index"))
        for (url in listOf(
            "http://example.org/index.json", "ftp://example.org/index.json", "file:///index.json",
            "https://yo@example.org/index.json", "https://example.org/index.json?a=1", "https://example.org/index.json#a",
            "https://example.org/otro.json", "https:///index.json", "https://example.org/a b/index.json",
        )) {
            assertFails(Exit.USAGE, "https://…/index.json", run("search", "--index", url))
        }
        assertFails(Exit.USAGE, "rutas de la tablet", run("search", "--key", "https://example.org/aurx.pub"))
        assertFails(Exit.USAGE, "necesita el nombre", run("install"))
        assertFails(Exit.USAGE, "necesita el nombre", run("remove", "a", "b"))
        assertFails(Exit.USAGE, "no admite nada más", run("list", "x"))
        assertFails(Exit.USAGE, "un solo paquete", run("verify", "a", "b"))
        assertFails(Exit.USAGE, "solo vale con install", run("remove", "x", "--backup"))
        val help = run("--help")
        assertEquals(Exit.OK, help.code)
        assertTrue("inspect <paquete>" in help.out)
    }

    @Test
    fun missingThingsAreErrors() {
        assertFails(Exit.ERROR, "No existe el índice", run("search"))
        assertFails(Exit.ERROR, "No existe el índice", run("search", "--index", "no/index.json"))
        bundle()
        assertFails(Exit.ERROR, "No hay ningún paquete", run("inspect", "nada"))
        assertFails(Exit.ERROR, "No existe la llave", run("search", "--key", "no.pub"))
    }

    @Test
    fun anIndexWithoutAValidSignatureIsNeverRead() {
        val index = bundle()
        index.appendText(" ")
        assertFails(Exit.UNTRUSTED, "no es válida", run("search"))
        File(repo, "index.json.sig").delete()
        assertFails(Exit.UNTRUSTED, "Falta la firma", run("search"))
        assertFails(Exit.UNTRUSTED, "Falta la firma", run("search", "--index", index.path))
        // Ni siquiera se interpreta: con la firma mala no llega el error del JSON.
        index.writeText("esto no es JSON")
        File(repo, "index.json.sig").writeText(TestKey().sign(index.readBytes()))
        assertFails(Exit.UNTRUSTED, "no es de confianza", run("search"))
    }

    @Test
    fun keyAddsTrustOnlyForThatCommand() {
        bundle()
        File(folder.root, "prueba.pub").writeText(key.line)
        val none = cli(trusted = emptyList())
        assertFails(Exit.UNTRUSTED, "no es de confianza", run("search", cli = none))
        assertEquals(Exit.OK, run("--key", "prueba.pub", "search", cli = none).code)
        assertEquals(Exit.OK, run("search", "--key", "prueba.pub", cli = none).code)
        assertFails(Exit.UNTRUSTED, "no es de confianza", run("search", cli = none))
    }

    @Test
    fun indexIsRelativeToTheClientFolderAndLeavesNoSerial() {
        writeSigned(folder.newFolder("pruebas"), key, indexJson(9).toString())
        val result = run("search", "--index", "index.json", directory = File(folder.root, "pruebas"))
        assertEquals(result.err, Exit.OK, result.code)
        assertTrue(!serials.exists())
        bundle(indexJson(1).toString())
        assertEquals(Exit.OK, run("search").code)
        // Un serial menor que el visto vale con --index.
        writeSigned(File(folder.root, "viejo"), key, indexJson(1).toString())
        serials.writeText("""{"piloto":5}""")
        assertEquals(Exit.OK, run("search", "--index", "viejo/index.json").code)
    }

    @Test
    fun anOlderSerialIsRejected() {
        bundle(indexJson(5).toString())
        assertEquals(Exit.OK, run("search").code)
        assertEquals(Exit.OK, run("search").code)
        bundle(indexJson(4).toString())
        assertFails(Exit.UNTRUSTED, "Índice antiguo", run("search"))
        bundle(indexJson(6).toString())
        assertEquals(Exit.OK, run("search").code)
        assertEquals("""{"piloto":6}""", serials.readText())
        assertTrue(!File(serials.path + ".tmp").exists())
    }

    @Test
    fun theDefaultRepositoryMustHaveItsName() {
        val index = bundle(indexJson().put("repository", "otro").toString())
        assertFails(Exit.UNTRUSTED, "es de «otro», no de «piloto»", run("search"))
        assertTrue(!serials.exists())
        assertEquals(Exit.OK, run("search", "--index", index.path).code)
    }

    @Test
    fun aKeyForOneRepositoryCannotSignAnother() {
        val cli = cli(trusted = listOf(TrustedKey(key.line, "piloto")))
        bundle()
        assertEquals(Exit.OK, run("search", cli = cli).code)
        val index = bundle(indexJson().put("repository", "otro").toString())
        assertFails(Exit.UNTRUSTED, "no puede firmar", run("search", "--index", index.path, cli = cli))
        // Con --key lo decide quien la da.
        File(folder.root, "prueba.pub").writeText(key.line)
        assertEquals(Exit.OK, run("search", "--index", index.path, "--key", "prueba.pub", cli = cli).code)
    }

    @Test
    fun theRealRepositoryIsHttpsAndItsKeyIsOnlyForIt() {
        assertTrue(indexUrl(DEFAULT_REPOSITORY.url) != null)
        val keys = TRUSTED_KEYS.map { PublicKey.parse(it.line, it.repository) }
        assertEquals(listOf("bf0f65e5c71ac721"), keys.filter { it.repository == DEFAULT_REPOSITORY.name }.map { it.id })
    }

    @Test
    fun aDamagedSerialFileIsNotIgnored() {
        bundle()
        serials.parentFile!!.mkdirs()
        for (content in listOf("basura", """{"piloto":"5"}""")) {
            serials.writeText(content)
            assertFails(Exit.ERROR, "está dañado", run("search"))
            assertEquals(content, serials.readText())
        }
    }

    @Test
    fun filesHaveASizeLimit() {
        val index = bundle(indexJson().toString() + " ".repeat(MAX_INDEX))
        assertFails(Exit.ERROR, "demasiado grande", run("search"))
        assertFails(Exit.ERROR, "demasiado grande", run("search", "--index", index.path))
        bundle()
        File(repo, "index.json.sig").appendText("x".repeat(MAX_LINE_FILE))
        assertFails(Exit.ERROR, "demasiado grande", run("search"))
        bundle()
        File(folder.root, "grande.pub").writeText("x".repeat(MAX_LINE_FILE + 1))
        assertFails(Exit.ERROR, "demasiado grande", run("search", "--key", "grande.pub"))
    }
}
