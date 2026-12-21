package dev.terxminator.app.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import dev.terxminator.app.PendingPaste
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class PasteDialogTest {
    @get:Rule val compose = createComposeRule()

    private var result = ""

    private fun show(text: String, lines: Int) = compose.setContent {
        PasteDialog(PendingPaste(1, text, lines), onPaste = { result = "pegar" }, onCancel = { result = "cancelar" })
    }

    @Test fun `avisa de cuantas lineas y las muestra`() {
        show("cd /tmp\rrm viejo.log\r", 2)
        compose.onNodeWithText("¿Pegar 2 líneas?").assertExists()
        compose.onNode(hasText("cada línea se ejecutará", substring = true))
            .assertTextContains("cd /tmp\nrm viejo.log", substring = true)
        compose.onNodeWithText("Pegar").performClick()
        assertEquals("pegar", result)
    }

    @Test fun `muestra solo el principio de un texto largo`() {
        show((1..20).joinToString("\r") { "echo $it" }, 20)
        compose.onNode(hasText("echo 6", substring = true)).assertTextContains("…", substring = true)
        compose.onNode(hasText("echo 7", substring = true)).assertDoesNotExist()
        compose.onNodeWithText("Cancelar").performClick()
        assertEquals("cancelar", result)
    }
}
