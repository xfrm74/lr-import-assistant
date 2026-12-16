package cz.soukr.lria

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.os.IBinder
import android.os.PowerManager
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Zkouška přímého přístupu ke kartě: čte soubory dokola mimo Android a do časové osy zapisuje, co se stalo,
 * když spojení spadlo. Na kartu nic nezapisuje.
 */
class DirectTestService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Zastavení nesmí znovu volat startForeground: po odpojení čtečky už na typ connectedDevice není oprávnění.
        if (intent?.action == ACTION_STOP || intent == null) {
            running = false
            if (worker?.isAlive != true) stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        startForeground(NOTIF_ID, notification("Opening the reader…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (worker?.isAlive == true) { running = true; return START_NOT_STICKY }
        running = true
        worker = thread(name = "direct-test") {
            val wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lria:direct").apply { acquire(6 * 60 * 60 * 1000L) }
            try {
                loop()
            } catch (e: Throwable) {
                log("stopped by an error: ${CardProbe.causeChain(e)}")
            } finally {
                wake.release()
                running = false
                log("stopped. Unplug the reader and plug it in again so Android sees the card")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun log(text: String) = ReaderEvents.log(this, "direct read: $text")

    private class Stats {
        var bytes = 0L
        var reconnects = 0
        var attentions = 0
        var failedAt = 0L
        /** Čtečka mezi chybou a obnovením zmizela ze seznamu USB, takže ji někdo přepojil (nebo se odpojila sama). */
        var disappeared = false
        var reportedAt = System.currentTimeMillis()
        var serial: String? = null
    }

    private fun loop() {
        ReaderEvents.start(applicationContext)
        val manager = getSystemService(UsbManager::class.java)
        val stats = Stats()
        var lastError = ""
        var failures = 0
        var takeover = 0
        while (running) {
            try {
                val device = UsbReader.find(manager)
                if (device == null) {
                    stats.disappeared = true
                    throw IOException("no card reader connected")
                }
                if (!manager.hasPermission(device)) throw IOException("no USB permission, stop the test and start it again")
                // Prvních pár pokusů se zapisuje celých, pak jen občas, ať nezaplní osu.
                val verbose = failures < 2 * UsbReader.Takeover.entries.size
                val reader = UsbReader.open(manager, device, UsbReader.Takeover.entries[takeover]) { if (verbose) log(it) }
                val before = stats.bytes
                try {
                    session(reader, stats)
                } catch (e: Exception) {
                    // Nepřečetlo se nic: příště se čtečka připraví jiným způsobem. Osvědčený způsob se nemění.
                    if (stats.bytes == before) takeover = (takeover + 1) % UsbReader.Takeover.entries.size
                    throw e
                } finally {
                    reader.close(giveBackToAndroid = !running)
                }
                lastError = ""
            } catch (e: Exception) {
                if (stats.failedAt == 0L) stats.failedAt = System.currentTimeMillis()
                val text = CardProbe.causeChain(e)
                failures++
                if (failures <= 2 * UsbReader.Takeover.entries.size || failures % 30 == 0 || (stats.bytes > 0 && text != lastError)) {
                    log("FAILED: $text (read so far ${stats.bytes / MB} MB, failure $failures), reopening")
                }
                lastError = text
                show("Reading failed, reopening the reader…")
                Thread.sleep(2_000)
            }
        }
    }

    /** Jedno otevření čtečky: najde kartu a čte, dokud to jde. Chybu nechá projít ven, čtečka se pak otevře znovu. */
    private fun session(reader: UsbReader, stats: Stats) {
        var disk: ScsiDisk? = null
        var failure: Exception? = null
        for (lun in 0 until reader.lunCount()) {
            try {
                disk = ScsiDisk(reader, lun, ::log).also { it.start() }
                break
            } catch (e: ScsiException) {
                failure = e   // prázdný slot
                disk = null
            }
        }
        val card = disk ?: throw failure ?: IOException("no card")
        val fs = CardFs.open(card)
        val files = collect(fs)
        if (files.isEmpty()) throw IOException("no files on the card")
        val previous = stats.serial
        stats.serial = fs.serial
        log("opened ${fs.type} ${fs.serial}, ${card.blockCount * card.blockSize / MB} MB, ${files.size} files" +
            if (previous != null && previous != fs.serial) " (a DIFFERENT card than before)" else "")

        var seen = card.attentions
        val buffer = ByteArray(MB.toInt())
        while (running) {
            for (file in files) {
                var at = 0L
                while (running && at < file.size) {
                    val n = fs.read(file, at, buffer)
                    at += n
                    stats.bytes += n
                    if (card.attentions != seen) {
                        stats.attentions += card.attentions - seen
                        seen = card.attentions
                        // Po hlášení o výměně se ověří, že je to táž karta; jinak by se četlo podle starých adres.
                        val now = CardFs.open(card).serial
                        if (now != fs.serial) throw IOException("the card changed: ${fs.serial} -> $now")
                        log("same card $now, reading continues without replugging")
                    }
                    if (stats.failedAt > 0) {
                        stats.reconnects++
                        val how = if (stats.disappeared) "after the reader left the USB bus and came back" else "without replugging"
                        log("RECOVERED after ${(System.currentTimeMillis() - stats.failedAt) / 1000} s $how")
                        stats.failedAt = 0
                        stats.disappeared = false
                    }
                    report(stats)
                    Thread.sleep(PAUSE_MS)
                }
                if (!running) return
            }
        }
    }

    private fun report(stats: Stats) {
        val summary = "${stats.bytes / MB} MB read, ${stats.reconnects} recoveries, ${stats.attentions} card-changed reports"
        show(summary)
        if (System.currentTimeMillis() - stats.reportedAt >= 5 * 60_000L) {
            stats.reportedAt = System.currentTimeMillis()
            log("still running, $summary")
        }
    }

    /** Soubory z celé karty (nejvýš 200 složek). */
    private fun collect(fs: CardFs): List<CardEntry> {
        val queue = ArrayDeque(listOf(fs.root))
        val files = mutableListOf<CardEntry>()
        var listed = 0
        while (queue.isNotEmpty() && listed++ < 200) {
            for (e in fs.list(queue.removeFirst())) {
                if (e.isDirectory) queue.add(e) else if (e.size > 0 && !e.name.startsWith("._")) files += e
            }
        }
        return files.sortedByDescending { it.size }
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Direct read test", NotificationManager.IMPORTANCE_LOW))
    }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, DirectTestService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Direct read test")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun show(text: String) = getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))

    companion object {
        @Volatile var running = false
            private set
        private var worker: Thread? = null
        private const val CHANNEL = "direct-test"
        private const val NOTIF_ID = 1200
        private const val ACTION_STOP = "cz.soukr.lria.STOP_DIRECT_TEST"
        private const val ACTION_PERMISSION = "cz.soukr.lria.USB_PERMISSION"
        private const val MB = 1024L * 1024
        private const val PAUSE_MS = 200L

        fun stop(context: Context) {
            context.startService(Intent(context, DirectTestService::class.java).setAction(ACTION_STOP))
        }

        /** Vyžádá přístup ke čtečce a spustí zkoušku; vrací text chyby, když to nejde ani začít. */
        fun start(context: Context): String? {
            val app = context.applicationContext
            val manager = app.getSystemService(UsbManager::class.java)
            val device = UsbReader.find(manager) ?: return "No card reader connected"
            if (ImportState.progress?.finished == false) return "An import is running"
            val go = { app.startForegroundService(Intent(app, DirectTestService::class.java)); Unit }
            if (manager.hasPermission(device)) { go(); return null }
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    app.unregisterReceiver(this)
                    if (manager.hasPermission(device)) go()
                }
            }, IntentFilter(ACTION_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
            val answer = PendingIntent.getBroadcast(
                app, 0, Intent(ACTION_PERMISSION).setPackage(app.packageName), PendingIntent.FLAG_MUTABLE,
            )
            manager.requestPermission(device, answer)
            return null
        }
    }
}
