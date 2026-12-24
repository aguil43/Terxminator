package dev.terxminator.aurx

private const val DELAY = 1_000_000_000L // ns: una descarga más corta no lo muestra
private const val INTERVAL = 250_000_000L

/** La línea de estado de la descarga de un paquete de [total] bytes; al cerrarlo se borra. */
internal class Progress(
    private val name: String,
    private val total: Long,
    private val io: AurxIo,
    private val nanos: () -> Long,
) : AutoCloseable {
    private var next = nanos() + DELAY
    private var shown = false

    fun update(received: Long) {
        if (!io.interactive) return
        val now = nanos()
        if (now < next) return
        next = now + INTERVAL
        shown = true
        io.status("Descargando $name: ${minOf(100, received * 100 / total)} % de ${formatSize(total)}")
    }

    override fun close() {
        if (shown) io.status("")
    }
}
