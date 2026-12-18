package dev.terxminator.app

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** Últimos eventos del proceso, solo en memoria, para explicar cortes sin depender de adb. */
object Diagnostics {
    private const val MAX_EVENTS = 1000
    private val _events = MutableStateFlow<List<String>>(emptyList())
    val events: StateFlow<List<String>> = _events.asStateFlow()

    fun log(event: String) {
        val line = "${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} $event"
        _events.update { (it + line).takeLast(MAX_EVENTS) }
    }

    fun clear() {
        _events.value = emptyList()
    }

    /** Lo que el sistema permite a la app en este momento. */
    fun restrictions(context: Context): String {
        val power = context.getSystemService(PowerManager::class.java)
        val activity = context.getSystemService(ActivityManager::class.java)
        val process = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState)
        return "importancia=${process.importance} " +
            "sin ahorro de batería=${power.isIgnoringBatteryOptimizations(context.packageName)} " +
            "restringida en segundo plano=${activity.isBackgroundRestricted} " +
            "modo ahorro=${power.isPowerSaveMode}"
    }

    fun device() = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
}

/** Registra lo que pasa con una clase de red; [onAvailable] avisa además de que ha vuelto. */
class NetworkLogger(private val label: String, private val available: () -> Unit = {}) :
    ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) {
        Diagnostics.log("$label $network disponible")
        available()
    }

    override fun onLost(network: Network) = Diagnostics.log("$label $network perdida")

    override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
        Diagnostics.log("$label $network " + if (blocked) "BLOQUEADA por el sistema" else "permitida")
        if (!blocked) available()
    }
}
