package dev.terxminator.ssh

import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64

internal fun PublicKey.toHostKey(host: String, port: Int): HostKey {
    val blob = Buffer.PlainBuffer().putPublicKey(this).compactData
    val digest = MessageDigest.getInstance("SHA-256").digest(blob)
    return HostKey(
        host = host,
        port = port,
        type = KeyType.fromKey(this).toString(),
        blob = Base64.getEncoder().encodeToString(blob),
        fingerprint = "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest),
    )
}

/**
 * Compara con las claves conocidas y rechaza todo lo demás dejando el motivo en [rejection].
 * No pregunta al usuario aquí: bloquear el intercambio de claves esperando a una persona haría
 * vencer su timeout. La UI muestra la huella, guarda la clave si se acepta, y se reconecta.
 */
internal class KnownHostsVerifier(
    private val host: String,
    private val port: Int,
    private val known: List<HostKey>,
) : HostKeyVerifier {
    @Volatile var rejection: SshFailure? = null
        private set

    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
        val offered = key.toHostKey(host, this.port)
        if (known.any { it.blob == offered.blob }) return true
        rejection =
            if (known.isEmpty()) SshFailure.HostKeyUnknown(offered) else SshFailure.HostKeyChanged(offered)
        return false
    }

    /** Hace que se negocie el tipo de clave ya guardado, para no dar falsas alarmas de cambio. */
    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> =
        known.flatMap {
            if (it.type == "ssh-rsa") listOf("rsa-sha2-512", "rsa-sha2-256", "ssh-rsa") else listOf(it.type)
        }
}
