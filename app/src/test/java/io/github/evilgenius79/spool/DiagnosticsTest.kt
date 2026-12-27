package io.github.evilgenius79.spool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {

    @Test
    fun `a note from the page is logged in plain characters and cut short`() {
        Diagnostics.note("list +10 -0 at page 12, nothing moved")
        assertTrue(Diagnostics.dump().lines().last().endsWith("page: list +10 -0 at page 12, nothing moved"))

        Diagnostics.note("jump\u0007 caf\u00e9\n" + "x".repeat(500))
        val line = Diagnostics.dump().lines().last().substringAfter("page: ")
        assertTrue(line.startsWith("jump caf" + "x"))
        assertTrue(line.all { it in ' '..'~' })
        assertTrue(line.length <= 160)
    }

    @Test
    fun `an empty note is not logged`() {
        val before = Diagnostics.dump()
        Diagnostics.note("\u0007\n")
        assertEquals(before, Diagnostics.dump())
    }
}
