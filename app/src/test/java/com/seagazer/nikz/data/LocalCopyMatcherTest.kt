package com.seagazer.nikz.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalCopyMatcherTest {
    private data class Entry(val id: Long, val size: Long, val name: String)

    private fun matcher(vararg entries: Entry): LocalCopyMatcher<Entry> =
        LocalCopyMatcher(entries.toList()) { it.size to it.name }

    @Test
    fun exactNameAndSizeMatch() {
        val m = matcher(
            Entry(1, 5_000_000, "DSC_1001.JPG"),
            Entry(2, 5_000_000, "DSC_1002.JPG"),
        )
        assertEquals(1L, m.find(5_000_000, "DSC_1001.JPG")?.id)
        assertEquals(2L, m.find(5_000_000, "DSC_1002.JPG")?.id)
    }

    @Test
    fun renamedDuplicateMatchesByBaseAndExtension() {
        val m = matcher(
            Entry(1, 4_000_000, "DSC_1001.JPG"),
            Entry(4, 4_000_000, "DSC_1001 (2).JPG"),
        )
        // Exact match wins over a rename duplicate.
        assertEquals(1L, m.find(4_000_000, "DSC_1001.JPG")?.id)

        val renamedOnly = matcher(Entry(4, 4_000_000, "DSC_1001 (2).JPG"))
        assertEquals(4L, renamedOnly.find(4_000_000, "DSC_1001.JPG")?.id)
    }

    @Test
    fun wrongSizeOrExtensionDoesNotMatch() {
        val m = matcher(Entry(1, 4_000_000, "DSC_1001 (2).JPG"))
        assertNull(m.find(4_000_001, "DSC_1001.JPG"))
        assertNull(m.find(4_000_000, "DSC_1001.NEF"))
        assertNull(m.find(4_000_000, "DSC_9999.JPG"))
        assertNull(m.find(4_000_000, "DSC_1001 (2).JPEG"))
    }

    @Test
    fun duplicateLookupResolvesWhenOnlyRenamedEntryExists() {
        val m = matcher(Entry(9, 123, "IMG_0001 (12).NEF"))
        assertEquals(9L, m.find(123, "IMG_0001.NEF")?.id)
    }

    @Test
    fun namesWithoutExtensionStillMatch() {
        val m = matcher(Entry(3, 77, "RAWFRAME"))
        assertEquals(3L, m.find(77, "RAWFRAME")?.id)
    }

    @Test
    fun baseAndExtensionParsing() {
        assertEquals("DSC_1", LocalCopyMatcher.fileNameBase("DSC_1.JPG"))
        assertEquals(".JPG", LocalCopyMatcher.fileNameExt("DSC_1.JPG"))
        assertEquals("noext", LocalCopyMatcher.fileNameBase("noext"))
        assertEquals("", LocalCopyMatcher.fileNameExt("noext"))
        assertEquals(".bashrc", LocalCopyMatcher.fileNameBase(".bashrc"))
        assertEquals("", LocalCopyMatcher.fileNameExt(".bashrc"))
    }
}
