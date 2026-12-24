package dev.terxminator.aurx

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Lo que hay en una ruta, sin seguirla si es un enlace. */
internal sealed interface Node {
    object Absent : Node
    data class Regular(val sha256: String) : Node

    /** Carpeta, enlace u otra cosa. */
    object Other : Node
}

internal fun exists(path: Path) = Files.exists(path, NOFOLLOW_LINKS)

internal fun isFolder(path: Path) = Files.isDirectory(path, NOFOLLOW_LINKS)

internal fun nodeAt(path: Path): Node = when {
    !exists(path) -> Node.Absent
    Files.isRegularFile(path, NOFOLLOW_LINKS) -> Node.Regular(sha256(path))
    else -> Node.Other
}

internal fun sha256(path: Path): String {
    val digest = MessageDigest.getInstance("SHA-256")
    Files.newInputStream(path).use { input ->
        val buffer = ByteArray(65536)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Mueve sin copiar y sin reemplazar: falla si [to] existe. Android prohíbe los enlaces duros y Java no da un
 * renombrado que no reemplace, así que entre la comprobación y el renombrado quedan unos microsegundos.
 */
internal fun move(from: Path, to: Path) {
    Files.move(from, to)
}

internal fun isEmptyFolder(path: Path) = isFolder(path) && Files.newDirectoryStream(path).use { !it.iterator().hasNext() }

/** Borra un árbol sin seguir enlaces; no hace nada si no existe. */
internal fun deleteTree(root: File) {
    if (!exists(root.toPath())) return
    Files.walkFileTree(
        root.toPath(),
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes) = FileVisitResult.CONTINUE.also { Files.delete(file) }
            override fun postVisitDirectory(dir: Path, error: IOException?) = FileVisitResult.CONTINUE.also { Files.delete(dir) }
        },
    )
}

/** Que un renombrado sobreviva a un corte de luz. No todos los sistemas dejan hacerlo con una carpeta. */
internal fun syncFolder(folder: Path) {
    try {
        FileChannel.open(folder, StandardOpenOption.READ).use { it.force(true) }
    } catch (_: IOException) {
        // sin garantía, pero el cambio está hecho
    }
}

/** O queda el contenido anterior, o el nuevo entero. */
internal fun writeAtomically(file: File, content: String) {
    file.parentFile?.mkdirs()
    val temporary = File(file.path + ".tmp")
    temporary.outputStream().use {
        it.write(content.toByteArray())
        it.fd.sync()
    }
    Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
    file.parentFile?.let { syncFolder(it.toPath()) }
}
