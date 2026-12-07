package cz.soukr.lrrenamer

import java.io.File

/** Soubor nalezený na kartě z fotoaparátu. */
data class SourceFile(
    val file: File,
    /** Cesta relativně ke kořeni karty, např. `DCIM/100_FUJI/DSCF5086.RAF`. */
    val relativePath: String,
    val size: Long,
    val lastModified: Long,
)

data class CardScan(val root: File, val files: List<SourceFile>)

/** Pozná kartu z fotoaparátu a vypíše médií, která se mají importovat. */
object CardScanner {

    /** Složky ve stylu `100_FUJI`, `100NIKON`, `100NCD90`, `100CANON`, `100MSDCF`. */
    private val CAMERA_DIR = Regex("^\\d{3}[A-Za-z0-9_]{5}$")

    private val EXTENSIONS = setOf("jpg", "jpeg", "raf", "nef", "arw", "cr2", "mov", "mp4", "avi")

    /** Sony XAVC S videa (a7c) ležící mimo DCIM. */
    private const val SONY_CLIPS = "PRIVATE/M4ROOT/CLIP"

    /** Vrátí `null`, pokud to není karta z fotoaparátu. */
    fun scan(root: File): CardScan? {
        val dcim = File(root, "DCIM")
        val cameraDirs = dcim.listFiles { f -> f.isDirectory && CAMERA_DIR.matches(f.name) }
            .orEmpty().sortedBy { it.name }
        val sonyClips = File(root, SONY_CLIPS).takeIf { it.isDirectory }

        if (cameraDirs.isEmpty() && sonyClips == null) return null

        val files = (cameraDirs + listOfNotNull(sonyClips))
            .flatMap { dir -> dir.listFiles().orEmpty().sortedBy { it.name } }
            .filter { it.isFile && !it.name.startsWith(".") && it.extension.lowercase() in EXTENSIONS }
            .map { SourceFile(it, it.relativeTo(root).invariantSeparatorsPath, it.length(), it.lastModified()) }

        return CardScan(root, files)
    }
}
