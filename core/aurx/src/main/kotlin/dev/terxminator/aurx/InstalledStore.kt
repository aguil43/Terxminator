package dev.terxminator.aurx

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.Locale

/** De dónde salió un archivo instalado, que decide qué hacer con él al desinstalar. */
internal enum class Origin {
    CREATED,

    /** Había uno del usuario, que está respaldado. */
    REPLACED,

    /** Ya estaba, idéntico: es del usuario. */
    EXISTING,
}

/** [path] y [backup] son relativas a `~`. */
internal data class FileRecord(
    val path: String,
    val sha256: String,
    val size: Long,
    val origin: Origin,
    val backup: String? = null,
)

internal data class InstalledPackage(
    val name: String,
    val version: String,
    val revision: Long,
    val type: String,
    val license: String,
    val repository: String,
    val archiveSha256: String,
    val installedAt: String,
    val files: List<FileRecord>,
    /** Las carpetas que creó aurx. */
    val directories: List<String>,
    val commands: Map<String, String>,
)

/** [transaction] es el id de la última transacción confirmada. */
internal data class Installed(val transaction: String?, val packages: List<InstalledPackage>) {
    fun find(name: String) = packages.find { it.name == name }
}

internal const val STATE_IN_HOME = ".local/state/aurx"
internal const val BACKUPS = "$STATE_IN_HOME/backups"

/** El registro de lo instalado, en [file] (installed.json). Dañado, no se toca. */
internal class InstalledStore(private val file: File) {
    fun read(): Installed {
        if (!file.exists()) return Installed(null, emptyList())
        return readStrict(file) { root ->
            val packages = root.objects("packages").map(::parsePackage)
            if (packages.distinctBy { it.name }.size != packages.size) root.wrong("packages")
            Installed(if (root.has("transaction")) root.text("transaction", 64) else null, packages)
        }
    }

    fun write(installed: Installed) {
        val root = JSONObject().put("schema", 1).put("packages", JSONArray(installed.packages.map(::toJson)))
        installed.transaction?.let { root.put("transaction", it) }
        writeAtomically(file, root.toString(2))
    }

    private fun parsePackage(fields: Fields): InstalledPackage {
        val files = fields.objects("files").map { entry ->
            val origin = Origin.entries.find { it.name.lowercase(Locale.ROOT) == entry.text("origin", 16) }
                ?: entry.wrong("origin")
            val backup = if (entry.has("backup")) entry.path("backup") else null
            if ((origin == Origin.REPLACED) != (backup != null) || backup?.startsWith("$BACKUPS/") == false) {
                entry.wrong("backup")
            }
            FileRecord(entry.path("path"), entry.sha("sha256"), entry.number("size", min = 0), origin, backup)
        }
        val directories = fields.required("directories") as? JSONArray ?: fields.wrong("directories")
        val commands = fields.child("commands")
        return InstalledPackage(
            fields.name("name"), fields.text("version", 64), fields.number("revision"), fields.text("type", 32),
            fields.text("license", 256), fields.name("repository"), fields.sha("archive_sha256"),
            fields.text("installed_at", 40), files,
            (0 until directories.length()).map {
                (directories.opt(it) as? String)?.takeIf(Rules::isRelativePath) ?: fields.wrong("directories")
            },
            commands.keys().associateWith {
                if (!Rules.isName(it)) fields.wrong("commands")
                commands.path(it)
            },
        )
    }

    private fun toJson(entry: InstalledPackage) = JSONObject()
        .put("name", entry.name).put("version", entry.version).put("revision", entry.revision)
        .put("type", entry.type).put("license", entry.license).put("repository", entry.repository)
        .put("archive_sha256", entry.archiveSha256).put("installed_at", entry.installedAt)
        .put(
            "files",
            JSONArray(
                entry.files.map {
                    JSONObject().put("path", it.path).put("sha256", it.sha256).put("size", it.size)
                        .put("origin", it.origin.name.lowercase(Locale.ROOT)).putOpt("backup", it.backup)
                },
            ),
        )
        .put("directories", JSONArray(entry.directories))
        .put("commands", JSONObject(entry.commands))
}

/** Lee uno de los archivos de estado de aurx con las mismas exigencias que un índice. */
internal fun <T> readStrict(file: File, parse: (Fields) -> T): T {
    fun damaged(): Nothing = throw AurxException(Exit.ERROR, "${file.path} está dañado; no se ha cambiado nada")
    val root = try {
        JSONTokener(file.readText()).nextValue() as? JSONObject ?: damaged()
    } catch (_: JSONException) {
        damaged()
    }
    val fields = Fields(root, "") { damaged() }
    if (fields.number("schema") != 1L) damaged()
    return parse(fields)
}

internal fun Fields.objects(key: String): List<Fields> {
    val list = required(key) as? JSONArray ?: wrong(key)
    return (0 until list.length()).map { item(list.opt(it) as? JSONObject ?: wrong(key), "$key[$it].") }
}

/** Con más margen que en un paquete: un respaldo antepone su carpeta a la ruta. */
internal fun Fields.path(key: String) = text(key, 1024).also { if (!Rules.isRelativePath(it, 1024)) wrong(key) }

internal fun Fields.sha(key: String) = text(key, 64).also { if (!Rules.isSha256(it)) wrong(key) }
