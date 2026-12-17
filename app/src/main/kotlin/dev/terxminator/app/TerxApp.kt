package dev.terxminator.app

import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import dev.terxminator.data.DataStore
import dev.terxminator.session.SessionManager
import dev.terxminator.session.TerminalSession
import dev.terxminator.ssh.SshConnector
import dev.terxminator.ssh.SshProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Raíz de dependencias. Lo que vive aquí sobrevive a la recreación de la Activity. */
class TerxApp : Application() {
    val data by lazy { DataStore(this) }

    val sessions by lazy {
        SessionManager(
            connector = SshConnector(data.hostKeys),
            hostKeys = data.hostKeys,
            credentialsFor = data.profiles::credentialsFor,
            backendFactory = ::TermlibBackend,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        Diagnostics.log("Proceso iniciado")
        val connectivity = getSystemService(ConnectivityManager::class.java)
        // Redes físicas: con una VPN (Tailscale), la red predeterminada no cambia al volver el WiFi.
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build(),
            NetworkLogger("Red física") { sessions.onNetworkAvailable() },
        )
        connectivity.registerDefaultNetworkCallback(
            NetworkLogger("Red predeterminada") { sessions.onNetworkAvailable() },
        )
        registerActivityLifecycleCallbacks(visibility)
        scope.launch {
            sessions.sessions.collectLatest { list ->
                coroutineScope {
                    list.forEach { session ->
                        launch { session.state.collect { Diagnostics.log("Sesión ${session.id}: $it") } }
                    }
                }
            }
        }
    }

    private val visibility = object : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            Diagnostics.log("App visible: ${Diagnostics.restrictions(activity)}")
            sessions.onNetworkAvailable() // no esperar al siguiente reintento con el usuario delante
        }

        override fun onActivityStopped(activity: Activity) {
            Diagnostics.log("App en segundo plano: ${Diagnostics.restrictions(activity)}")
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    /** Abre la sesión y arranca el servicio que evita que el sistema mate el proceso. */
    fun openSession(profile: SshProfile): TerminalSession =
        sessions.open(profile).also { SessionService.start(this) }
}
