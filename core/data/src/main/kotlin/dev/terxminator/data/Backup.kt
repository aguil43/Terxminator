package dev.terxminator.data

import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Qué hacer con un perfil o una clave de host que ya existe al importar. */
enum class ImportMode { REPLACE, SKIP }

class ExportReport(val profiles: Int, val keys: Int, val hosts: Int, val files: Int, val bytes: Long)

class ImportReport(
    val profilesAdded: Int,
    val profilesReplaced: Int,
    val profilesSkipped: Int,
    val keysAdded: Int,
    val hostsAdded: Int,
    val files: Int,
    val renamed: Int,
    val bytes: Long,
)

/**
 * Copia de seguridad: perfiles (con contraseñas), llaves (con passphrases), hosts conocidos y la
 * carpeta personal, en un único archivo cifrado con una contraseña ([BackupFile]). Por dentro es un
 * ZIP: «datos.json» y la carpeta personal bajo «home/».
 *
 * Los secretos guardados están cifrados con una clave del Keystore que se pierde al desinstalar; la
 * copia los lleva descifrados, y por eso solo existe cifrada con la contraseña del usuario.
 * [progress] recibe los bytes de archivos procesados y puede lanzar una excepción para cancelar.
 */
class BackupRepository internal constructor(private val db: TerxDatabase, private val cipher: SecretCipher) {

    suspend fun export(out: OutputStream, password: CharArray, home: File, progress: (Long) -> Unit = {}): ExportReport =
        export(out, password, home, progress, BackupFile.Scrypt())

    internal suspend fun export(
        out: OutputStream,
        password: CharArray,
        home: File,
        progress: (Long) -> Unit,
        scrypt: BackupFile.Scrypt,
    ): ExportReport = withContext(Dispatchers.IO) {
        val data = snapshot()
        ZipOutputStream(BackupFile.encrypt(out, password, scrypt)).use { zip ->
            zip.putNextEntry(ZipEntry(DATA))
            zip.write(data.toString().toByteArray())
            zip.closeEntry()
            val (files, bytes) = zipHome(zip, home, progress)
            ExportReport(
                profiles = data.getJSONArray("profiles").length(),
                keys = data.getJSONArray("keys").length(),
                hosts = data.getJSONArray("hosts").length(),
                files = files,
                bytes = bytes,
            )
        }
    }

