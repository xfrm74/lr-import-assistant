package cz.soukr.lria

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VerifyStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun savedResultReadsBackTheSame() {
        val report = BatchVerifier.Report(
            3, 2, listOf("a"), emptyList(), listOf("b", "c"), emptyList(), emptyList(), 1, false,
            stats = BatchVerifier.Stats(10, 20, 30, 1, mapOf("a7c" to (3 to 9L)), mapOf("arw" to (3 to 9L)), 1.5, "x.ARW"),
        )
        val suspect = DamageReport.Suspect("t", listOf("l"), null, null, File("/x/y.arw"), listOf(DamageCheck.Finding(5, "f", 9)), true, 6)
        val damage = DamageReport.CheckResult("x".repeat(100_000), listOf(suspect), 1, 2, 3)
        val summary = VerifySummary(Tone.Warning, "Title", "Line.", "Next.")
        val file = File(tmp.root, "v/one")
        VerifyStore.write(file, SavedCheck(42, "Compare with card", summary, "note", CardRest(1401, 2), report, damage))

        val back = VerifyStore.read(file)!!
        assertEquals(summary, back.summary)
        assertEquals(CardRest(1401, 2), back.rest)
        assertEquals("note", back.contentNote)
        assertEquals(listOf("b", "c"), back.report.missingInBackup)
        assertEquals(report.verdict, back.report.verdict)
        assertEquals(3 to 9L, back.report.stats.byModel["a7c"])
        assertEquals(damage.text, back.damage!!.text)
        assertEquals(suspect.findings, back.damage!!.suspects.single().findings)
        assertEquals(6, back.damage!!.suspects.single().orientation)
    }

    @Test fun brokenFileIsIgnored() {
        assertNull(VerifyStore.read(tmp.newFile("bad").apply { writeText("nonsense") }))
        assertNull(VerifyStore.read(File(tmp.root, "none")))
    }
}
