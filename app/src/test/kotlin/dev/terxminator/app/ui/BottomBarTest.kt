package dev.terxminator.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import org.connectbot.terminal.VTermKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class BottomBarTest {
    @get:Rule val compose = createComposeRule()

    /** Pares (modificadores, tecla) que recibiría libvterm. */
    private val sent = mutableListOf<Pair<Int, Int>>()

    private val modifiers = StickyModifiers()

    private var pastes = 0

    private fun showBar(actions: List<BarAction> = emptyList(), withField: Boolean = false) {
        val focus = FocusRequester()
        compose.setContent {
            Column {
                if (withField) {
                    OutlinedTextField(rememberTextFieldState(), Modifier.focusRequester(focus).testTag("campo"))
                }
                BottomBar(
                    onMenu = { },
                    onPaste = { pastes++ },
                    sendKey = { mask, key -> sent += mask to key },
                    modifiers = modifiers,
                    title = "sesión 1",
                    actions = actions,
                    onKeyboard = null,
                )
            }
        }
        if (withField) compose.runOnIdle { focus.requestFocus() }
    }

    @Test fun `las teclas llegan al terminal`() {
        showBar()
        listOf("Escape", "Tabulador", "Izquierda", "Abajo", "Arriba", "Derecha").forEach {
            compose.onNodeWithContentDescription(it).performClick()
        }
        assertEquals(
            listOf(VTermKey.ESCAPE, VTermKey.TAB, VTermKey.LEFT, VTermKey.DOWN, VTermKey.UP, VTermKey.RIGHT),
            sent.map { it.second },
        )
    }

    @Test fun `Ctrl de un toque vale para una sola tecla`() {
        showBar()
        compose.onNodeWithContentDescription("Ctrl").performClick()
        compose.onNodeWithContentDescription("Izquierda").performClick()
        compose.onNodeWithContentDescription("Izquierda").performClick()
        assertEquals(listOf(CTRL, 0), sent.map { it.first })
        assertEquals(StickyState.OFF, modifiers.ctrl)
    }

    @Test fun `una pulsacion larga fija Ctrl y otro toque lo quita`() {
        showBar()
        compose.onNodeWithContentDescription("Ctrl").performTouchInput { longClick() }
        assertEquals(StickyState.LOCKED, modifiers.ctrl)
        compose.onNodeWithText("Ctrl ●").assertExists()
        repeat(2) { compose.onNodeWithContentDescription("Arriba").performClick() }
        assertEquals(listOf(CTRL, CTRL), sent.map { it.first })
        compose.onNodeWithContentDescription("Ctrl").performClick()
        assertEquals(StickyState.OFF, modifiers.ctrl)
    }

    @Test fun `Esc va siempre sin modificadores`() {
        showBar()
        compose.onNodeWithContentDescription("Ctrl").performClick()
        compose.onNodeWithContentDescription("Alt").performClick()
        compose.onNodeWithContentDescription("Escape").performClick()
        assertEquals(listOf(0 to VTermKey.ESCAPE), sent)
    }

    @Test fun `las acciones sustituyen a las teclas y vuelven tras usarlas`() {
        var ran = false
        showBar(actions = listOf(BarAction("Archivos") { ran = true }))
        compose.onNodeWithContentDescription("Acciones de la ventana").performClick()
        compose.onNodeWithText("sesión 1").assertExists()
        compose.onNodeWithContentDescription("Escape").assertDoesNotExist()
        compose.onNodeWithContentDescription("Archivos").performClick()
        assertTrue(ran)
        compose.onNodeWithContentDescription("Escape").assertExists()
    }

    /** Si una tecla se quedara el foco, el terminal perdería su conexión con el teclado. */
    @Test fun `tocar la barra no quita el foco`() {
        showBar(actions = listOf(BarAction("Archivos") { }), withField = true)
        compose.onNodeWithTag("campo").assertIsFocused()
        listOf("Ctrl", "Escape", "Derecha", "Pegar", "Menú", "Acciones de la ventana", "Volver a las teclas").forEach {
            compose.onNodeWithContentDescription(it).performClick()
            compose.onNodeWithTag("campo").assertIsFocused()
        }
    }

    @Test fun `Pegar esta en la barra y se oculta con las acciones`() {
        showBar(actions = listOf(BarAction("Archivos") { }))
        compose.onNodeWithContentDescription("Pegar").performClick()
        assertEquals(1, pastes)
        compose.onNodeWithContentDescription("Acciones de la ventana").performClick()
        compose.onNodeWithContentDescription("Pegar").assertDoesNotExist()
    }

    private companion object {
        const val CTRL = 4
    }
}
