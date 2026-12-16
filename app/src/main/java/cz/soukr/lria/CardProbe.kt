package cz.soukr.lria

import android.content.Context
import android.os.storage.StorageManager

/**
 * Zkušební čtení karty: každých několik sekund přečte 4 KB jednoho souboru na kartě a do časové osy zapíše jen změnu
 * (čte se / přestalo se číst a s jakou chybou). Pozná tak čtečku, která zůstane připojená, ale přestane odpovídat
 * (Android o tom jinak nic nehlásí). Zároveň drží čtečku vzhůru; v logu je vidět, jestli to pomohlo.
 */
class CardProbe(private val ctx: Context) {
    private class State(var source: FileSource?, var name: String, var ok: Boolean?, var since: Long, var lastOk: Long, var note: String? = null)

    private val states = HashMap<String, State>()

    fun tick() {
        try { tickChecked() } catch (e: Exception) { ReaderEvents.log(ctx, "card probe error: ${causeChain(e)}") }
    }

    private fun tickChecked() {
        val sm = ctx.getSystemService(StorageManager::class.java)
        val uuids = sm.storageVolumes.filter { it.isRemovable && it.state == "mounted" }.mapNotNull { it.uuid }
        states.keys.retainAll(uuids.toSet())
        for (uuid in uuids) {
            val st = states.getOrPut(uuid) { State(null, "", null, 0, 0) }
            val tree = CardAccess.treeUri(ctx, uuid)
            if (tree == null) { note(uuid, st, "no access granted to this card, nothing to read"); continue }
            val now = System.currentTimeMillis()
            val failure: Exception? = try {
                if (st.source == null) pick(uuid, tree, st)
                st.source?.openStream()?.use { it.read(ByteArray(4096)) }
                null
            } catch (e: Exception) {
                e
            }
            if (st.source == null && failure == null) { note(uuid, st, "no readable file (4 KB or larger) found on the card yet"); continue }
            if (failure == null) {
                if (st.ok != true) ReaderEvents.log(ctx, "card probe $uuid: reading OK (${st.name})" +
                    if (st.ok == false) " after ${(now - st.since) / 1000} s of failure" else "")
                if (st.ok != true) st.since = now
                st.ok = true; st.lastOk = now
            } else if (st.ok != false) {
                ReaderEvents.log(ctx, "card probe $uuid: reading FAILED after ${if (st.lastOk > 0) (now - st.lastOk) / 1000 else 0} s of OK, " +
                    "file ${st.name}: ${causeChain(failure)}")
                st.ok = false; st.since = now
                st.source = null   // příště se vybere soubor znovu (po přepojení se může změnit)
            }
        }
    }

    /** Do osy zapíše důvod, proč se nic nečte, jednou za jeho výskyt (ne každých 16 s). */
    private fun note(uuid: String, st: State, text: String) {
        if (st.note != text) { st.note = text; ReaderEvents.log(ctx, "card probe $uuid: $text") }
    }

    /** Prohledá strom do šířky (nejvýš 300 uzlů) a vybere první soubor ≥ 4 KB; složka DCIM jde první. */
    private fun pick(uuid: String, tree: android.net.Uri, st: State) {
        val root = DocumentNode.root(ctx.contentResolver, tree)
        val rootKids = root.children()
        val queue = ArrayDeque<FsNode>()
        rootKids.filter { it.isDirectory && it.name == "DCIM" }.forEach { queue.add(it) }
        queue.addAll(rootKids.filter { !(it.isDirectory && it.name == "DCIM") })
        var seen = 0
        while (queue.isNotEmpty() && seen++ < 300) {
            val n = queue.removeFirst()
            if (n.isDirectory) queue.addAll(n.children())
            else if (n.size >= 4096) { st.source = n.source(); st.name = n.name; st.note = null; return }
        }
    }

    companion object {
        /** Text výjimky včetně příčin, např. `IOException: I/O error <- ErrnoException: read failed: EIO`. */
        fun causeChain(e: Throwable): String = generateSequence(e) { it.cause }.take(4)
            .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
    }
}
