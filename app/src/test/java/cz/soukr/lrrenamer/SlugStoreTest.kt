package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlugStoreTest {
    private val store = SlugStore(MemoryStore())

    @Test fun builtInDefaults() {
        assertEquals("a7c", store.slugFor("ILCE-7CM2"))
        assertEquals("x100f", store.slugFor("X100F"))
        assertEquals("d90", store.slugFor("NIKON D90"))
        assertEquals("d750", store.slugFor("NIKON D750"))
        assertEquals("g9", store.slugFor("Canon PowerShot G9"))
    }

    @Test fun unknownModelIsNull() {
        assertNull(store.slugFor("Leica Q3"))
        assertNull(store.slugFor(null))
    }

    @Test fun remembersAndNormalizes() {
        store.remember("Leica Q3", " Q3 ")
        assertEquals("q3", store.slugFor("LEICA Q3"))
        assertTrue(store.knownSlugs().containsAll(listOf("q3", "a7c", "d750")))
    }

    @Test fun userChoiceOverridesDefault() {
        store.remember("ILCE-7CM2", "a7c2")
        assertEquals("a7c2", store.slugFor("ILCE-7CM2"))
    }
}
