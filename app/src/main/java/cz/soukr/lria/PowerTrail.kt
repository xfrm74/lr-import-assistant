package cz.soukr.lria

import android.content.Context
import android.os.PowerManager
import java.util.Locale

/**
 * Kruhový záznam stavu napájení telefonu (vzorek každé 2 s, posledních 60 s). Při první chybě čtení se vypíše
 * do časové osy, aby šlo poznat, jestli těsně před resetem linky skočil proud, klesla baterie nebo se změnil zdroj.
 * Nic se nezapisuje na kartu ani do USB, jen se čtou údaje telefonu.
 */
class PowerTrail(private val capacity: Int = 30) {
    class Sample(
        val at: Long, val plugged: Int, val currentMicroA: Long?, val voltageMv: Int,
        val screenOn: Boolean, val doze: Boolean, val tempC: Float,
    )

    private val samples = ArrayDeque<Sample>()

    @Synchronized fun add(s: Sample) {
        samples.addLast(s)
        while (samples.size > capacity) samples.removeFirst()
    }

    @Synchronized fun snapshot(): List<Sample> = samples.toList()

    companion object {
        /** Řádky pro časovou osu: shrnutí (rozsah proudu a napětí, změny zdroje) a pak vzorky vzhledem k okamžiku `now`. */
        fun format(list: List<Sample>, now: Long): List<String> {
            if (list.isEmpty()) return listOf("power trail: no samples")
            val cur = list.mapNotNull { it.currentMicroA }.map { it / 1000.0 }
            val volt = list.map { it.voltageMv }.filter { it > 0 }
            val sources = list.map { UsbPower.source(it.plugged) }.distinct()
            val head = buildString {
                append("power trail (last ").append((now - list.first().at) / 1000).append(" s, ").append(list.size).append(" samples): ")
                append("source ").append(sources.joinToString("→"))
                if (cur.isNotEmpty()) append(String.format(Locale.ROOT, ", current %.0f..%.0f mA", cur.min(), cur.max()))
                if (volt.isNotEmpty()) append(String.format(Locale.ROOT, ", battery %.2f..%.2f V", volt.min() / 1000.0, volt.max() / 1000.0))
                append(", screen ").append(list.map { if (it.screenOn) "on" else "off" }.distinct().joinToString("→"))
                append(", doze ").append(list.map { if (it.doze) "yes" else "no" }.distinct().joinToString("→"))
            }
            return listOf(head) + list.map {
                String.format(Locale.ROOT, "power trail %+.0f s: %s screen=%s doze=%s %.1f°C",
                    (it.at - now) / 1000.0, UsbPower.text(it.plugged, it.currentMicroA, it.voltageMv),
                    if (it.screenOn) "on" else "off", if (it.doze) "yes" else "no", it.tempC)
            }
        }

        /** Odebere aktuální vzorek z telefonu. */
        fun sample(context: Context, now: Long = System.currentTimeMillis()): Sample {
            val s = ReaderDiagnostics.snapshot(context)
            val pm = context.getSystemService(PowerManager::class.java)
            return Sample(now, s.plugged, s.currentMicroA, s.voltageMv, pm.isInteractive, pm.isDeviceIdleMode, s.tempC)
        }
    }
}
