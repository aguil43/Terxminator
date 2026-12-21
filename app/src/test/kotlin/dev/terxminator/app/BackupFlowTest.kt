package dev.terxminator.app

import android.net.Uri
import org.robolectric.RuntimeEnvironment
import dev.terxminator.data.ImportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Exportar e importar desde el ViewModel, con la app real. Sin perfiles: sus secretos necesitan el
 * Android Keystore, que Robolectric no tiene (los cubre BackupTest en core/data).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class BackupFlowTest {
    private val app = RuntimeEnvironment.getApplication() as TerxApp
    private val model = AppViewModel(app)
    private val home = homeDirectory(app).apply { mkdirs() }
    private val file = File(app.cacheDir, "copia.terxbackup")

    private fun waitForBackup() {
        val deadline = System.currentTimeMillis() + 30_000
        while (model.backup != null && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        assertNull("terminó", model.backup)
    }

    @Test fun `exportar, perderlo todo e importar`() {
        File(home, "notas.txt").writeText("hola")
        File(home, "src").mkdir()
        File(home, "src/main.c").writeText("int main() {}")

        model.exportTo(Uri.fromFile(file))
        assertTrue(model.backup is BackupStep.AskExport)
        model.startExport(Uri.fromFile(file), "contraseña larga".toCharArray())
        waitForBackup()
        assertTrue(model.message.value!!, model.message.value!!.startsWith("Copia guardada"))
        assertTrue(file.length() > 0)
        model.dismissMessage()

        home.deleteRecursively()
        model.importFrom(Uri.fromFile(file))
        model.startImport(Uri.fromFile(file), "contraseña larga".toCharArray(), ImportMode.REPLACE)
        waitForBackup()
        assertTrue(model.message.value!!, model.message.value!!.startsWith("Importado"))
        assertEquals("hola", File(home, "notas.txt").readText())
        assertEquals("int main() {}", File(home, "src/main.c").readText())
        assertFalse(File(app.filesDir, "restaurando").exists())
    }

    @Test fun `contrasena equivocada avisa y no toca nada`() {
        File(home, "notas.txt").writeText("hola")
        model.startExport(Uri.fromFile(file), "contraseña larga".toCharArray())
        waitForBackup()
        File(home, "notas.txt").writeText("cambiada")

        model.startImport(Uri.fromFile(file), "otra contraseña".toCharArray(), ImportMode.REPLACE)
        waitForBackup()
        assertEquals("Contraseña incorrecta o archivo dañado", model.message.value)
        assertEquals("cambiada", File(home, "notas.txt").readText())
        assertEquals(listOf("notas.txt"), home.list()!!.toList())
    }

    /** Que el archivo vacío se borre solo se puede ver en la tablet: aquí no hay proveedor de documentos. */
    @Test fun `cancelar la contrasena cierra el paso`() {
        model.exportTo(Uri.fromFile(file))
        model.cancelBackupStep()
        assertNull(model.backup)
    }
}
