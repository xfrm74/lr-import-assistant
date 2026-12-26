package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifySummaryTest {
    private fun report(ok: Int = 3, checked: Int = 3, mismatch: List<String> = emptyList(), noChecksum: Int = 0) =
        BatchVerifier.Report(checked, ok, mismatch, emptyList(), emptyList(), emptyList(), emptyList(), noChecksum, false)

    @Test fun greenOnlyForAFullCardComparison() {
        assertEquals(Tone.Success, VerifySummary.of(report(), fromCard = true).tone)
        assertEquals(Tone.Info, VerifySummary.of(report(), fromCard = false).tone)
    }

    @Test fun anythingUnprovenIsNotGreen() {
        val cases = listOf(
            VerifySummary.of(report(), true, gone = true),
            VerifySummary.of(report(), true, damaged = 1),
            VerifySummary.of(report(), true, uncheckedContent = 1),
            VerifySummary.of(report(), true, notCopied = 2),
            VerifySummary.of(report(), true, unsupported = 1),
            VerifySummary.of(report(noChecksum = 1), true),
        )
        for (s in cases) assertEquals(s.headline, Tone.Warning, s.tone)
        assertEquals(Tone.Error, VerifySummary.of(report(), false, unreadable = 4).tone)
        assertEquals(Tone.Error, VerifySummary.of(report(ok = 2, mismatch = listOf("a")), true, damaged = 1).tone)
        assertEquals(Tone.Info, VerifySummary.of(report(), true, contentNote = "stopped").tone)
    }

    @Test fun everyResultSaysWhatNext() {
        assertTrue(VerifySummary.of(report(), true).next.isNotBlank())
        assertTrue(VerifySummary.of(report(), true, notCopied = 1401).line.startsWith("${Fmt.num(1401)} files on it never copied"))
    }

    @Test fun regionKeepsSizeAtBothZooms() {
        val raw = DamageCheck.Raw(ShortArray(128 * 64) { (600 + it % 50).toShort() }, 128, 0)
        val white = DamagePicture.white(raw)
        val full = DamagePicture.region(raw, 0, 0, 128, 64, 1, white)
        val half = DamagePicture.region(raw, 0, 0, 128, 64, 2, white)
        assertEquals(128 to 64, full.width to full.height)
        assertEquals(64 to 32, half.width to half.height)
    }
}
