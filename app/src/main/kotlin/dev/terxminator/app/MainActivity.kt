package dev.terxminator.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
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
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Surface { AppScreen() } }
        }
        lifecycleScope.launch {
            (application as TerxApp).sessions.sessions.first { it.isNotEmpty() }
            askToRunInBackground()
        }
    }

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
