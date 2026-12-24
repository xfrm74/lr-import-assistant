package cz.soukr.lria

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

data class CardScan(
    val root: FsNode,
    val files: List<SourceFile>,
    /** Cesty souborů, které appka neumí uložit (HIF, CR3, MTS…). Karta s nimi se nesmí hlásit jako celá uložená. */
    val ignored: List<String> = emptyList(),
) {
    /** Přípony ignorovaných souborů pro zobrazení, např. `HIF, MTS`. */
    val ignoredKinds: String
        get() = ignored.map { it.substringAfterLast('/').substringAfterLast('.', "other").uppercase() }.distinct().sorted().joinToString(", ")
}

/** Pozná kartu z fotoaparátu a vypíše média, která se mají importovat. */
object CardScanner {

    /** Složky ve stylu `100_FUJI`, `100NIKON`, `100NCD90`, `100CANON`, `100MSDCF`. */
    private val CAMERA_DIR = Regex("^\\d{3}[A-Za-z0-9_]{5}$")

    private val EXTENSIONS = setOf("jpg", "jpeg", "raf", "nef", "arw", "cr2", "mov", "mp4", "avi")

    /** Pomocné soubory foťáků (popisy klipů, náhledy, rejstříky), které nejsou snímky; za vynechané se nepovažují. */
    private val COMPANIONS = setOf(
        "xml", "xmp", "thm", "lrv", "ctg", "db", "dat", "bin", "ind", "inp", "int", "bdm", "mpl", "cpi", "txt", "log", "nksc", "dsc",
    )

    /** Složky AVCHD videa; appka je neukládá. */
    private val AVCHD = listOf(listOf("PRIVATE", "AVCHD", "BDMV", "STREAM"), listOf("AVCHD", "BDMV", "STREAM"))

    private fun extensionOf(n: FsNode) = n.name.substringAfterLast('.', "").lowercase()

    /** Raději upozornit na neznámou příponu než tvrdit, že je karta celá uložená. */
    private fun unsupported(dir: FsNode, path: String): List<String> = try {
        dir.children().filter { !it.isDirectory && !it.name.startsWith(".") && extensionOf(it) !in COMPANIONS }.map { "$path/${it.name}" }
    } catch (e: Exception) {
        listOf("$path (folder not readable)")
    }

    /** Snímky mimo složky, ze kterých se importuje: jiné složky v `DCIM`, soubory přímo v `DCIM` a AVCHD video. */
    private fun outsideImport(root: FsNode, dcimNodes: List<FsNode>): List<String> {
        val loose = dcimNodes.filter { !it.isDirectory && !it.name.startsWith(".") && extensionOf(it) !in COMPANIONS }.map { "DCIM/${it.name}" }
        val otherDirs = dcimNodes.filter { it.isDirectory && !it.name.startsWith(".") && !CAMERA_DIR.matches(it.name) }
            .flatMap { unsupported(it, "DCIM/${it.name}") }
        val avchd = AVCHD.flatMap { path ->
            val dir = path.fold(root as FsNode?) { n, name -> n?.child(name) }?.takeIf { it.isDirectory }
            dir?.let { unsupported(it, path.joinToString("/")) }.orEmpty()
        }
        return loose + otherDirs + avchd
    }

    /** Vrátí `null`, pokud to není karta z fotoaparátu. */
    fun scan(root: FsNode): CardScan? {
        val dcim = root.child("DCIM")
        val dcimNodes = dcim?.children().orEmpty()
        val cameraDirs = dcimNodes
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

        val ignored = mutableListOf<String>()
        val files = dirs.flatMap { (path, dir) ->
            val children = dir.children().sortedBy { it.name }
            val byName = children.associateBy { it.name.lowercase() }
            val visible = children.filter { !it.isDirectory && !it.name.startsWith(".") }
            visible.filter { extensionOf(it) !in EXTENSIONS && extensionOf(it) !in COMPANIONS }.forEach { ignored += "$path/${it.name}" }
            visible
                .filter { extensionOf(it) in EXTENSIONS }
                .map { n ->
                    val stem = n.name.substringBeforeLast('.')
                    val sidecar = if (n.name.endsWith(".mp4", ignoreCase = true))
                        byName["${stem}m01.xml".lowercase()]?.source() else null
                    SourceFile("$path/${n.name}", n.size, n.lastModified, n.source(), sidecar)
                }
        }
        return CardScan(root, files, ignored + outsideImport(root, dcimNodes))
    }
}
