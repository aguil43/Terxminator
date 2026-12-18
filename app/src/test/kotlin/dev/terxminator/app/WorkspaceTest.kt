package dev.terxminator.app

import dev.terxminator.app.WindowContent.Files
import dev.terxminator.app.WindowContent.Terminal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkspaceTest {
    private val workspace = Workspace()
    private val layout get() = workspace.layout.value
    private val order get() = layout.windows.map { it.content.sessionId }
    private fun id(session: Long) = layout.windows.first { it.content == Terminal(session) }.id
    private fun open(vararg sessions: Long) = sessions.forEach { workspace.open(Terminal(it)) }
    private fun frames(sideBySide: Boolean = true) =
        layout.tiles(sideBySide).associate { it.window.content.sessionId to it.frame }

    @Test fun `una sola ventana ocupa todo`() {
        open(1)
        assertEquals(mapOf(1L to FractionRect.FULL), frames())
    }

    @Test fun `la principal va a la izquierda y el resto se reparte la pila`() {
        open(1, 2, 3)
        assertEquals(
            mapOf(
                1L to FractionRect(0f, 0f, 0.5f, 1f),
                2L to FractionRect(0.5f, 0f, 0.5f, 0.5f),
                3L to FractionRect(0.5f, 0.5f, 0.5f, 0.5f),
            ),
            frames(),
        )
    }

    @Test fun `en vertical la principal va arriba y la pila debajo`() {
        open(1, 2, 3)
        assertEquals(FractionRect(0f, 0f, 1f, 0.5f), frames(sideBySide = false)[1])
        assertEquals(FractionRect(0.5f, 0.5f, 0.5f, 0.5f), frames(sideBySide = false)[3])
    }

    @Test fun `una ventana nueva entra tras la enfocada y enfocar no cambia el orden`() {
        open(1, 2)
        workspace.focus(id(1))
        assertEquals(listOf(1L, 2L), order)
        open(3)
        assertEquals(listOf(1L, 3L, 2L), order)
        assertEquals(Terminal(3), layout.focused?.content)
        open(2) // ya abierta
        assertEquals(listOf(1L, 3L, 2L), order)
        assertEquals(Terminal(2), layout.focused?.content)
    }

    @Test fun `minimizar cede el espacio y restaurar devuelve a su sitio`() {
        open(1, 2, 3)
        workspace.minimize(id(1))
        assertEquals(setOf(2L, 3L), frames().keys)
        assertEquals(0f, frames().getValue(2).x, 0f)
        workspace.focus(id(1))
        assertEquals(listOf(1L, 2L, 3L), order)
        assertEquals(0f, frames().getValue(1).x, 0f)
    }

    @Test fun `al quitar la enfocada el foco pasa a una vecina`() {
        open(1, 2, 3)
        workspace.focus(id(2))
        workspace.close(id(2))
        assertEquals(Terminal(3), layout.focused?.content)
        workspace.minimize(id(3))
        assertEquals(Terminal(1), layout.focused?.content)
        workspace.minimize(id(1))
        assertNull(layout.focused)
    }

    @Test fun `maximizada solo se ve la enfocada`() {
        open(1, 2, 3)
        workspace.toggleMaximized(id(1))
        assertEquals(mapOf(1L to FractionRect.FULL), frames())
        workspace.focus(id(2))
        assertEquals(mapOf(2L to FractionRect.FULL), frames())
        workspace.toggleMaximized(id(2))
        assertEquals(3, frames().size)
    }

    @Test fun `rotar la disposicion pasa por las tres y vuelve`() {
        open(1, 2)
        workspace.nextArrangement()
        assertEquals(true to false, layout.flipped to layout.maximized)
        workspace.nextArrangement()
        assertEquals(1, frames().size)
        workspace.nextArrangement()
        assertEquals(false to false, layout.flipped to layout.maximized)
    }

    @Test fun `pasar de ventana da la vuelta y salta las minimizadas`() {
        open(1, 2, 3)
        workspace.minimize(id(2))
        workspace.focus(id(3))
        workspace.focusNeighbor(1)
        assertEquals(Terminal(1), layout.focused?.content)
        workspace.focusNeighbor(-1)
        assertEquals(Terminal(3), layout.focused?.content)
    }

    @Test fun `intercambiar cambia las ventanas de sitio, no el tamano de los sitios`() {
        open(1, 2, 3)
        workspace.setStackShare(id(2), id(3), 0.7f)
        val before = frames()
        workspace.swap(id(1), id(3))
        assertEquals(before.getValue(1), frames().getValue(3))
        assertEquals(before.getValue(3), frames().getValue(1))
    }

    @Test fun `las separaciones respetan un minimo y no afectan a las demas`() {
        open(1, 2, 3, 4)
        val last = frames().getValue(4).height
        workspace.setStackShare(id(2), id(3), 0.4f)
        assertEquals(0.4f, frames().getValue(2).height, 0.001f)
        assertEquals(last, frames().getValue(4).height, 0.001f)
        workspace.setStackShare(id(2), id(3), -1f)
        assertEquals(0.15f, frames().getValue(2).height, 0.001f)
        workspace.setMainRatio(2f)
        assertEquals(0.85f, frames().getValue(1).width, 0.001f)
    }

    @Test fun `cerrar una sesion cierra su terminal y sus archivos`() {
        open(1)
        workspace.open(Files(1))
        open(2)
        workspace.closeSession(1)
        assertEquals(listOf(2L), order)
    }
}
