package cz.soukr.lria

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Celý výsledek jednoho běhu Verify v souboru, ať jde u dávky znovu otevřít. Obrázky poškozených souborů se
 * neukládají, při otevření se nakreslí znovu ([DamageReport.redraw]). Bez Androidu, aby šlo testovat.
 */
class SavedCheck(
    val time: Long,
    val method: String,
    val summary: VerifySummary,
    val contentNote: String?,
    val rest: CardRest?,
    val report: BatchVerifier.Report,
    val damage: DamageReport.CheckResult?,
)

object VerifyStore {
    private const val VERSION = 1

    fun write(file: File, c: SavedCheck) {
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        DataOutputStream(temp.outputStream().buffered()).use { o ->
            o.writeInt(VERSION)
            o.writeLong(c.time)
            o.text(c.method)
            with(c.summary) { o.text(tone.name); o.text(title); o.text(line); o.text(next) }
            o.writeBoolean(c.contentNote != null); c.contentNote?.let { o.text(it) }
            o.writeBoolean(c.rest != null); c.rest?.let { o.writeInt(it.notCopied); o.writeInt(it.unsupported) }
            with(c.report) {
                o.writeInt(checked); o.writeInt(ok); o.writeInt(noChecksum); o.writeInt(notChecked)
                o.writeBoolean(cancelled); o.writeBoolean(phoneOnly)
                for (list in listOf(mismatch, missingOnCard, missingInBackup, missingInInbox, inboxMismatch, readErrors, badReads)) o.texts(list)
                with(stats) {
                    o.writeLong(cardBytes); o.writeLong(cardMillis); o.writeLong(totalMillis); o.writeInt(retries)
                    for (map in listOf(byModel, byExtension)) {
                        o.writeInt(map.size)
                        map.forEach { (k, v) -> o.text(k); o.writeInt(v.first); o.writeLong(v.second) }
                    }
                    o.writeDouble(slowestMBps); o.writeBoolean(slowestFile != null); slowestFile?.let { o.text(it) }
                }
            }
            o.writeBoolean(c.damage != null)
            c.damage?.let { d ->
                o.text(d.text); o.writeInt(d.clean); o.writeInt(d.skipped); o.writeInt(d.structure)
                o.writeInt(d.suspects.size)
                for (s in d.suspects) {
                    o.text(s.title); o.texts(s.lines); o.text(s.file.path); o.writeBoolean(s.unreadable); o.writeInt(s.orientation)
                    o.writeInt(s.findings.size)
                    s.findings.forEach { o.writeInt(it.pixel); o.text(it.text); o.writeInt(it.length) }
                }
            }
        }
        if (!temp.renameTo(file)) { file.delete(); temp.renameTo(file) }
    }

    /** `null`, když soubor není nebo je z jiné verze či poškozený. */
    fun read(file: File): SavedCheck? = try {
        if (!file.isFile) null else DataInputStream(file.inputStream().buffered()).use { i ->
            if (i.readInt() != VERSION) return null
            val time = i.readLong()
            val method = i.text()
            val summary = VerifySummary(Tone.valueOf(i.text()), i.text(), i.text(), i.text())
            val note = if (i.readBoolean()) i.text() else null
            val rest = if (i.readBoolean()) CardRest(i.readInt(), i.readInt()) else null
            val checked = i.readInt(); val ok = i.readInt(); val noChecksum = i.readInt(); val notChecked = i.readInt()
            val cancelled = i.readBoolean(); val phoneOnly = i.readBoolean()
            val lists = List(7) { i.texts() }
            val cardBytes = i.readLong(); val cardMillis = i.readLong(); val totalMillis = i.readLong(); val retries = i.readInt()
            val maps = List(2) { List(i.readInt()) { _ -> i.text() to (i.readInt() to i.readLong()) }.toMap() }
            val slowest = i.readDouble()
            val slowestFile = if (i.readBoolean()) i.text() else null
            val report = BatchVerifier.Report(
                checked, ok, lists[0], lists[1], lists[2], lists[3], lists[4], noChecksum, cancelled, readErrors = lists[5],
                stats = BatchVerifier.Stats(cardBytes, cardMillis, totalMillis, retries, maps[0], maps[1], slowest, slowestFile),
                badReads = lists[6], phoneOnly = phoneOnly, notChecked = notChecked,
            )
            val damage = if (!i.readBoolean()) null else {
                val text = i.text(); val clean = i.readInt(); val skipped = i.readInt(); val structure = i.readInt()
                val suspects = List(i.readInt()) {
                    val title = i.text(); val lines = i.texts(); val path = i.text()
                    val unreadable = i.readBoolean(); val orientation = i.readInt()
                    val findings = List(i.readInt()) { DamageCheck.Finding(i.readInt(), i.text(), i.readInt()) }
                    DamageReport.Suspect(title, lines, null, null, File(path), findings, unreadable, orientation)
                }
                DamageReport.CheckResult(text, suspects, clean, skipped, structure)
            }
            SavedCheck(time, method, summary, note, rest, report, damage)
        }
    } catch (e: Exception) {
        null
    }

    private fun DataOutputStream.text(s: String) {
        val b = s.toByteArray()
        writeInt(b.size); write(b)
    }

    private fun DataInputStream.text(): String {
        val n = readInt()
        require(n in 0..8_000_000)
        return String(ByteArray(n).also { readFully(it) })
    }

    private fun DataOutputStream.texts(list: List<String>) {
        writeInt(list.size); list.forEach { text(it) }
    }

    private fun DataInputStream.texts(): List<String> = List(readInt()) { text() }
}
