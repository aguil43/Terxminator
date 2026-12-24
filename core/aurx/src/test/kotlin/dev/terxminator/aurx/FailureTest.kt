package dev.terxminator.aurx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * Un fallo en cada cambio en disco de instalar, actualizar y desinstalar: de E/S, o la muerte del proceso y
 * un motor nuevo (cuya recuperación también muere en cada uno de sus cambios). `~` queda como antes, o con
 * el cambio entero si ya se había confirmado.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class FailureTest {
    @get:Rule val folder = TemporaryFolder()

    private class Scenario(val prepare: (Tablet) -> Unit, val command: List<String>)

    private val first = mapOf("a/quedan" to "1", "a/cambia" to "1", "b/se-va" to "1", "mio" to "1", "c/d/nuevo" to "1")

    private fun publishFirst(tablet: Tablet) =
        tablet.publish(files = first, commands = mapOf("uno" to "a/quedan", "dos" to "a/cambia"))

    private fun publishSecond(tablet: Tablet) = tablet.publish(
        files = mapOf("a/quedan" to "1", "a/cambia" to "2", "mio" to "2", "e/f/otro" to "2"),
        version = "2.0.0",
        commands = mapOf("uno" to "a/quedan", "tres" to "e/f/otro"),
    )

    private val install = Scenario(
        { tablet ->
            publishFirst(tablet)
            tablet.write("mio", "del usuario")
            tablet.write("a/cambia", "del usuario")
        },
        listOf("install", "demo", "--backup"),
    )

    private val update = Scenario(
        { tablet ->
            publishFirst(tablet)
            tablet.write("mio", "del usuario")
            tablet.write("b/se-va", "del usuario")
            tablet.ok("install", "demo", "--backup")
            tablet.write("a/cambia", "retocado")
            publishSecond(tablet)
        },
        listOf("install", "demo", "--backup"),
    )

    private val remove = Scenario(
        { tablet ->
            publishFirst(tablet)
            tablet.write("mio", "del usuario")
            tablet.write("b/se-va", "del usuario")
            tablet.ok("install", "demo", "--backup")
        },
        listOf("remove", "demo"),
    )

    private var number = 0

    private fun tablet(scenario: Scenario) = Tablet(File(folder.root, "${number++}").apply { mkdirs() }).also {
        it.client = CLIENT
        scenario.prepare(it)
    }

    private fun installed(tablet: Tablet) = File(tablet.state, "installed.json").let { if (it.exists()) it.readText() else "" }

    private fun packages(tablet: Tablet) = tablet.run("list", cli = tablet.engine().first).out

    /** Lo que hay antes y después cuando nada falla, y cuántos cambios hace. */
    private inner class Reference(scenario: Scenario) {
        val before: Map<String, String>
        val after: Map<String, String>
        val listedBefore: String
        val listedAfter: String
        var points = 0

        init {
            val tablet = tablet(scenario)
            before = tablet.snapshot()
            listedBefore = packages(tablet)
            tablet.checkpoint = { points++ }
            tablet.ok(*scenario.command.toTypedArray())
            after = tablet.snapshot()
            listedAfter = packages(tablet)
        }

        /** Comprueba que se quedó en un lado o en el otro y devuelve si se aplicó. */
        fun check(tablet: Tablet, point: String): Boolean {
            val listed = packages(tablet)
            val applied = listed == listedAfter
            assertTrue("$point: $listed", applied || listed == listedBefore)
            val expected = if (applied) after else before
            val found = tablet.snapshot()
            val differences = (expected.keys + found.keys).filter { expected[it] != found[it] }
            assertEquals(point, emptyList<String>(), differences.map { "$it: ${expected[it]} / ${found[it]}" })
            tablet.assertSettled()
            return applied
        }
    }

    private fun failAt(tablet: Tablet, point: Int, failure: () -> Throwable) {
        var calls = 0
        tablet.checkpoint = { if (calls++ == point) throw failure() }
    }

    private fun errors(scenario: Scenario) {
        val reference = Reference(scenario)
        val outcomes = (0 until reference.points).map { point ->
            val tablet = tablet(scenario)
            val untouched = installed(tablet)
            failAt(tablet, point) { IOException("fallo $point") }
            val result = tablet.run(*scenario.command.toTypedArray(), cli = tablet.engine().first)
            tablet.checkpoint = {}
            // Lo que no se pudo limpiar o enlazar se termina al abrir la siguiente shell.
            tablet.engine().second.openShell()
            val applied = reference.check(tablet, "error en $point")
            assertEquals("error en $point: ${result.all}", applied, result.code == Exit.OK)
            if (!applied) assertEquals(untouched, installed(tablet))
            applied
        }
        assertTrue(true in outcomes && false in outcomes)
    }

    private fun deaths(scenario: Scenario) {
        val reference = Reference(scenario)
        for (point in 0 until reference.points) {
            var recovery = 0
            do {
                val tablet = tablet(scenario)
                failAt(tablet, point) { ProcessDeath() }
                expectDeath { tablet.run(*scenario.command.toTypedArray(), cli = tablet.engine().first) }
                // La recuperación también puede morir.
                failAt(tablet, recovery) { ProcessDeath() }
                val interrupted = try {
                    tablet.engine().second.openShell()
                    false
                } catch (_: ProcessDeath) {
                    true
                }
                tablet.checkpoint = {}
                tablet.engine().second.openShell()
                reference.check(tablet, "muerte en $point, y en $recovery al recuperar")
                recovery++
            } while (interrupted)
        }
    }

    private fun expectDeath(block: () -> Unit) {
        try {
            block()
        } catch (_: ProcessDeath) {
            return
        }
        throw AssertionError("no murió")
    }

    @Test fun ioErrorsWhileInstalling() = errors(install)

    @Test fun ioErrorsWhileUpdating() = errors(update)

    @Test fun ioErrorsWhileRemoving() = errors(remove)

    @Test fun deathWhileInstalling() = deaths(install)

    @Test fun deathWhileUpdating() = deaths(update)

    @Test fun deathWhileRemoving() = deaths(remove)

    /** Lo que el usuario toca entre la muerte y la recuperación no se borra ni se pisa. */
    @Test
    fun recoveryNeverDeletesNorOverwritesWhatTheUserDid() {
        val paths = listOf("a/quedan", "a/cambia", "b/se-va", "mio", "c/d/nuevo", "e/f/otro")
        for (scenario in listOf(install, update, remove)) {
            val reference = Reference(scenario)
            val mine = reference.before.values.filter { "usuario" in it }
            for (point in 0 until reference.points) {
                val tablet = tablet(scenario)
                failAt(tablet, point) { ProcessDeath() }
                expectDeath { tablet.run(*scenario.command.toTypedArray(), cli = tablet.engine().first) }
                tablet.checkpoint = {}
                // El usuario reescribe los archivos que ve a medias.
                val touched = paths.filter { tablet.file(it).parentFile!!.isDirectory }
                val overwritten = tablet.snapshot().filterKeys { it in touched }.values
                touched.forEach { tablet.write(it, "escrito después en $it") }
                tablet.engine().second.openShell()
                val now = tablet.snapshot()
                for (path in touched) assertEquals("$point", "archivo escrito después en $path", now[path])
                // Lo que era suyo y no ha reescrito él mismo sigue en algún sitio.
                for (content in mine.distinct()) {
                    val expected = mine.count { it == content } - overwritten.count { it == content }
                    assertTrue("$point: $now", now.values.count { it == content } >= expected)
                }
                tablet.assertSettled()
            }
        }
    }

    private companion object {
        /** El mismo en todas las tabletas de un escenario, para que las fotos de ~ sean comparables. */
        val CLIENT = File("/data/app/lib/libaurx.so")
    }
}
