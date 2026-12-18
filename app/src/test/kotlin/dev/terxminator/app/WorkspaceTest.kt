package dev.terxminator.app

import dev.terxminator.app.WindowContent.Files
import dev.terxminator.app.WindowContent.Terminal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceTest {
    private val workspace = Workspace().apply { area = WorkspaceArea(1280f, 720f) }
    private val windows get() = workspace.windows.value
    private fun window(content: WindowContent) = windows.first { it.content == content }

    @Test fun `las ventanas nuevas se abren en cascada y enfocadas`() {
        workspace.open(Terminal(1))
        workspace.open(Terminal(2))
        assertEquals(Terminal(2), windows.focused?.content)
        assertTrue(window(Terminal(2)).frame.x > window(Terminal(1)).frame.x)
        assertTrue(window(Terminal(2)).frame.y > window(Terminal(1)).frame.y)
    }

    @Test fun `abrir lo que ya esta abierto lo trae al frente y lo restaura`() {
        workspace.open(Terminal(1))
        workspace.open(Terminal(2))
        workspace.minimize(window(Terminal(1)).id)
        workspace.open(Terminal(1))
        assertEquals(2, windows.size)
        assertEquals(Terminal(1), windows.focused?.content)
        assertFalse(window(Terminal(1)).minimized)
    }

    @Test fun `al minimizar el foco pasa a la siguiente visible`() {
        workspace.open(Terminal(1))
        workspace.open(Terminal(2))
        workspace.minimize(window(Terminal(2)).id)
        assertEquals(Terminal(1), windows.focused?.content)
        workspace.minimize(window(Terminal(1)).id)
        assertNull(windows.focused)
    }

    @Test fun `una ventana no sale del area ni baja del minimo`() {
        workspace.open(Terminal(1))
        val id = window(Terminal(1)).id
        workspace.setFrame(id, FractionRect(5f, -3f, 0.01f, 0.01f))
        val frame = window(Terminal(1)).frame
        assertEquals(320f / 1280f, frame.width, 0.001f)
        assertEquals(200f / 720f, frame.height, 0.001f)
        assertEquals(1f, frame.x + frame.width, 0.001f)
        assertEquals(0f, frame.y, 0.001f)
    }

    @Test fun `en un area menor que el minimo ocupa toda el area`() =
        assertEquals(FractionRect.FULL, WorkspaceArea(200f, 100f).fit(FractionRect(0.5f, 0.5f, 0.2f, 0.2f)))

    @Test fun `en pantallas estrechas se abren maximizadas y se pueden restaurar`() {
        workspace.area = WorkspaceArea(600f, 1000f)
        workspace.open(Terminal(1))
        assertTrue(window(Terminal(1)).maximized)
        workspace.toggleMaximized(window(Terminal(1)).id)
        assertFalse(window(Terminal(1)).maximized)
    }

    @Test fun `cerrar una sesion cierra su terminal y sus archivos`() {
        workspace.open(Terminal(1))
        workspace.open(Files(1))
        workspace.open(Terminal(2))
        workspace.closeSession(1)
        assertEquals(listOf<WindowContent>(Terminal(2)), windows.map { it.content })
    }
}
