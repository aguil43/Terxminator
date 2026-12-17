package dev.terxminator.app

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dev.terxminator.data.DataStore
import dev.terxminator.session.SessionManager
import dev.terxminator.session.TerminalSession
import dev.terxminator.ssh.SshConnector
import dev.terxminator.ssh.SshProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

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

    override fun onCreate() {
        super.onCreate()
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
            // Redes físicas: con una VPN (Tailscale), la red predeterminada no cambia al volver el WiFi.
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build(),
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = sessions.onNetworkAvailable()
            },
        )
    }

    /** Abre la sesión y arranca el servicio que evita que el sistema mate el proceso. */
    fun openSession(profile: SshProfile): TerminalSession =
        sessions.open(profile).also { SessionService.start(this) }
}
