package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class NameBuilderTest {
    private val at = LocalDateTime.of(2019, 8, 27, 15, 30, 12)

    @Test fun fileNameMatchesSpec() {
        assertEquals("20190827_153012_5086_x100f.jpg", NameBuilder.fileName(at, "5086", "x100f", "JPG"))
    }

    @Test fun directoryIsYearThenDate() {
        assertEquals("2019/2019-08-27", NameBuilder.directory(at))
    }

    @Test fun frameNumbers() {
        assertEquals("5086", FrameNumber.parse("DSCF5086.RAF"))
        assertEquals("1234", FrameNumber.parse("DSC01234.ARW"))   // Sony, 5 číslic
        assertEquals("0001", FrameNumber.parse("DSC_0001.NEF"))
        assertEquals("1886", FrameNumber.parse("IMG_1886.CR2"))
        assertEquals("0001", FrameNumber.parse("C0001.MP4"))      // Sony video
        assertEquals("0042", FrameNumber.parse("X42.JPG"))
        assertNull(FrameNumber.parse("NODIGITS.JPG"))
    }

    @Test fun slugNormalization() {
        assertEquals("x100f", Slug.normalize(" X100F "))
        assertEquals("a7c-ii", Slug.normalize("a7c II"))
        assertEquals("zluty-kun", Slug.normalize("Žlutý_kůň"))
        assertNull(Slug.normalize("***"))
    }

    @Test fun videoHasOnlyTimestamp() {
        assertEquals("20190827_153012.mov", NameBuilder.videoFileName(at, "MOV"))
        assertEquals("20190827_153012.mp4", NameBuilder.forFile(at, "0001", null, "MP4"))
        assertEquals("20190827_153012_5086_x100f.jpg", NameBuilder.forFile(at, "5086", "x100f", "JPG"))
    }
}
