package cz.soukr.lria

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardPlanTest {
    private val nowhere = object : FileSource {
        override fun openReader(): RandomReader = error("not read")
        override fun openStream(): java.io.InputStream = error("not read")
    }
    private fun file(n: Int) = SourceFile("DCIM/100/DSC0000$n.ARW", 1_000L * n, 0, nowhere)
    private val files = (1..4).map(::file)
    private fun meta(model: String?) = Metadata(LocalDateTime.of(2026, 12, 24, 10, 0), TimeSource.EXIF, model)
    private fun plan(known: Set<Long>, slug: String? = "a7c", noModel: SourceFile? = null) = CardPlan.of(
        files, { slug }, { if (it == noModel) meta(null) else meta("ILCE-7CM2") }, copiedIn = { _, size -> if (size in known) listOf("b") else null },
    )

    @Test fun savedSelectionIsNotASavedCard() {
        val s = plan(setOf(1000, 2000)).status(files.take(2))
        assertFalse(s.everythingSaved)
        assertEquals("Selected days are saved", s.title())
        assertEquals(2, s.outside)
        assertTrue("2 more not saved, outside the selected days" in s.details())
        assertEquals("Check again", s.saveLabel())
    }

    @Test fun wholeCardSaved() {
        val s = plan(setOf(1000, 2000, 3000, 4000)).status(files)
        assertTrue(s.everythingSaved)
        // zelená platí i se zúženým výběrem, protože je uložené všechno
        assertTrue(plan(setOf(1000, 2000, 3000, 4000)).status(files.take(1)).everythingSaved)
    }

    @Test fun newModelWithoutTagStillCountsAsNew() {
        val s = plan(emptySet(), slug = null).status(files)
        assertEquals(4, s.newFiles)
        assertEquals(10_000L, s.newBytes)
    }

    @Test fun fileWithoutModelKeepsTheCardUnsaved() {
        val s = plan(setOf(1000, 2000, 3000), noModel = files[3]).status(files)
        assertFalse(s.everythingSaved)
        assertEquals(0, s.newFiles)
        assertEquals(1, s.cannotSave)
        assertEquals("Nothing more can be saved", s.title())
    }

    @Test fun emptyCardIsNeverSaved() {
        val s = CardPlan(emptyList(), emptySet(), emptySet()).status(emptyList())
        assertFalse(s.everythingSaved)
        assertEquals("No photos to save", s.title())
    }

    @Test fun unsupportedFilesKeepTheCardUnsaved() {
        val s = CardPlan(files, files.toSet(), files.toSet(), ignored = 3).status(files)
        assertFalse(s.everythingSaved)
        assertEquals("Some files cannot be saved", s.title())
    }

    @Test fun copiesDeletedFromThePhoneAreNotShownAsSaved() {
        val p = CardPlan.of(
            files, { "a7c" }, { meta("ILCE-7CM2") },
            onPhone = { batches, _, size -> "b1" in batches && size != 1000L },
        ) { _, _ -> listOf("b1") }
        val s = p.status(files)
        assertFalse(s.everythingSaved)
        assertEquals(1, s.gone)
        assertEquals(4, s.saved)
        assertEquals(0, s.newFiles)     // znovu se nekopírují
        assertEquals("All copied before", s.title())
        assertTrue(s.details().any { "no longer in lria-inbox" in it })
    }
}
