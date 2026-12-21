package dev.terxminator.app.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class FileDialogsTest {
    @get:Rule val compose = createComposeRule()

    private var confirmed: String? = null

    private fun showDialog(initial: String = "") = compose.setContent {
        NameDialog("Renombrar", "Aceptar", onDismiss = { }, onConfirm = { confirmed = it }, initial = initial)
    }

    private val field get() = compose.onNode(hasSetTextAction())

    @Test fun `al renombrar se respeta la extension`() {
        assertEquals(4, selectionEnd("foto.jpg", keepExtension = true))
        assertEquals(8, selectionEnd("foto.jpg", keepExtension = false))
        assertEquals("un archivo oculto no es una extensión", 7, selectionEnd(".bashrc", keepExtension = true))
    }

    @Test fun `avisa de los nombres imposibles`() {
        for (bad in listOf("a/b", ".", "..", "  ")) assertNotNull(bad, nameProblem(bad))
        for (good in listOf("", "a b", ".oculto", "ñ…")) assertNull(good, nameProblem(good))
    }

    @Test fun `el dialogo abre con el cursor en el nombre`() {
        showDialog()
        field.assertIsFocused()
    }

    @Test fun `no acepta nombres imposibles ni el mismo nombre`() {
        showDialog(initial = "notas.txt")
        compose.onNodeWithText("Aceptar").assertIsNotEnabled()
        field.performTextReplacement("a/b")
        compose.onNodeWithText("El nombre no puede llevar «/»").assertExists()
        compose.onNodeWithText("Aceptar").assertIsNotEnabled()
        field.performTextReplacement("notas.md")
        compose.onNodeWithText("Aceptar").assertIsEnabled().performClick()
        assertEquals("notas.md", confirmed)
    }

    @Test fun `Intro del teclado confirma solo si el nombre vale`() {
        showDialog()
        field.performTextInput("..")
        field.performImeAction()
        assertNull(confirmed)
        field.performTextReplacement("fotos")
        field.performImeAction()
        assertEquals("fotos", confirmed)
    }
}
