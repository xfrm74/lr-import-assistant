package cz.soukr.lria

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import java.io.File

/** Výběr z telefonu: soubory z Galerie ([picked]), k nim přibalené doprovodné soubory a jejich metadata. */
internal class PhoneSelection(
    val picked: List<SourceFile>,
    /** Soubory stejného jména v jiném formátu (DNG k JPEG), které Galerie nenabídla. */
    val companions: List<SourceFile>,
    val metas: Map<SourceFile, Metadata>,
    /** Vybrané položky, které se nepodařilo použít (jiný typ souboru, nečitelné). */
    val skipped: Int,
)

/** Převádí to, co vrátila Galerie (`content://` adresy), na soubory, které umí import číst. */
internal object PhonePicker {

    /** Adresy ze systémového výběru nebo ze sdílení (`ClipData`, případně `EXTRA_STREAM`). */
    fun urisOf(intent: Intent?): List<Uri> {
        intent ?: return emptyList()
        val out = linkedSetOf<Uri>()
        val clip: ClipData? = intent.clipData
        if (clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { out += it }
        intent.data?.let { out += it }
        @Suppress("DEPRECATION")
        when (intent.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { out += it }
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { out += it }
        }
        return out.toList()
    }

    fun resolve(context: Context, uris: List<Uri>, onProgress: (Int, Int) -> Unit = { _, _ -> }): PhoneSelection {
        val root = Environment.getExternalStorageDirectory()
        val picked = linkedMapOf<String, SourceFile>()
        var skipped = 0
        for (uri in uris) {
            val sf = toSourceFile(context, uri, root)
            if (sf == null) skipped++ else picked.putIfAbsent(sf.relativePath, sf)
        }
        val companions = linkedMapOf<String, SourceFile>()
        for (sf in picked.values) {
            val file = (sf.source as? LocalFileSource)?.file ?: continue
            for (c in PhoneSource.companions(file)) {
                val rel = PhoneSource.relativePath(root, c) ?: continue
                if (rel !in picked) companions.putIfAbsent(rel, SourceFile(rel, c.length(), c.lastModified(), LocalFileSource(c)))
            }
        }
        val all = picked.values + companions.values
        val metas = PhoneSource.withModel(MetadataReader.readAll(all, onProgress = onProgress), android.os.Build.MODEL)
        return PhoneSelection(picked.values.toList(), companions.values.toList(), metas, skipped)
    }

    /**
     * Pokud jde adresa vystopovat až k originálu v telefonu (sloupec `_data`), použije se přímo soubor.
     * Jinak se čte přes adresu (jméno a velikost od poskytovatele), což stačí na kopii, ale ne na doprovodné soubory.
     */
    private fun toSourceFile(context: Context, uri: Uri, root: File): SourceFile? {
        val cr = context.contentResolver
        var name: String? = null
        var size = -1L
        var data: String? = null
        var modified = 0L
        try {
            cr.query(uri, null, null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use
                fun col(n: String) = c.getColumnIndex(n).takeIf { it >= 0 && !c.isNull(it) }
                name = col(OpenableColumns.DISPLAY_NAME)?.let(c::getString)
                size = col(OpenableColumns.SIZE)?.let(c::getLong) ?: -1L
                @Suppress("DEPRECATION")
                data = col(android.provider.MediaStore.MediaColumns.DATA)?.let(c::getString)
                modified = (col(android.provider.MediaStore.MediaColumns.DATE_MODIFIED)?.let(c::getLong) ?: 0L) * 1000
            }
        } catch (_: Exception) {
            return null
        }
        val path = data
        if (path != null) {
            val file = File(path)
            val rel = PhoneSource.relativePath(root, file)
            if (rel != null && file.isFile && PhoneSource.isSupported(file.name)) {
                return SourceFile(rel, file.length(), file.lastModified(), LocalFileSource(file))
            }
        }
        val n = name ?: return null
        if (!PhoneSource.isSupported(n) || size < 0) return null
        return SourceFile("shared/$n", size, modified, DocumentSource(cr, uri))
    }
}
