package dev.terxminator.pty

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProcTest {
    @Test
    fun readsParentSessionAndStartEvenWithParenthesesInTheName() {
        val stat = "4321 (mi (raro) prog) S 100 4321 4000 34816 4321 4194304 1 0 0 0 0 0 0 0 20 0 1 0 987654 1000 10"
        assertEquals(Proc(4321, ppid = 100, session = 4000, start = 987654), Proc.parse(4321, stat))
    }

    @Test
    fun aTruncatedStatIsNotAProcess() = assertNull(Proc.parse(1, "1 (x) S 0 1"))

    @Test
    fun findsChildrenAndGrandchildrenButNotTheRest() {
        val procs = listOf(
            Proc(10, ppid = 1, session = 10, start = 1), // la shell
            Proc(11, ppid = 10, session = 10, start = 2), // nvim
            Proc(12, ppid = 11, session = 12, start = 3), // :terminal, en otra sesión
            Proc(13, ppid = 12, session = 12, start = 4),
            Proc(20, ppid = 1, session = 20, start = 5), // otra ventana
            Proc(21, ppid = 20, session = 20, start = 6),
        )
        assertEquals(listOf(11, 12, 13), descendants(10, procs).map { it.pid })
        assertEquals(emptyList<Int>(), descendants(13, procs).map { it.pid })
    }
}
