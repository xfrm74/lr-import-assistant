package cz.soukr.lria

import java.io.File
import java.util.Locale

/**
 * Výběr dávek z `lria-inbox`, které se mají zálohovat na Raspberry Pi.
 *
 * Appka sama nic neposílá a nemá internet. Výběr zapíše do souboru `.stignore` v `lria-inbox`
 * a vlastní přenos dělá Syncthing, který tuto složku sdílí (Send Only). Syncthing posílá jen to,
 * co `.stignore` nevylučuje, takže zaškrtnuté dávky se pošlou a ostatní ne.
 */
object RemoteBackup {

    const val FILE_NAME = ".stignore"
    const val BACKUP_NAME = ".stignore.lria-backup"
    private const val MARKER = "# LR Import Assistant: výběr dávek k zálohování na Raspberry Pi (neupravujte ručně)"

    data class Batch(val name: String, val files: Int, val bytes: Long)

    /** Podsložky `lria-inbox` (dávky), nejnovější první. Skryté složky (`.stfolder` apod.) se nezobrazují. */
    fun listBatches(inbox: File): List<Batch> =
        inbox.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
            .sortedByDescending { it.name }
            .map { dir ->
                var files = 0
                var bytes = 0L
                dir.walkTopDown().filter { it.isFile }.forEach { files++; bytes += it.length() }
                Batch(dir.name, files, bytes)
            }

    /** Znaky se zvláštním významem v `.stignore` se escapují, aby název dávky nikdy nezměnil pravidlo. */
    internal fun escape(name: String): String = buildString {
        for (c in name) {
            if (c in "\\*?[]{}!#") append('\\')
            append(c)
        }
    }

    /**
     * Obsah `.stignore`: zaškrtnuté dávky se povolí, všechno ostatní se ignoruje.
     * Pravidla se čtou shora a první shoda vyhrává, proto je `*` až na konci.
     */
    fun buildIgnore(selected: Collection<String>): String = buildString {
        appendLine(MARKER)
        appendLine("*.part")    // nedokončené kopie se neposílají ani z vybraných dávek
        for (name in selected.toSortedSet()) {
            require(name.isNotEmpty() && '/' !in name && name != "." && name != "..") { "Bad batch name" }
            appendLine("!/${escape(name)}")
            appendLine("!/${escape(name)}/**")
        }
        appendLine("*")
    }

    /** Které dávky jsou podle obsahu `.stignore` vybrané. Cizí soubor (bez naší značky) = nic vybráno. */
    fun parseSelected(text: String?): Set<String> {
        if (text == null || !text.lineSequence().any { it == MARKER }) return emptySet()
        return text.lineSequence()
            .filter { it.startsWith("!/") && !it.endsWith("/**") }
            .map { unescape(it.removePrefix("!/")) }
            .toSet()
    }

    private fun unescape(s: String): String = buildString {
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) i++
            append(s[i]); i++
        }
    }

    sealed interface SaveResult {
        data class Saved(val count: Int, val keptForeign: Boolean) : SaveResult
        data class Failed(val reason: String) : SaveResult
    }

    /** Vybrané dávky; `null` = výběr existuje, ale nejde přečíst (nesmí se pak přepsat prázdným). */
    fun load(inbox: File): Set<String>? {
        val f = File(inbox, FILE_NAME)
        return try { if (f.exists()) parseSelected(f.readText()) else emptySet() } catch (_: Exception) { null }
    }

    /** Přepíše vlastní `.stignore` podle současných pravidel; cizí nebo chybějící soubor nechá být. */
    fun refresh(inbox: File) {
        val f = File(inbox, FILE_NAME)
        if (runCatching { f.isFile && f.readText().lineSequence().any { it == MARKER } }.getOrDefault(false)) update(inbox)
    }

    /** Přidá a odebere dávky oproti výběru, který je v souboru právě teď, takže se neztratí mezitím zapsaná změna. */
    @Synchronized
    fun update(inbox: File, add: Collection<String> = emptyList(), remove: Collection<String> = emptyList()): SaveResult {
        val current = load(inbox) ?: return SaveResult.Failed("the current selection in $FILE_NAME cannot be read, nothing was changed")
        return save(inbox, current - remove.toSet() + add)
    }

    /**
     * Zapíše výběr. Pokud v `.stignore` už je něco, co nenapsala appka, uloží se to jednou do
     * `.stignore.lria-backup`, aby se cizí pravidla neztratila.
     */
    fun save(inbox: File, selected: Collection<String>): SaveResult = try {
        val target = File(inbox, FILE_NAME)
        var kept = false
        if (target.isFile) {
            val old = target.readText()
            if (old.isNotBlank() && old.lineSequence().none { it == MARKER }) {
                val backup = File(inbox, BACKUP_NAME)
                if (!backup.exists()) target.copyTo(backup)
                kept = true
            }
        }
        val tmp = File(inbox, "$FILE_NAME.tmp")
        tmp.writeText(buildIgnore(selected))
        java.nio.file.Files.move(
            tmp.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
        )
        SaveResult.Saved(selected.size, kept)
    } catch (e: Exception) {
        SaveResult.Failed("${e.javaClass.simpleName}: ${e.message}")
    }

    /** `20261208-101500` → `2026-12-08 10:15`; jiné názvy se vrátí beze změny. */
    fun prettyName(name: String): String {
        val m = Regex("""(\d{4})(\d{2})(\d{2})-(\d{2})(\d{2})(\d{2})""").matchEntire(name) ?: return name
        val (y, mo, d, h, mi) = m.destructured
        return String.format(Locale.ROOT, "%s-%s-%s %s:%s", y, mo, d, h, mi)
    }

    data class DeleteResult(val deleted: List<String>, val failed: Map<String, String>)

    /**
     * Smaže vybrané dávky (celé podsložky přímo v [inbox]). Pojistky: jen přímé podsložky se „vlastním" názvem
     * (žádné `/`, `..`, skryté ani symbolické odkazy), nic mimo inbox, odkazy se nenásledují. Nevratné.
     */
    fun deleteBatches(inbox: File, names: Collection<String>): DeleteResult {
        val deleted = mutableListOf<String>()
        val failed = linkedMapOf<String, String>()
        for (name in names.toSortedSet()) {
            try {
                require(name.isNotEmpty() && '/' !in name && '\\' !in name && !name.startsWith(".")) { "bad name" }
                val dir = File(inbox, name)
                val path = dir.toPath()
                require(java.nio.file.Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { "not a folder" }
                require(dir.parentFile?.canonicalFile == inbox.canonicalFile) { "outside the inbox" }
                java.nio.file.Files.walkFileTree(path, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                    override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                        java.nio.file.Files.delete(file); return java.nio.file.FileVisitResult.CONTINUE
                    }
                    override fun postVisitDirectory(d: java.nio.file.Path, exc: java.io.IOException?): java.nio.file.FileVisitResult {
                        if (exc != null) throw exc
                        java.nio.file.Files.delete(d); return java.nio.file.FileVisitResult.CONTINUE
                    }
                })
                deleted += name
            } catch (e: Exception) {
                failed[name] = "${e.javaClass.simpleName}: ${e.message}"
            }
        }
        return DeleteResult(deleted, failed)
    }
}
