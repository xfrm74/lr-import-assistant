package cz.soukr.lrrenamer

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream

/** Soubor v SAF stromu (karta, ke které uživatel udělil přístup). */
class DocumentSource(private val resolver: ContentResolver, private val uri: Uri) : FileSource {
    override fun openReader(): RandomReader {
        val pfd = resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
        return ChannelReader(FileInputStream(pfd.fileDescriptor).channel, pfd)
    }

    override fun openStream(): InputStream =
        resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
}

class DocumentNode(
    private val resolver: ContentResolver,
    private val treeUri: Uri,
    private val docId: String,
    override val name: String,
    override val isDirectory: Boolean,
    override val size: Long,
    override val lastModified: Long,
) : FsNode {

    override fun children(): List<FsNode> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val cursor = resolver.query(uri, cols, null, null, null) ?: return emptyList()
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        DocumentNode(
                            resolver, treeUri,
                            docId = c.getString(0),
                            name = c.getString(1) ?: "",
                            isDirectory = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                            size = if (c.isNull(3)) 0 else c.getLong(3),
                            lastModified = if (c.isNull(4)) 0 else c.getLong(4),
                        )
                    )
                }
            }
        }
    }

    override fun source(): FileSource =
        DocumentSource(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, docId))

    /** Příznaky dokumentu od poskytovatele souborů (např. zda jde do složky vytvářet soubory), nebo `null`. Nic se nezapisuje. */
    fun flags(): Int? = try {
        resolver.query(
            DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
            arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null,
        )?.use { if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) else null }
    } catch (e: Exception) {
        null
    }

    companion object {
        fun root(resolver: ContentResolver, treeUri: Uri) = DocumentNode(
            resolver, treeUri, DocumentsContract.getTreeDocumentId(treeUri),
            name = "", isDirectory = true, size = 0, lastModified = 0,
        )
    }
}

/** Pamatuje si, ke kterým kartám (podle UUID) má appka udělený přístup. */
object CardAccess {
    private const val PREFS = "card_trees"

    fun treeUri(context: Context, uuid: String): Uri? {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(uuid, null)
            ?: return null
        val uri = Uri.parse(saved)
        val stillGranted = context.contentResolver.persistedUriPermissions
            .any { it.uri == uri && it.isReadPermission }
        return uri.takeIf { stillGranted }
    }

    /** Uloží přístup, pokud uživatel vybral přímo kořen karty [uuid]. Vrací `false`, když ne. */
    fun grant(context: Context, uuid: String, tree: Uri): Boolean {
        if (DocumentsContract.getTreeDocumentId(tree) != "$uuid:") return false
        // Jen čtení: appka na kartu nikdy nezapisuje.
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(uuid, tree.toString()).apply()
        return true
    }
}
