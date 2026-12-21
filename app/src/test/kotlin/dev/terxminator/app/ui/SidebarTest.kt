package dev.terxminator.app.ui

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.TerxApp
import dev.terxminator.ssh.ProfileAuth
import dev.terxminator.ssh.SshProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** La barra lateral con el ViewModel y la base de datos de verdad (Room sobre el SQLite de Robolectric). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class SidebarTest {
    @get:Rule val compose = createComposeRule()

    private val app = RuntimeEnvironment.getApplication() as TerxApp
    private val model = AppViewModel(app)

    private fun showSidebar() = compose.setContent {
        Sidebar(model, selectedId = null, onChosen = { }, onShowLog = { })
    }

    @Test fun `muestra la terminal local y los perfiles guardados`() {
        runBlocking {
            app.data.profiles.save(SshProfile(label = "casa", host = "10.0.0.2", username = "ana", auth = ProfileAuth.Password))
        }
        showSidebar()
        compose.onNodeWithText("Terminal local").assertExists()
        compose.waitUntil(TIMEOUT) { compose.onAllNodesWithText("casa").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("ana@10.0.0.2:22").assertExists()
    }

    @Test fun `Nuevo y Editar abren el formulario`() {
        runBlocking {
            app.data.profiles.save(SshProfile(label = "casa", host = "10.0.0.2", username = "ana", auth = ProfileAuth.Password))
        }
        showSidebar()
        compose.onNodeWithText("Nuevo").performClick()
        assertNotNull(model.profileForm)
        assertNull("perfil nuevo", model.profileForm?.initial)

        model.closeProfileForm()
        compose.waitUntil(TIMEOUT) { compose.onAllNodesWithText("Editar").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Editar").performClick()
        assertEquals("casa", model.profileForm?.initial?.label)
    }

    @Test fun `Llaves abre su pantalla`() {
        showSidebar()
        compose.onNodeWithText("Llaves").performClick()
        assertNotNull(model.keysForm)
    }

    @Test fun `el interruptor del teclado se guarda`() {
        showSidebar()
        val switch = compose.onNodeWithText("Con teclado físico, no abrir solo el de pantalla")
        switch.assertIsOn()
        switch.performClick()
        switch.assertIsOff()
        assertFalse("lo lee al volver a abrir la app", AppViewModel(app).avoidScreenKeyboard)
    }

    private companion object {
        const val TIMEOUT = 5_000L
    }
}
