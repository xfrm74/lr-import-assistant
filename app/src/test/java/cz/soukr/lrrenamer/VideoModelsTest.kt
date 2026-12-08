package cz.soukr.lrrenamer

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.time.LocalDateTime

class VideoModelsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val t = LocalDateTime.of(2026, 9, 1, 10, 0, 0)

    private fun src(path: String) = SourceFile(path, 1, 0, LocalFileSource(File("/card/$path")))
    private fun photo(model: String, make: String) = Metadata(t, TimeSource.EXIF, model, make = make)

    @Test fun sonyClipGetsTheOnlySonyModelOnCard() {
        val arw = src("DCIM/100MSDCF/DSC00001.ARW")
        val nef = src("DCIM/100NCD90/DSC_0001.NEF")
        val clip = src("PRIVATE/M4ROOT/CLIP/C0001.MP4")
        val out = VideoModels.resolve(mapOf(
            arw to photo("ILCE-7CM2", "SONY"),
            nef to photo("NIKON D750", "NIKON CORPORATION"),
            clip to Metadata(t, TimeSource.CONTAINER, null),
        ))
        assertEquals("ILCE-7CM2", out.getValue(clip).model)
    }

    @Test fun canonVideoGetsCanonModelWhenUnique() {
        val cr2 = src("DCIM/100CANON/IMG_0001.CR2")
        val avi = src("DCIM/100CANON/MVI_0001.AVI")
        val out = VideoModels.resolve(mapOf(
            cr2 to photo("Canon PowerShot G9", "Canon"),
            avi to Metadata(t, TimeSource.CONTAINER, null, make = "Canon"),
        ))
        assertEquals("Canon PowerShot G9", out.getValue(avi).model)
    }

    @Test fun ambiguousBrandBecomesPlaceholderToAskOnce() {
        val a = src("DCIM/100CANON/IMG_0001.CR2")
        val b = src("DCIM/101CANON/IMG_0002.CR2")
        val avi = src("DCIM/100CANON/MVI_0001.AVI")
        val out = VideoModels.resolve(mapOf(
            a to photo("Canon EOS A", "Canon"), b to photo("Canon EOS B", "Canon"),
            avi to Metadata(t, TimeSource.CONTAINER, null, make = "Canon"),
        ))
        assertEquals("Canon (video)", out.getValue(avi).model)
    }

    @Test fun unknownBrandStillGetsPlaceholder() {
        val avi = src("DCIM/100XXXXX/A.AVI")
        val out = VideoModels.resolve(mapOf(avi to Metadata(t, TimeSource.CONTAINER, null)))
        assertEquals("neznámá značka (video)", out.getValue(avi).model)
    }

    @Test fun photoWithoutModelGetsPlaceholderSoItCanBeNamed() {
        val jpg = src("DCIM/100XXXXX/IMG_0001.JPG")
        val out = VideoModels.resolve(mapOf(jpg to Metadata(t, TimeSource.MTIME, null)))
        assertEquals(VideoModels.NO_MODEL, out.getValue(jpg).model)
        // a po zadání slugu se pojmenuje
        val store = SlugStore(MemoryStore())
        store.remember(VideoModels.NO_MODEL, "tel")
        val plan = ImportPlanner.plan(listOf(jpg), store::slugFor) { out.getValue(it) }
        assertEquals("20260901_100000_0001_tel.jpg", plan.single().destName)
    }

    @Test fun readErrorKeepsNoModelAndStaysUnnamed() {
        val jpg = src("DCIM/100XXXXX/IMG_0002.JPG")
        val out = VideoModels.resolve(mapOf(jpg to Metadata(t, TimeSource.MTIME, null, readError = "IOException")))
        assertEquals(null, out.getValue(jpg).model)
    }

    @Test fun exactModelFromVideoIsKept() {
        val mov = src("DCIM/100_FUJI/DSCF1.MOV")
        val out = VideoModels.resolve(mapOf(mov to Metadata(t, TimeSource.CONTAINER, "X100F", make = "Fujifilm")))
        assertEquals("X100F", out.getValue(mov).model)
    }

    // --- čtení značky/modelu z videa

    private fun movWith(text: String): File {
        val payload = ByteArray(200) + text.toByteArray() + ByteArray(50)
        val moov = ByteBuffer.allocate(8 + payload.size).putInt(8 + payload.size)
            .put("moov".toByteArray()).put(payload).array()
        val ftyp = ByteBuffer.allocate(12).putInt(12).put("ftyp".toByteArray()).putInt(0).array()
        return tmp.newFile("a.mov").also { it.writeBytes(ftyp + moov) }
    }

    @Test fun fujiMovModelFromMoov() {
        val id = VideoReader.identity(LocalFileSource(movWith("FUJIFILM DIGITAL CAMERA X100F")), "mov")
        assertEquals(VideoIdentity("Fujifilm", "X100F"), id)
    }

    @Test fun nikonAviModelFromHeader() {
        val f = tmp.newFile("a.avi").also { it.writeBytes("RIFF....AVI nctgNIKON CORPORATION\u0000NIKON D90\u0000".toByteArray()) }
        assertEquals(VideoIdentity("Nikon", "NIKON D90"), VideoReader.identity(LocalFileSource(f), "avi"))
    }

    @Test fun canonAviHasBrandOnly() {
        val f = tmp.newFile("a.avi").also { it.writeBytes("RIFF....AVI ISFTCanonMVI06".toByteArray()) }
        assertEquals(VideoIdentity("Canon", null), VideoReader.identity(LocalFileSource(f), "avi"))
    }

    @Test fun sonyModelFromSidecarXml() {
        val mp4 = movWith("nothing here")
        val xml = tmp.newFile("C0001M01.XML").also {
            it.writeText("""<NonRealTimeMeta><Device manufacturer="Sony" modelName="ILCE-7CM2" serialNumber="1"/></NonRealTimeMeta>""")
        }
        val id = VideoReader.identity(LocalFileSource(mp4), "mp4", LocalFileSource(xml))
        assertEquals(VideoIdentity("Sony", "ILCE-7CM2"), id)
    }
}