    /**
     * Comprueba el archivo entero antes de cambiar nada: la carpeta personal se descomprime aparte y los
     * datos se aplican después, en una transacción. Los archivos de la carpeta nunca se sobrescriben: si
     * el nombre está ocupado se guardan como «nombre (1)».
     */
    suspend fun import(
        input: InputStream,
        password: CharArray,
        home: File,
        staging: File,
        mode: ImportMode,
        progress: (Long) -> Unit = {},
    ): ImportReport = withContext(Dispatchers.IO) {
        staging.deleteRecursively()
        try {
            var data: JSONObject? = null
            var files = 0
            var bytes = 0L
            val plain = BackupFile.decrypt(input, password)
            plain.use {
                val zip = ZipInputStream(plain)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    when {
                        entry.name == DATA -> data = JSONObject(zip.readBytes().decodeToString())
                        entry.name.startsWith(HOME) -> {
                            val target = stagedPath(staging, entry.name.removePrefix(HOME))
                            if (entry.isDirectory) {
                                Files.createDirectories(target)
                            } else {
                                Files.createDirectories(target.parent)
                                Files.newOutputStream(target).use { out ->
                                    bytes += copy(zip, out) { progress(bytes + it) }
                                }
                                files++
                            }
                        }
                    }
                }
                // El ZIP acaba antes que el cifrado: leerlo todo comprueba el último bloque.
                while (plain.read(ByteArray(BackupFile.CHUNK)) >= 0) Unit
            }
            val report = restoreData(data ?: throw IOException("La copia no contiene datos"), mode)
            val renamed = mergeInto(staging.toPath(), home.toPath())
            ImportReport(
                report.profilesAdded, report.profilesReplaced, report.profilesSkipped, report.keysAdded,
                report.hostsAdded, files, renamed, bytes,
            )
        } finally {
            staging.deleteRecursively()
        }
    }

    // --- Datos ---------------------------------------------------------------------------------

    private suspend fun snapshot(): JSONObject = db.withTransaction {
        val keys = db.keys().all()
        val keyIndex = keys.withIndex().associate { (index, key) -> key.id to index }
        JSONObject()
            .put("version", 1)
            .put("keys", JSONArray(keys.map { key ->
                JSONObject()
                    .put("label", key.label)
                    .put("pem", cipher.decrypt(key.encryptedPem).decodeToString())
                    .putOpt("passphrase", key.encryptedPassphrase?.let { cipher.decrypt(it).decodeToString() })
            }))
            .put("profiles", JSONArray(db.profiles().all().map { profile ->
                JSONObject()
                    .put("label", profile.label)
                    .put("host", profile.host)
                    .put("port", profile.port)
                    .put("username", profile.username)
                    .putOpt("key", profile.keyId?.let(keyIndex::get))
                    .putOpt("password", profile.encryptedPassword?.let { cipher.decrypt(it).decodeToString() })
                    .putOpt("startupCommand", profile.startupCommand)
            }))
            .put("hosts", JSONArray(db.knownHosts().all().map { host ->
                JSONObject()
                    .put("host", host.host)
                    .put("port", host.port)
                    .put("type", host.type)
                    .put("blob", host.blob)
                    .put("fingerprint", host.fingerprint)
            }))
    }

    private class Counts(
        val profilesAdded: Int,
        val profilesReplaced: Int,
        val profilesSkipped: Int,
        val keysAdded: Int,
        val hostsAdded: Int,
    )

    private suspend fun restoreData(data: JSONObject, mode: ImportMode): Counts = db.withTransaction {
        if (data.optInt("version") != 1) throw IOException("Copia de una versión más nueva de Terxminator")

        // Una llave que ya está (mismo contenido) no se duplica.
        val existing = db.keys().all().associateBy { cipher.decrypt(it.encryptedPem).decodeToString() }
        var keysAdded = 0
        val keyIds = data.getJSONArray("keys").objects().map { key ->
            val pem = key.getString("pem")
            existing[pem]?.id ?: db.keys().insert(
                KeyEntity(
                    id = 0,
                    label = key.getString("label"),
                    encryptedPem = cipher.encrypt(pem.toByteArray()),
                    encryptedPassphrase = key.optStringOrNull("passphrase")?.let { cipher.encrypt(it.toByteArray()) },
                ),
            ).also { keysAdded++ }
        }

        var added = 0
        var replaced = 0
        var skipped = 0
        val current = db.profiles().all()
        data.getJSONArray("profiles").objects().forEach { profile ->
            val label = profile.getString("label")
            val host = profile.getString("host")
            val port = profile.getInt("port")
            val username = profile.getString("username")
            val same = current.firstOrNull { it.label == label && it.host == host && it.port == port && it.username == username }
            if (same != null && mode == ImportMode.SKIP) {
                skipped++
                return@forEach
            }
            val keyId = if (profile.isNull("key")) null else keyIds.getOrNull(profile.getInt("key"))
                ?: throw IOException("La copia está dañada: un perfil usa una llave que no existe")
            db.profiles().upsert(
                ProfileEntity(
                    id = same?.id ?: 0,
                    label = label,
                    host = host,
                    port = port,
                    username = username,
                    keyId = keyId,
                    encryptedPassword = profile.optStringOrNull("password")?.let { cipher.encrypt(it.toByteArray()) },
                    startupCommand = profile.optStringOrNull("startupCommand"),
                ),
            )
            if (same != null) replaced++ else added++
        }

        var hostsAdded = 0
        data.getJSONArray("hosts").objects().forEach { host ->
            val entry = KnownHostEntity(
                host.getString("host"), host.getInt("port"), host.getString("type"),
                host.getString("blob"), host.getString("fingerprint"),
            )
            val known = db.knownHosts().find(entry.host, entry.port).firstOrNull { it.type == entry.type }
            if (known == null || (mode == ImportMode.REPLACE && known.blob != entry.blob)) {
                db.knownHosts().put(entry)
                if (known == null) hostsAdded++
            }
        }
        Counts(added, replaced, skipped, keysAdded, hostsAdded)
    }

    // --- Carpeta personal ----------------------------------------------------------------------

    /** Archivos normales y carpetas; los enlaces simbólicos no se siguen ni se copian. */
    private fun zipHome(zip: ZipOutputStream, home: File, progress: (Long) -> Unit): Pair<Int, Long> {
        if (!home.isDirectory) return 0 to 0L
        val root = home.toPath()
        var files = 0
        var bytes = 0L
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (dir != root) {
                    zip.putNextEntry(ZipEntry(HOME + root.relativize(dir).joinToString("/") + "/"))
                    zip.closeEntry()
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                zip.putNextEntry(ZipEntry(HOME + root.relativize(file).joinToString("/")).apply {
                    time = attrs.lastModifiedTime().toMillis()
                })
                Files.newInputStream(file).use { input -> bytes += copy(input, zip) { progress(bytes + it) } }
                zip.closeEntry()
                files++
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = throw exc
        })
        return files to bytes
    }

    /** Ruta dentro de [staging]; rechaza «..», rutas absolutas y nombres vacíos de un archivo manipulado. */
    private fun stagedPath(staging: File, relative: String): Path {
        val parts = relative.trimEnd('/').split('/')
        if (relative.isEmpty() || parts.any { it.isEmpty() || it == "." || it == ".." || '\u0000' in it || '\\' in it }) {
            throw IOException("La copia está dañada: ruta no válida «$relative»")
        }
        return parts.fold(staging.toPath()) { path, part -> path.resolve(part) }
    }

    /** Mueve lo descomprimido a la carpeta personal sin sobrescribir. Devuelve cuántos cambiaron de nombre. */
    private fun mergeInto(from: Path, into: Path): Int {
        if (!Files.isDirectory(from)) return 0
        Files.createDirectories(into)
        var renamed = 0
        Files.newDirectoryStream(from).use { children ->
            for (child in children.sortedBy { it.fileName.toString() }) {
                val name = child.fileName.toString()
                val target = into.resolve(name)
                val isDirectory = Files.isDirectory(child, NOFOLLOW_LINKS)
                if (isDirectory && Files.isDirectory(target, NOFOLLOW_LINKS)) {
                    renamed += mergeInto(child, target) // misma carpeta: se juntan
                    continue
                }
                if (!Files.exists(target, NOFOLLOW_LINKS)) {
                    Files.move(child, target)
                    continue
                }
                moveToFreeName(child, into, name, isDirectory)
                renamed++
            }
        }
        return renamed
    }

    private fun moveToFreeName(child: Path, into: Path, name: String, isDirectory: Boolean) {
        val dot = if (isDirectory) -1 else name.lastIndexOf('.')
        val (base, extension) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        for (number in 1..Int.MAX_VALUE) {
            try {
                Files.move(child, into.resolve("$base ($number)$extension"))
                return
            } catch (_: FileAlreadyExistsException) {
                continue
            }
        }
    }

    private companion object {
        const val DATA = "datos.json"
        const val HOME = "home/"
    }
}

/** Copia todo; [progress] recibe lo copiado hasta el momento. Devuelve el total. */
private fun copy(input: InputStream, output: OutputStream, progress: (Long) -> Unit): Long {
    val buffer = ByteArray(BackupFile.CHUNK)
    var total = 0L
    while (true) {
        val n = input.read(buffer)
        if (n < 0) return total
        output.write(buffer, 0, n)
        total += n
        progress(total)
    }
}

private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

private fun JSONObject.optStringOrNull(name: String): String? = if (isNull(name)) null else getString(name)
