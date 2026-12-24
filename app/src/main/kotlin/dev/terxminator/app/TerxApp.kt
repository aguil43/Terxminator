package dev.terxminator.app

import java.io.File
import java.io.IOException
import android.app.Activity
import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.system.ErrnoException
import dev.terxminator.aurx.AurxCli
import dev.terxminator.aurx.AurxEngine
import dev.terxminator.aurx.AurxException
import dev.terxminator.aurx.AurxPackages
import dev.terxminator.aurx.BundledSource
import dev.terxminator.aurx.SerialStore
import dev.terxminator.aurx.TRUSTED_KEYS
import dev.terxminator.data.DataStore
import dev.terxminator.pty.NativePty
import dev.terxminator.session.SessionManager
import dev.terxminator.session.SessionState
import dev.terxminator.session.TerminalSession
import dev.terxminator.session.TransportFactory
import dev.terxminator.session.local.HomeFiles
import dev.terxminator.session.local.LocalTransport
import dev.terxminator.session.local.PtyLauncher
import dev.terxminator.session.ssh.SshTransport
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

    val sessions: SessionManager by lazy {
        SessionManager(
            backendFactory = { onInput, onResize -> TermlibBackend(onInput, onResize, terminalRequests::handle) },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    private val terminalRequests by lazy { TerminalRequests(this) { sessions.sessions.value } }

    /** Siguen aunque se cierre la pantalla; se cancelan al cerrar su sesión. */
    val transfers by lazy { TransferManager(CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    /** La disposición de las ventanas; sobrevive al giro igual que las sesiones. */
    val workspace = Workspace()

    private val connector by lazy { SshConnector(data.hostKeys) }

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
            var open = emptySet<Long>()
            sessions.sessions.collect { list ->
                val now = list.mapTo(HashSet()) { it.id }
                (open - now).forEach {
                    transfers.cancelSession(it)
                    workspace.closeSession(it)
                }
                open = now
            }
        }
        scope.launch {
            sessions.sessions.collectLatest { list ->
                coroutineScope {
                    list.forEach { session ->
                        launch {
                            session.state.collect {
                                Diagnostics.log("Sesión ${session.id}: $it")
                                // Terminó la shell (exit): fuera la sesión y, con ella, sus ventanas. Un
                                // fallo de conexión no la cierra, para poder leerlo y reintentar.
                                if (it is SessionState.Ended) sessions.close(session.id)
                            }
                        }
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

    fun openSession(profile: SshProfile): TerminalSession =
        open(SshTransport.factory(connector, profile, data.hostKeys) { data.profiles.credentialsFor(profile) })

    /** Una shell de la tablet, en su carpeta personal. */
    fun openLocalSession(): TerminalSession {
        // filesDir es /data/user/0/…, un enlace; la shell ve la ruta real (/data/data/…) y el prompt
        // solo pone ~ si HOME es esa misma.
        val home = homeDirectory(this).apply { mkdirs() }.let { runCatching { it.canonicalFile }.getOrDefault(it) }
        val paths = LocalPaths(
            home = home,
            tmp = cacheDir,
            cache = cacheDir,
            rc = writeShellRc(File(filesDir, "etc/mkshrc")),
            bin = localBin(home),
            runtime = nvimRuntime.dir,
            aurx = aurxDirectory,
        )
        // start() corre fuera del hilo principal: ahí se prepara lo que la shell necesita.
        val launcher = PtyLauncher { command, size ->
            prepareLocalTools(paths)
            NativePty.start(command, size)
        }
        return open(LocalTransport.factory(launcher, localShell(paths, System.getenv()), HomeFiles(home)))
    }

    /**
     * Extrae el runtime de Neovim en segundo plano si hace falta. La primera vez tras instalar o actualizar
     * tarda unos segundos: que no los espere la primera shell. Lo llama la pantalla al abrirse.
     */
    fun prepareNvimRuntime() {
        scope.launch(Dispatchers.IO) {
            try {
                nvimRuntime.install()
            } catch (e: IOException) {
                Diagnostics.log("No se pudo extraer el runtime de Neovim: ${e.message}")
            }
        }
    }

    private val nvimRuntime by lazy {
        NvimRuntime(File(filesDir, "nvim"), assets.open("nvim/runtime.version").reader().use { it.readText().trim() }) {
            assets.open("nvim/runtime.zip")
        }
    }

    /** La ruta real, como la de HOME. */
    private val aurxDirectory by lazy { File(filesDir, "aurx").let { runCatching { it.canonicalFile }.getOrDefault(it) } }

    private val aurxEngine by lazy {
        AurxEngine(
            bundled = BundledSource { assets.open("aurx/$it") },
            trustedKeys = TRUSTED_KEYS,
            serials = SerialStore(File(aurxDirectory, "repos.json")),
            appVersion = packageManager.getPackageInfo(packageName, 0).longVersionCode,
        )
    }

    private val aurxPackages by lazy {
        AurxPackages(
            engine = aurxEngine,
            // La misma ruta real que HOME.
            home = homeDirectory(this).let { runCatching { it.canonicalFile }.getOrDefault(it) },
            state = aurxDirectory,
            client = { File(applicationInfo.nativeLibraryDir, "libaurx.so") },
            reservedCommands = LOCAL_TOOLS.keys,
            systemPath = (System.getenv("PATH") ?: "/system/bin:/system/xbin").split(':').map(::File),
        )
    }

    private val aurxServer by lazy {
        val cli = AurxCli(aurxEngine, aurxPackages)
        AurxServer(aurxDirectory) { request, io -> cli.run(request.args, File(request.directory), io) }
    }

    /**
     * Enlaces de los programas y de los comandos de paquetes, servidor de `aurx` y runtime de Neovim, con sus
     * parsers. Si algo falla, la shell arranca igual: solo `aurx` no respondería o Neovim quedaría sin ayuda
     * ni sintaxis.
     */
    private fun prepareLocalTools(paths: LocalPaths) {
        val libDir = File(applicationInfo.nativeLibraryDir)
        linkTools(libDir, paths.bin)
        try {
            aurxPackages.openShell().forEach { Diagnostics.log("aurx: $it") }
        } catch (e: IOException) {
            Diagnostics.log("aurx: ${e.message}")
        } catch (e: AurxException) {
            Diagnostics.log("aurx: ${e.message}")
        }
        try {
            aurxServer.start()
        } catch (e: IOException) {
            Diagnostics.log("No se pudo iniciar aurx: ${e.message}")
        } catch (e: ErrnoException) {
            Diagnostics.log("No se pudo iniciar aurx: ${e.message}")
        }
        try {
            linkParsers(libDir, nvimRuntime.install())
        } catch (e: IOException) {
            Diagnostics.log("No se pudo preparar el runtime de Neovim: ${e.message}")
        }
    }

    /** Abre la sesión y arranca el servicio que evita que el sistema mate el proceso. */
    private fun open(transport: TransportFactory): TerminalSession {
        return sessions.open(transport).also {
            workspace.open(WindowContent.Terminal(it.id))
            SessionService.start(this)
        }
    }
}
