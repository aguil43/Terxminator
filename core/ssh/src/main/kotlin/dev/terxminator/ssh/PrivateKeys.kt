package dev.terxminator.ssh

import com.hierynomus.sshj.common.KeyDecryptionFailedException
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.password.PasswordFinder
import net.schmizz.sshj.userauth.password.Resource
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.IOException
import java.security.Security

/** Comprueba que la llave se puede leer con esa passphrase. Lanza [SshFailure.InvalidKey] con el motivo. */
fun checkPrivateKey(pem: String, passphrase: CharArray?) {
    installCryptoProvider()
    SSHClient().use { it.loadPrivateKey(pem, passphrase) }
}

internal fun SSHClient.loadPrivateKey(pem: String, passphrase: CharArray?): KeyProvider {
    fun invalid(cause: Throwable): Nothing = throw SshFailure.InvalidKey(explain(pem, passphrase, cause), cause)
    return try {
        loadKeys(pem, null, passphrase?.let(::passwordFinder)).also { it.private } // fuerza el descifrado
    } catch (e: IOException) {
        invalid(e)
    } catch (e: RuntimeException) {
        invalid(e)
    }
}

private fun explain(pem: String, passphrase: CharArray?, cause: Throwable): String {
    val text = pem.trimStart()
    val isPrivate = "PRIVATE KEY-----" in text || text.startsWith("PuTTY-User-Key-File-")
    val locked = "ENCRYPTED" in text || generateSequence(cause) { it.cause }.any { it is KeyDecryptionFailedException }
    return when {
        PUBLIC_KEY_PREFIXES.any(text::startsWith) ->
            "Es una llave pública. Elige la privada: el archivo con el mismo nombre, sin «.pub»"
        !isPrivate -> "El archivo no contiene una llave privada"
        locked && passphrase == null -> "La llave tiene passphrase: escríbela antes de importarla"
        locked -> "La passphrase de la llave no es correcta"
        else -> "No se pudo leer la llave privada: ${cause.message ?: cause.javaClass.simpleName}"
    }
}

/** Devuelve copias porque sshj borra el array que recibe y puede pedirlo más de una vez. */
internal fun passwordFinder(secret: CharArray) = object : PasswordFinder {
    override fun reqPassword(resource: Resource<*>?): CharArray = secret.copyOf()
    override fun shouldRetry(resource: Resource<*>?): Boolean = false
}

/** Android trae un proveedor «BC» recortado, sin los algoritmos que SSH necesita. */
@Synchronized
internal fun installCryptoProvider() {
    val name = BouncyCastleProvider.PROVIDER_NAME
    if (Security.getProvider(name) is BouncyCastleProvider) return
    Security.removeProvider(name)
    Security.addProvider(BouncyCastleProvider())
}

private val PUBLIC_KEY_PREFIXES = listOf("ssh-", "ecdsa-", "sk-", "-----BEGIN PUBLIC", "---- BEGIN SSH2 PUBLIC")
