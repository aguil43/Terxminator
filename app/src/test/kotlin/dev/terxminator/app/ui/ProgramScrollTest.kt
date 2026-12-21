package dev.terxminator.app.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class ProgramScrollTest {
    @get:Rule val compose = createComposeRule()

    private data class Step(val target: ScrollTarget, val up: Boolean, val col: Int, val row: Int)

    private val steps = mutableListOf<Step>()
    private var target = ScrollTarget.WHEEL

    /** Lo que vería termlib, que está debajo: arrastres y toques que le llegan. */
    private var innerDrag = 0f
    private var innerTaps = 0

    /** Un terminal de 40 filas y 80 columnas, con un hijo que hace de termlib. */
    private fun showTerminal() = compose.setContent {
        Box(
            Modifier
                .size(400.dp, 400.dp)
                .testTag("terminal")
                .programScroll(
                    target = { target },
                    grid = { IntSize(80, 40) },
                    onStep = { t, up, col, row -> steps += Step(t, up, col, row) },
                ),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectDragGestures { _, drag -> innerDrag += drag.y } }
                    .pointerInput(Unit) { detectTapGestures { innerTaps++ } },
            )
        }
    }

    private fun swipeVertical(fromFraction: Float, toFraction: Float, durationMillis: Long = 600) =
        compose.onNodeWithTag("terminal").performTouchInput {
            swipe(Offset(centerX, height * fromFraction), Offset(centerX, height * toFraction), durationMillis)
        }

    @Test fun `dedo hacia abajo envia rueda hacia arriba bajo el dedo`() {
        showTerminal()
        swipeVertical(0.2f, 0.8f) // 24 filas: 8 pasos de rueda de 3 filas
        assertTrue("pasos: ${steps.size}", steps.size in 7..8)
        assertTrue(steps.all { it.target == ScrollTarget.WHEEL && it.up })
        assertTrue(steps.all { it.col == 41 })
        assertEquals("termlib no lo ve", 0f, innerDrag)
    }

    @Test fun `dedo hacia arriba avanza`() {
        showTerminal()
        swipeVertical(0.8f, 0.2f)
        assertTrue(steps.isNotEmpty() && steps.none { it.up })
    }

    @Test fun `sin raton, flechas fila a fila`() {
        target = ScrollTarget.ARROWS
        showTerminal()
        swipeVertical(0.2f, 0.8f)
        assertTrue("pasos: ${steps.size}", steps.size in 22..24)
        assertTrue(steps.all { it.target == ScrollTarget.ARROWS && it.up })
    }

    @Test fun `con historial propio el gesto es de termlib`() {
        target = ScrollTarget.HISTORY
        showTerminal()
        swipeVertical(0.2f, 0.8f)
        assertTrue(steps.isEmpty())
        assertTrue("termlib desplaza su historial", innerDrag > 0f)
    }

    @Test fun `un toque sigue llegando a termlib`() {
        showTerminal()
        compose.onNodeWithTag("terminal").performTouchInput { click(center) }
        compose.waitForIdle()
        assertTrue(steps.isEmpty())
        assertEquals(1, innerTaps)
    }

    @Test fun `deslizar en horizontal no es nuestro`() {
        showTerminal()
        compose.onNodeWithTag("terminal").performTouchInput {
            swipe(Offset(width * 0.2f, centerY), Offset(width * 0.8f, centerY + 20f), 600)
        }
        assertTrue(steps.isEmpty())
    }

    @Test fun `tras una pulsacion larga el arrastre es una seleccion`() {
        showTerminal()
        compose.onNodeWithTag("terminal").performTouchInput {
            down(Offset(centerX, height * 0.2f))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveTo(Offset(centerX, height * 0.8f))
            up()
        }
        assertTrue(steps.isEmpty())
    }

    @Test fun `al soltar deprisa sigue por inercia`() {
        showTerminal()
        swipeVertical(0.4f, 0.6f, durationMillis = 60) // 8 filas: 2 pasos sin inercia
        compose.mainClock.advanceTimeBy(2_000)
        assertTrue("pasos: ${steps.size}", steps.size > 3)
        assertTrue(steps.all { it.up })
    }
}
