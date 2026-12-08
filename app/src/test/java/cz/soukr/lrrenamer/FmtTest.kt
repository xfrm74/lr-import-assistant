package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Test

class FmtTest {
    @Test fun cardLabelCombinesNameAndUuid() {
        assertEquals("D750 · 5B2E-A632", Fmt.cardLabel("D750", "5B2E-A632"))
        assertEquals("5B2E-A632", Fmt.cardLabel("  ", "5B2E-A632"))
        assertEquals("5B2E-A632", Fmt.cardLabel(null, "5B2E-A632"))
    }

    @Test fun numbersUseNonBreakingSpaceGrouping() {
        assertEquals("1\u00A0284", Fmt.num(1284))
        assertEquals("12", Fmt.num(12))
    }
}
