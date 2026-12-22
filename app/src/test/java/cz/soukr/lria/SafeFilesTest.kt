package cz.soukr.lria

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafeFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun f() = File(tmp.root, "a.txt")

    @Test fun appendAfterTornLineStartsNewLine() {
        f().writeText("ok\ntor")
        assertTrue(SafeFiles.append(f(), "new\n"))
        assertEquals("ok\ntor\nnew\n", f().readText())
    }

    @Test fun failedWriteReturnsFalse() {
        val dir = tmp.newFolder("dir")   // do složky zapsat nejde
        assertFalse(SafeFiles.append(dir, "x"))
        assertFalse(SafeFiles.replace(File(tmp.root, "missing/x"), "x"))
    }

    @Test fun replaceLeavesNoTempFile() {
        f().writeText("old")
        assertTrue(SafeFiles.replace(f(), "new"))
        assertEquals("new", f().readText())
        assertEquals(1, tmp.root.listFiles()!!.size)
    }

    @Test fun tailMatchesFullReadForAnyBlockSize() {
        val lines = (1..50).map { "řádek $it ≥ žluťoučký" }
        f().writeText(lines.joinToString("") { "$it\n" })
        for (block in listOf(1, 7, 64, 100_000)) for (n in listOf(1, 3, 49, 50, 200))
            assertEquals("block $block, limit $n", lines.takeLast(n), SafeFiles.tail(f(), n, block))
    }
}
