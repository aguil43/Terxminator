package dev.terxminator.app.ui

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit

/**
 * Huawei congela la app a los pocos segundos de salir de ella y corta sus conexiones, aunque tenga un
 * servicio en primer plano y la exención de batería de Android. Solo lo evita este ajuste, que no se
 * puede consultar ni cambiar desde la app: se explica una vez.
 */
@Composable
fun HuaweiNotice() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("notices", Context.MODE_PRIVATE) }
    var visible by remember {
        val affected = Build.MANUFACTURER.uppercase() in setOf("HUAWEI", "HONOR")
        mutableStateOf(affected && !prefs.getBoolean(SEEN, false))
    }
    if (!visible) return

    fun dismiss() {
        prefs.edit { putBoolean(SEEN, true) }
        visible = false
    }
    AlertDialog(
        onDismissRequest = { }, // un toque accidental no debe descartarlo para siempre
        title = { Text("Mantener las sesiones en segundo plano") },
        text = {
            Text(
                "Este equipo corta las sesiones SSH al cambiar de app. Para evitarlo:\n\n" +
                    "1. Abre Ajustes > Batería > Inicio de aplicaciones.\n" +
                    "2. Desactiva la gestión automática de Terxminator.\n" +
                    "3. Activa las tres opciones, incluida «Ejecutar en segundo plano».",
            )
        },
        confirmButton = { TextButton(onClick = { dismiss(); openLaunchSettings(context) }) { Text("Abrir ajustes") } },
        dismissButton = { TextButton(onClick = ::dismiss) { Text("Ya está hecho") } },
    )
}

/** La pantalla de Huawei no es una API pública: si no existe o no se permite, se abren los ajustes. */
private fun openLaunchSettings(context: Context) {
    val screen = ComponentName(
        "com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
    )
    try {
        context.startActivity(Intent().setComponent(screen))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    } catch (_: SecurityException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

private const val SEEN = "huawei_background"
