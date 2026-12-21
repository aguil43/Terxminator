package dev.terxminator.app.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.terxminator.data.ImportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class BackupDialogsTest {
    @get:Rule val compose = createComposeRule()

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label, substring = true))

    @Test fun `exportar exige una contrasena larga y repetida`() {
        var exported: String? = null
        compose.setContent { ExportDialog(onExport = { exported = it.concatToString() }, onCancel = { }) }
        val export = compose.onNodeWithText("Exportar")
        export.assertIsNotEnabled()
        field("Contraseña (mínimo").performTextInput("corta")
        field("Repite").performTextInput("corta")
        export.assertIsNotEnabled()

        field("Contraseña (mínimo").performTextInput(" pero ahora larga")
        compose.onNodeWithText("No coinciden").assertExists()
        export.assertIsNotEnabled()
        field("Repite").performTextInput(" pero ahora larga")
        compose.onNodeWithText("No coinciden").assertDoesNotExist()
        export.assertIsEnabled().performClick()
        assertEquals("corta pero ahora larga", exported)
    }

    @Test fun `importar pide la contrasena y que hacer con lo que ya existe`() {
        var result: Pair<String, ImportMode>? = null
        compose.setContent { ImportDialog(onImport = { p, m -> result = p.concatToString() to m }, onCancel = { }) }
        compose.onNodeWithText("Importar").assertIsNotEnabled()
        field("Contraseña de la copia").performTextInput("secreta")
        compose.onNodeWithText("Conservar el de este dispositivo").performClick()
        compose.onNodeWithText("Importar").performClick()
        assertEquals("secreta" to ImportMode.SKIP, result)
    }

    @Test fun `el progreso solo se cierra con Cancelar`() {
        var cancelled = false
        compose.setContent { ProgressDialog("Exportando", 12_345_678, onCancel = { cancelled = true }) }
        compose.onNodeWithText("Exportando…").assertExists()
        compose.onNodeWithText("12,3 MB").assertExists()
        compose.onNodeWithText("Cancelar").performClick()
        assertTrue(cancelled)
    }
}
