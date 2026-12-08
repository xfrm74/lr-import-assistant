package cz.soukr.lrrenamer

/** Soubor nalezený na kartě z fotoaparátu. */
data class SourceFile(
    /** Cesta relativně ke kořeni karty, např. `DCIM/100_FUJI/DSCF5086.RAF`. */
    val relativePath: String,
    val size: Long,
    val lastModified: Long,
    val source: FileSource,
    /** Doprovodný soubor (Sony `C0001M01.XML` k `C0001.MP4`), pokud existuje. */
    val sidecar: FileSource? = null,
) {
    val name: String get() = relativePath.substringAfterLast('/')
    val extension: String get() = name.substringAfterLast('.', "")
    val nameWithoutExtension: String get() = name.substringBeforeLast('.')
    val parentPath: String get() = relativePath.substringBeforeLast('/', "")
}

data class CardScan(val root: FsNode, val files: List<SourceFile>)

/** Pozná kartu z fotoaparátu a vypíše média, která se mají importovat. */
object CardScanner {

    /** Složky ve stylu `100_FUJI`, `100NIKON`, `100NCD90`, `100CANON`, `100MSDCF`. */
    private val CAMERA_DIR = Regex("^\\d{3}[A-Za-z0-9_]{5}$")

    private val EXTENSIONS = setOf("jpg", "jpeg", "raf", "nef", "arw", "cr2", "mov", "mp4", "avi")

    /** Vrátí `null`, pokud to není karta z fotoaparátu. */
    fun scan(root: FsNode): CardScan? {
        val dcim = root.child("DCIM")
        val cameraDirs = dcim?.children().orEmpty()
            .filter { it.isDirectory && CAMERA_DIR.matches(it.name) }
            .sortedBy { it.name }
            .map { "DCIM/${it.name}" to it }
        // Sony XAVC S videa (a7c) ležící mimo DCIM.
        val sonyClips = root.child("PRIVATE")?.child("M4ROOT")?.child("CLIP")
            ?.takeIf { it.isDirectory }
            ?.let { listOf("PRIVATE/M4ROOT/CLIP" to it) }
            .orEmpty()

        val dirs = cameraDirs + sonyClips
        if (dirs.isEmpty()) return null

        val files = dirs.flatMap { (path, dir) ->
            val children = dir.children().sortedBy { it.name }
            val byName = children.associateBy { it.name.lowercase() }
            children
                .filter { !it.isDirectory && !it.name.startsWith(".") }
                .filter { it.name.substringAfterLast('.', "").lowercase() in EXTENSIONS }
                .map { n ->
                    val stem = n.name.substringBeforeLast('.')
                    val sidecar = if (n.name.endsWith(".mp4", ignoreCase = true))
                        byName["${stem}m01.xml".lowercase()]?.source() else null
                    SourceFile("$path/${n.name}", n.size, n.lastModified, n.source(), sidecar)
                }
        }
        return CardScan(root, files)
    }
}
