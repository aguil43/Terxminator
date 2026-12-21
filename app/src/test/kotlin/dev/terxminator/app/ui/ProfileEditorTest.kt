package dev.terxminator.app.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import dev.terxminator.app.AppViewModel
import dev.terxminator.app.TerxApp
import dev.terxminator.ssh.ProfileAuth
import dev.terxminator.ssh.SshProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class ProfileEditorTest {
    @get:Rule val compose = createComposeRule()

    private val model = AppViewModel(RuntimeEnvironment.getApplication() as TerxApp)

    /** Como AppScreen: el formulario vive en el ViewModel y el diálogo solo lo muestra. */
    private fun showEditor(profile: SshProfile? = null) {
        model.editProfile(profile)
        compose.setContent { model.profileForm?.let { ProfileEditor(it, model, onClose = model::closeProfileForm) } }
    }

    private fun field(label: String) = compose.onNode(hasSetTextAction() and hasText(label))

    private val save get() = compose.onNodeWithText("Guardar")

    @Test fun `Guardar exige host, usuario, puerto valido y contrasena`() {
        showEditor()
        save.assertIsNotEnabled()
        field("Host").performTextInput("10.0.0.2")
        field("Usuario").performTextInput("ana")
        save.assertIsNotEnabled()
        field("Contraseña").performTextInput("secreta")
        save.assertIsEnabled()
        for (bad in listOf("0", "65536", "ssh")) {
            field("Puerto").performTextClearance()
            field("Puerto").performTextInput(bad)
            save.assertIsNotEnabled()
        }
        field("Puerto").performTextClearance()
        field("Puerto").performTextInput("2222")
        save.assertIsEnabled()
    }

    @Test fun `al editar, la contrasena vacia conserva la guardada`() {
        showEditor(SshProfile(id = 7, label = "casa", host = "10.0.0.2", username = "ana", auth = ProfileAuth.Password))
        compose.onNodeWithText("Editar perfil").assertExists()
        field("Contraseña (vacía = sin cambios)").assertExists()
        save.assertIsEnabled()
    }

    /** Al girar la pantalla se rehace la interfaz; lo escrito, contraseña incluida, sigue en el ViewModel. */
    @Test fun `lo escrito sobrevive a que se rehaga la pantalla`() {
        model.editProfile(null)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { model.profileForm?.let { ProfileEditor(it, model, onClose = model::closeProfileForm) } }
        field("Host").performTextInput("10.0.0.2")
        field("Usuario").performTextInput("ana")
        field("Contraseña").performTextInput("secreta")

        restoration.emulateSavedInstanceStateRestore()

        field("Host").assertTextContains("10.0.0.2")
        field("Usuario").assertTextContains("ana")
        assertEquals("secreta", model.profileForm?.password?.text.toString())
        save.assertIsEnabled()
    }

    @Test fun `Cancelar cierra y borra los secretos`() {
        showEditor()
        field("Contraseña").performTextInput("secreta")
        val form = model.profileForm
        compose.onNodeWithText("Cancelar").performClick()
        assertNull(model.profileForm)
        assertEquals("", form?.password?.text.toString())
    }
}
