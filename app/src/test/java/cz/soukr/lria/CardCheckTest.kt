package cz.soukr.lria

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class CardCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun source(name: String, size: Int) =
        LocalFileSource(File(tmp.root, name).apply { writeBytes(ByteArray(size)) }) to size.toLong()

    /** Mrtvá čtečka, která z mezipaměti ještě vrací začátek souboru. */
    private class CachedHeadOnly : FileSource {
        override fun openStream() = ByteArray(4096).inputStream()
        override fun openReader(): RandomReader = throw IOException("EIO")
    }

    @Test fun readsFilesOfAnySize() {
        assertTrue(CardCheck.readable(listOf(source("big", 1_000_000), source("small", 100), source("empty", 0))))
    }

    @Test fun cachedHeadDoesNotCount() {
        assertFalse(CardCheck.readable(listOf(CachedHeadOnly() to 1_000_000L)))
    }

    @Test fun nothingToReadIsNotReadable() {
        assertFalse(CardCheck.readable(emptyList()))
    }
}
