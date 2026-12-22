package dev.terxminator.aurx

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpdxTest {
    @Test
    fun acceptsExpressions() = listOf(
        "MIT", "Apache-2.0", "GPL-2.0+", "MIT OR Apache-2.0", "MIT AND (BSD-3-Clause OR Zlib)",
        "GPL-2.0-only WITH Classpath-exception-2.0", "LicenseRef-propia", "DocumentRef-a.b:LicenseRef-1", "((MIT))",
    ).forEach { assertTrue(it, Spdx.isValid(it)) }

    @Test
    fun rejectsWhatIsNotAnExpression() = listOf(
        "", " ", "MIT Apache-2.0", "MIT OR", "AND MIT", "(MIT", "MIT)", "()", "MIT WITH", "MIT WITH (a)",
        "Licencia libre", "MIT/Apache", "MIT++", "MIT\n", "x".repeat(300),
    ).forEach { assertFalse(it, Spdx.isValid(it)) }
}
