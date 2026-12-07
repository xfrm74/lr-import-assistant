package cz.soukr.lrrenamer

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InboxFolderTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun createsWhenMissing() {
        val dir = File(tmp.root, "lr-inbox")
        assertTrue(InboxFolder(dir).ensure() is InboxFolder.Status.Created)
        assertTrue(dir.isDirectory)
    }

    @Test fun secondCallReportsExisted() {
        val f = InboxFolder(File(tmp.root, "lr-inbox"))
        f.ensure()
        assertTrue(f.ensure() is InboxFolder.Status.Existed)
    }

    @Test fun failsWhenFileBlocksName() {
        val blocker = tmp.newFile("lr-inbox")
        assertTrue(InboxFolder(blocker).ensure() is InboxFolder.Status.Failed)
    }
}
