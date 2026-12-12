package cz.soukr.lria

import java.io.File

/**
 * Fotky a videa z vlastního telefonu (výběr v Samsung Galerii) jako druhý zdroj vedle karty z fotoaparátu.
 * Originály se z telefonu jen kopírují, do dávky v `lria-inbox` pod stejnými názvy
 * a se stejným logem jako u karty.
 */
object PhoneSource {
    /** „UUID karty" v logu a v cache metadat; skutečné UUID karty takhle nevypadá. */
    const val UUID = "phone"
    const val LABEL = "Phone"

    val EXTENSIONS = setOf("jpg", "jpeg", "heic", "heif", "dng", "mp4", "mov")

    fun isSupported(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

    /** Cesta relativní ke kořeni úložiště (`DCIM/Camera/x.jpg`), nebo `null`, když soubor leží jinde. */
    fun relativePath(root: File, file: File): String? {
        val r = root.canonicalFile
        val f = file.canonicalFile
        if (!f.path.startsWith(r.path + File.separator)) return null
        return f.relativeTo(r).path.replace(File.separatorChar, '/')
    }

    /**
     * Soubory se stejným názvem bez přípony ve stejné složce (Expert RAW: k JPEG patří DNG).
     * Galerie bývá ukáže jen jako jednu položku nebo vůbec ne, proto se přibalují k výběru.
     */
    fun companions(file: File): List<File> =
        file.parentFile?.listFiles().orEmpty()
            .filter { it.isFile && it != file && !it.name.startsWith(".") && isSupported(it.name) }
            .filter { it.nameWithoutExtension.equals(file.nameWithoutExtension, ignoreCase = true) }
            .sortedBy { it.name }

    /**
     * Telefon nemá v souborech vždy model (video, HEIC), proto se všem přiřadí model telefonu;
     * název souboru pak nese stejný slug u fotek i videí.
     */
    fun withModel(metas: Map<SourceFile, Metadata>, model: String): Map<SourceFile, Metadata> =
        metas.mapValues { (_, m) -> m.copy(model = model) }
}
