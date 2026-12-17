package cz.soukr.lria

import android.content.Context
import android.hardware.usb.UsbManager
import java.io.IOException
import java.util.concurrent.CancellationException

/** Import přes přímé čtení: otevře čtečku s kartou a soubory z karty nahradí jejich přímými zdroji. */
class DirectImport private constructor(
    private val context: Context,
    val uuid: String,
    private val card: DirectCard,
    val files: List<SourceFile>,
) {
    private val started = System.currentTimeMillis()

    val dead: Boolean get() = card.dead
    val recoveries: Int get() = card.recoveries

    /** Vrací `true`, když se čtečka vrátila Androidu. */
    fun close(): Boolean {
        val seconds = (System.currentTimeMillis() - started) / 1000.0
        val megabytes = card.bytesRead / (1024.0 * 1024)
        ReaderEvents.log(context, "direct import: finished, %.0f MB read in %.0f s (%.1f MB/s), %d recoveries"
            .format(java.util.Locale.ROOT, megabytes, seconds, megabytes / seconds.coerceAtLeast(0.001), card.recoveries))
        return try { card.close() } finally { DirectCard.active = false }
    }

    companion object {
        /** `null` = přímé čtení nejde (bez čtečky, bez přístupu, jiný formát…), import poběží přes Android. */
        fun open(
            context: Context, uuid: String, files: List<SourceFile>, waiting: (Long) -> Unit, restored: () -> Unit,
        ): DirectImport? {
            val app = context.applicationContext
            val manager = app.getSystemService(UsbManager::class.java)
            val log = { text: String -> ReaderEvents.log(app, "direct import: $text") }
            if (UsbReader.find(manager)?.let(manager::hasPermission) != true) {
                log("no USB reader or no permission, copying through Android")
                return null
            }
            var attempt = 0
            var opened = false
            val asked = mutableSetOf<String>()
            val connect = {
                val takeover = UsbReader.Takeover.entries[attempt % UsbReader.Takeover.entries.size]
                // Prvních pár pokusů se zapisuje, ať opakování nezaplní časovou osu.
                val verbose = attempt < 2 * UsbReader.Takeover.entries.size
                connect(app, manager, uuid, takeover, asked, giveBackOnFailure = !opened) { if (verbose) log(it) }
                    .also { attempt = 0 }
            }
            val card = DirectCard(
                uuid,
                connect = {
                    // Nové otevření nepomáhá: čtečka je nejspíš zaseknutá, zkusí se reset portu.
                    if (attempt == 2 || (attempt > 2 && attempt % 10 == 0)) {
                        UsbReader.findAll(manager).filter(manager::hasPermission).forEach { log(UsbPortReset.reset(manager, it)) }
                    }
                    try { connect() } catch (e: Exception) { attempt++; throw e }
                },
                log = log,
                waiting = waiting,
                restored = restored,
                giveUp = {
                    if (ImportState.cancelRequested) throw CancellationException("cancelled")
                    ImportState.stopRequested
                },
            )
            DirectCard.active = true
            return try {
                card.open()
                opened = true
                val direct = files.map { f ->
                    val entry = card.find(f.relativePath)
                    if (entry == null || entry.size != f.size) throw IOException("${f.relativePath} not found on the card as expected")
                    SourceFile(f.relativePath, f.size, f.lastModified, card.source(entry))
                }
                log("reading card $uuid directly over USB, ${files.size} files")
                DirectImport(app, uuid, card, direct)
            } catch (e: Exception) {
                log("not possible, copying through Android: ${CardProbe.causeChain(e)}")
                card.close()
                DirectCard.active = false
                // Android potřebuje po vrácení čtečky chvíli, než kartu znovu připojí.
                val until = System.currentTimeMillis() + 20_000
                while (System.currentTimeMillis() < until && VolumeFinder.removable(app).none { it.uuid == uuid }) Thread.sleep(500)
                null
            }
        }

        /** Projde čtečky a jejich sloty a vrátí tu, ve které je karta [serial]. */
        private fun connect(
            context: Context, manager: UsbManager, serial: String, takeover: UsbReader.Takeover,
            asked: MutableSet<String>,
            /** Před prvním otevřením se neúspěšná čtečka vrací Androidu, aby import šel postaru. */
            giveBackOnFailure: Boolean, log: (String) -> Unit,
        ): CardLink {
            var failure: Exception? = null
            for (device in UsbReader.findAll(manager)) {
                // Po přepojení čtečky Android oprávnění zruší; o nové se požádá jednou.
                if (!manager.hasPermission(device)) {
                    if (asked.add(device.deviceName)) UsbReader.requestAccess(context, device) {}
                    failure = IOException("waiting for permission to use the reader")
                    continue
                }
                var reader: UsbReader? = null
                try {
                    val r = UsbReader.open(manager, device, takeover, log).also { reader = it }
                    for (lun in 0 until r.lunCount()) {
                        try {
                            val disk = ScsiDisk(r, lun, log).also { it.start() }
                            if (CardFs.open(disk).serial == serial) return CardLink(disk) { giveBack -> r.close(giveBack) }
                        } catch (e: ScsiException) {
                            failure = e   // prázdný slot
                        }
                    }
                    r.close(true)
                    if (failure == null) failure = IOException("card $serial is not in the reader")
                } catch (e: Exception) {
                    reader?.close(giveBackOnFailure)
                    failure = e
                }
            }
            throw failure ?: IOException("no card reader connected")
        }
    }
}
