package dev.terxminator.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.ComposeView
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import dev.terxminator.app.ui.AppScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    // Sin el permiso el servicio funciona igual; solo se oculta la notificación.
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val content = ComposeView(this).apply {
            setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface { AppScreen() } } }
        }
        setContentView(KeyRoot(this) { handleKey(it, "antes de SwiftKey") }.apply { addView(content) })
        lifecycleScope.launch {
            (application as TerxApp).sessions.sessions.first { it.isNotEmpty() }
            askToRunInBackground()
        }
    }

    private val model: AppViewModel by viewModels()

    /** Teclas cuya pulsación fue un atajo: al soltarlas tampoco deben llegar al terminal. */
    private val shortcutKeys = mutableSetOf<Int>()

    /** Respaldo de [KeyRoot], que no recibe nada si ningún elemento de la pantalla tiene el foco. */
    override fun dispatchKeyEvent(event: KeyEvent) = handleKey(event, "app") || super.dispatchKeyEvent(event)

    /** true si la tecla es de un atajo y no debe seguir hacia el terminal. */
    private fun handleKey(event: KeyEvent, stage: String): Boolean {
        logKey(event, stage)
        if (event.action == KeyEvent.ACTION_UP) return shortcutKeys.remove(event.keyCode)
        val shortcut = Shortcut.of(event)
        if (shortcut == null || event.action != KeyEvent.ACTION_DOWN) return false
        shortcutKeys += event.keyCode
        if (event.repeatCount == 0) run(shortcut)
        return true
    }

    /**
     * Para saber qué combinaciones entrega el sistema, y con qué códigos. Solo modificadores,
     * combinaciones y teclas especiales: lo que se escribe no se registra.
     */
    private fun logKey(event: KeyEvent, stage: String) {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0 || event.isSystemVolume()) return
        val typed = event.unicodeChar != 0 && !event.isCtrlPressed && !event.isMetaPressed
        if (typed && !KeyEvent.isModifierKey(event.keyCode)) return
        Diagnostics.log(
            "Tecla ($stage) ${KeyEvent.keyCodeToString(event.keyCode)} código=${event.scanCode} " +
                "meta=0x${event.metaState.toString(16)} atajo=${Shortcut.of(event) ?: "ninguno"} [${event.device?.name}]",
        )
    }

    private fun KeyEvent.isSystemVolume() =
        keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN

    private fun run(shortcut: Shortcut) = when (shortcut) {
        Shortcut.NEW_TERMINAL -> model.openDefaultTerminal()
        Shortcut.NEXT_ARRANGEMENT -> {
            arrangementToast?.cancel()
            arrangementToast = Toast.makeText(this, model.workspace.nextArrangement(), Toast.LENGTH_SHORT).also { it.show() }
        }
        Shortcut.NEXT_WINDOW -> model.workspace.focusNeighbor(1)
        Shortcut.PREVIOUS_WINDOW -> model.workspace.focusNeighbor(-1)
    }

    private var arrangementToast: Toast? = null

    /** Algunos fabricantes cortan la red en segundo plano aunque haya un servicio en primer plano. */
    @SuppressLint("BatteryLife") // mantener la sesión SSH abierta es la función principal de la app
    private fun askToRunInBackground() {
        if (asked || getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) return
        asked = true
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:$packageName".toUri()))
        } catch (e: ActivityNotFoundException) {
            Diagnostics.log("No se pudo pedir la exención de batería: ${e.message}")
        }
    }

    private companion object {
        /** Una vez por proceso, para no insistir al girar la tablet. */
        var asked = false
    }
}
