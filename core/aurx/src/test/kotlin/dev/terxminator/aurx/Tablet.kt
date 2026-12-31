package dev.terxminator.aurx

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.time.LocalDateTime

/** La muerte del proceso: no es una Exception, así que nada la atrapa ni limpia al salir. */
class ProcessDeath : Error()

/** Una tablet de mentira en [root]: su ~, el estado de aurx y un índice firmado con sus paquetes. */
class Tablet(val root: File) {
    val home = File(root, "home").apply { mkdirs() }
    val state = File(root, "aurx")
    val outside = File(root, "databases").apply { mkdirs() }
    val system = File(root, "system").apply { mkdirs() }
    val repo = File(root, "repo").apply { mkdirs() }
    private val key = TestKey()
    private val published = LinkedHashMap<String, JSONObject>()
    var client = File(root, "lib/libaurx.so")

    /** Se llama antes de cada cambio en disco. */
    var checkpoint: () -> Unit = {}

    /** El reloj del progreso de las descargas. */
    var nanos: () -> Long = System::nanoTime

    /** Deja [name] en el índice con esos archivos (ruta en ~ → contenido). */
    fun publish(
        name: String = "demo",
        files: Map<String, String>,
        version: String = "1.0.0",
        commands: Map<String, String> = emptyMap(),
        type: String = HOME_OVERLAY,
    ) {
        val bytes = zip(files.map { ZipItem("home/${it.key}", it.value.toByteArray()) })
        val path = "packages/$name-$version.zip"
        File(repo, path).apply { parentFile!!.mkdirs() }.writeBytes(bytes)
        val archive = JSONObject().put("path", path).put("size", bytes.size)
            .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
            .put("installed_size", files.values.sumOf { it.toByteArray().size })
        published[name] = packageJson(name).put("version", version).put("type", type).put("archive", archive)
            .put("commands", JSONObject(commands))
        writeSigned(repo, key, indexJson(1, *published.values.toTypedArray()).toString())
    }

    /** Un motor nuevo, como el de un proceso recién arrancado. */
    fun engine(https: Https = Https(), url: String? = null): Pair<AurxCli, AurxPackages> {
        val engine = AurxEngine(
            listOf(TrustedKey(key.line)), SerialStore(File(state, "repos.json")), 6,
        )
        val packages = AurxPackages(
            engine, home, state, { client }, setOf("aurx", "nvim"), listOf(system),
            clock = { LocalDateTime.of(2026, 12, 22, 10, 30, 0) }, checkpoint = { checkpoint() }, nanos = { nanos() },
        )
        return AurxCli(engine, packages, https, Repository("piloto", url ?: File(repo, "index.json").path)) to packages
    }

    private val running by lazy { engine().first }

    fun run(vararg args: String, io: RecordingIo = RecordingIo(), cli: AurxCli = running): Result {
        val code = cli.run(args.toList(), root, io)
        return Result(code, io.out.toString(), io.err.toString())
    }

    class Result(val code: Int, val out: String, val err: String) {
        val all get() = out + err
    }

    fun ok(vararg args: String, io: RecordingIo = RecordingIo()) =
        run(*args, io = io).also { assertEquals(it.all, Exit.OK, it.code) }

    fun fails(code: Int, message: String, vararg args: String, io: RecordingIo = RecordingIo()) =
        run(*args, io = io).also {
            assertEquals(it.all, code, it.code)
            assertTrue(it.all, message in it.all)
        }

    fun file(path: String) = File(home, path)

    fun write(path: String, text: String) = file(path).apply { parentFile!!.mkdirs() }.writeText(text)

    fun read(path: String) = file(path).readText()

    fun exists(path: String) = Files.exists(file(path).toPath(), LinkOption.NOFOLLOW_LINKS)

    fun link(path: String, target: File) {
        file(path).parentFile!!.mkdirs()
        Files.createSymbolicLink(file(path).toPath(), target.toPath())
    }

    /** Todo lo que hay en ~, sin seguir enlaces. */
    fun snapshot(): Map<String, String> {
        val found = sortedMapOf<String, String>()
        val base = home.toPath()
        Files.walkFileTree(
            base,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir != base) found[base.relativize(dir).toString()] = "carpeta"
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    found[base.relativize(file).toString()] = if (attrs.isSymbolicLink) {
                        "enlace ${Files.readSymbolicLink(file)}"
                    } else {
                        "archivo ${file.toFile().readText()}"
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return found
    }

    /** Sin diario ni restos. */
    fun assertSettled() {
        assertTrue("queda el diario", !File(state, "transaction.json").exists())
        assertTrue("queda staging", File(state, "staging").list().isNullOrEmpty())
    }
}
