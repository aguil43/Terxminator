package dev.terxminator.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class FileDialogsTest {
    @Test fun `al renombrar se respeta la extension`() {
        assertEquals(4, selectionEnd("foto.jpg", keepExtension = true))
        assertEquals(8, selectionEnd("foto.jpg", keepExtension = false))
        assertEquals("un archivo oculto no es una extensión", 7, selectionEnd(".bashrc", keepExtension = true))
    }

    @Test fun `avisa de los nombres imposibles`() {
        for (bad in listOf("a/b", ".", "..", "  ")) assertNotNull(bad, nameProblem(bad))
        for (good in listOf("", "a b", ".oculto", "ñ…")) assertNull(good, nameProblem(good))
    }
}
