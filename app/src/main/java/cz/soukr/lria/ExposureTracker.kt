package cz.soukr.lria

import android.content.Context
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.provider.Settings
import java.io.File
import java.util.Locale

/**
 * Napojení deníku měření na telefon: zjistí podmínky, uzavřené úseky připojuje do `exposure.log` a rozběhnutý úsek
 * každou minutu ukládá do `exposure-open.txt`, aby o něj restart appky nepřišel.
 */
object ExposureTracker {
    private const val SAVE_EVERY_MS = 60_000L
    private val recorder = ExposureRecorder()
    private var journal: MutableList<Segment>? = null
    private var unsaved = ""
    private var lastSave = 0L
    private var lastAttach = 0L

    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "exposure.log")
    private fun openFile(ctx: Context) = File(ctx.applicationContext.filesDir, "exposure-open.txt")
    private fun cleared(ctx: Context) = File(ctx.applicationContext.filesDir, "exposure.log.cleared")

    private fun load(ctx: Context): MutableList<Segment> = journal ?: run {
        val list = ExposureReport.parse(SafeFiles.read(file(ctx))).toMutableList()
        journal = list
        // Úsek rozběhnutý při minulém běhu appky. Stejný začátek v deníku = zapsat se stihl, jen se nesmazal.
        Segment.parse(SafeFiles.read(openFile(ctx)).trimEnd('\n'))?.let { s ->
            if (list.none { it.start == s.start }) add(ctx, listOf(s.copy(end = SegmentEnd.RESTART)))
        }
        openFile(ctx).delete()
        list
    }

    private fun add(ctx: Context, closed: List<Segment>) {
        if (closed.isNotEmpty()) { load(ctx).addAll(closed); unsaved += closed.joinToString("") { it.line() } }
        flush(ctx)
    }

    private fun flush(ctx: Context) {
        if (unsaved.isNotEmpty() && SafeFiles.append(file(ctx), unsaved)) unsaved = ""
    }

    private fun checkpoint(ctx: Context, force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastSave < SAVE_EVERY_MS) return
        lastSave = now
        flush(ctx)
        val s = recorder.current()
        if (s == null) openFile(ctx).delete() else SafeFiles.replace(openFile(ctx), s.line())
    }

    private fun conditions(ctx: Context): Conditions {
        val reader = UsbPing.massStorage(ctx.getSystemService(UsbManager::class.java))
            .joinToString("+") { "%04x:%04x".format(Locale.ROOT, it.vendorId, it.productId) + UsbPing.link(ctx, it)?.let { l -> "@$l" }.orEmpty() }.ifEmpty { "none" }
        val airplane = Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val load = (ImportState.progress?.takeIf { DisconnectAlert.shouldAlert(it) }?.let { it.scenario?.load ?: "import" } ?: "idle") + if (airplane) ", airplane" else ""
        return Conditions(UsbPower.source(ReaderDiagnostics.snapshot(ctx).plugged), reader, load, ReaderTest.active(ctx)?.id ?: "-")
    }

    /** Výsledek jednoho kola zkušebního čtení. */
    @Synchronized fun record(ctx: Context, outcome: TickOutcome) {
        load(ctx)
        val now = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val seen = ReaderEvents.attachedAt != 0L
        // Čtečka se mezi dvěma čteními odpojila a vrátila: nový běh, i když probe výpadek neviděl.
        val attach = ReaderEvents.attachedAt
        if (lastAttach != 0L && attach != lastAttach) add(ctx, recorder.removed())
        lastAttach = attach
        val closed = when (outcome) {
            TickOutcome.OK -> recorder.ok(now, wall, conditions(ctx), seen, ReaderEvents.powerChangedAt)
            TickOutcome.FAILED -> recorder.failed(now, wall, conditions(ctx), seen, ReaderEvents.powerChangedAt)
            TickOutcome.IDLE -> recorder.removed()
        }
        add(ctx, closed)
        checkpoint(ctx, force = closed.isNotEmpty())
    }

    /** Čtečka zmizela ze sběrnice a hned se vrátila: chyba, i když se zrovna nečetlo. */
    @Synchronized fun dropped(ctx: Context) {
        load(ctx)
        lastAttach = ReaderEvents.attachedAt   // stejné odpojení se nesmí zapsat ještě jednou jako vytažení
        add(ctx, recorder.failed(SystemClock.elapsedRealtime(), System.currentTimeMillis(), conditions(ctx), ReaderEvents.attachedAt != 0L, ReaderEvents.powerChangedAt, SegmentEnd.DROPPED))
        checkpoint(ctx, force = true)
    }

    @Synchronized private fun all(ctx: Context) = load(ctx) + listOfNotNull(recorder.current())

    fun summary(ctx: Context): String = ExposureReport.summary(all(ctx))

    fun progress(ctx: Context, t: ReaderTest): ReaderTest.Progress = t.progress(all(ctx))

    /** Vynuluje statistiku; deník se připojí k záloze a jde vrátit přes [undoClear]. */
    @Synchronized fun clear(ctx: Context): Boolean {
        val all = load(ctx) + listOfNotNull(recorder.current()?.copy(end = SegmentEnd.OTHER_CHANGE))
        if (all.isEmpty()) return false
        if (!SafeFiles.append(cleared(ctx), all.joinToString("") { it.line() })) return false
        file(ctx).delete()
        journal = mutableListOf()
        unsaved = ""
        recorder.restart(System.currentTimeMillis())
        checkpoint(ctx, force = true)
        return true
    }

    fun canUndo(ctx: Context) = cleared(ctx).exists()

    @Synchronized fun undoClear(ctx: Context): Boolean {
        if (!canUndo(ctx)) return false
        val text = SafeFiles.read(cleared(ctx)) + load(ctx).joinToString("") { it.line() }
        if (!SafeFiles.replace(file(ctx), text)) return false
        cleared(ctx).delete()
        unsaved = ""
        journal = ExposureReport.parse(text).toMutableList()
        return true
    }
}
