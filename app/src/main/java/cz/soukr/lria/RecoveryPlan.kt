package cz.soukr.lria

/** Co má uživatel při výpadku karty udělat (nebo že nemusí nic). */
enum class RecoveryAdvice { RECONNECTING, UNLOCK, ALLOW_ACCESS, REPLUG }

/** Krok automatické opravy. REPLUG = vzít čtečku systému a zase vrátit, RESET = totéž a mezitím reset USB portu. */
enum class RecoveryStep { WAIT, REPLUG, RESET }

/** Co je právě vidět na telefonu, když karta nečte. */
data class RecoveryState(
    /** Kolik USB úložišť je připojených. */
    val readers: Int,
    /** Appka má k čtečce USB přístup. */
    val access: Boolean,
    /** Karta je v systému připojená (i když nečte). */
    val mounted: Boolean,
    /** Je připojený i jiný výměnný svazek; mohl by na něj někdo zapisovat, proto se čtečka nepřepojuje. */
    val otherVolumes: Boolean,
    val locked: Boolean,
)

/**
 * Rozhodování o softwarovém přepojení čtečky, bez Androidu, aby šlo testovat. Jedna instance = jeden výpadek.
 * Volající před každým [next] sám ověří, že karta opravdu nečte.
 */
class RecoveryPlan(private val enabled: Boolean = true) {
    data class Decision(val step: RecoveryStep, val advice: RecoveryAdvice)

    var tries = 0
        private set
    /** Od kdy se čeká, jestli se karta po posledním kroku (nebo po odemčení) vrátí. */
    private var waitFrom: Long? = null

    /** Krok doběhl (může trvat i desítky vteřin): čas na návrat karty běží až odteď. */
    fun stepDone(now: Long) { waitFrom = now }

    fun next(now: Long, s: RecoveryState): Decision {
        fun wait(a: RecoveryAdvice) = Decision(RecoveryStep.WAIT, a)
        if (!enabled) return wait(RecoveryAdvice.REPLUG)
        // Po resetu portu může čtečka na chvíli zmizet a přihlásit se znovu.
        val settling = waitFrom?.let { now - it < SETTLE_MS[(tries - 1).coerceIn(SETTLE_MS.indices)] } == true
        return when {
            s.readers == 0 -> wait(if (settling) RecoveryAdvice.RECONNECTING else RecoveryAdvice.REPLUG)
            s.readers > 1 || s.otherVolumes -> wait(RecoveryAdvice.REPLUG)
            !s.access -> wait(if (settling) RecoveryAdvice.RECONNECTING else RecoveryAdvice.ALLOW_ACCESS)
            // Zamčený telefon nově připojenou kartu nepřipojí, dokud se neodemkne; další přepojování by nepomohlo.
            tries > 0 && s.locked && !s.mounted -> { waitFrom = now; wait(RecoveryAdvice.UNLOCK) }
            settling -> wait(RecoveryAdvice.RECONNECTING)
            tries >= MAX_TRIES -> wait(RecoveryAdvice.REPLUG)
            else -> {
                tries++
                waitFrom = now
                Decision(if (tries == 1) RecoveryStep.REPLUG else RecoveryStep.RESET, RecoveryAdvice.RECONNECTING)
            }
        }
    }

    companion object {
        const val MAX_TRIES = 4
        /** Jak dlouho se po 1., 2.… kroku čeká na návrat karty. */
        private val SETTLE_MS = listOf(15_000L, 20_000L, 30_000L, 30_000L)
    }
}

/** Brzda oprav mimo import: čtečka, která padá pořád dokola, se nepřepojuje donekonečna. */
class RecoveryLimit(private val max: Int = 5, private val windowMs: Long = 15 * 60_000L) {
    private val times = ArrayDeque<Long>()

    fun allow(now: Long): Boolean {
        while (times.isNotEmpty() && now - times.first() > windowMs) times.removeFirst()
        if (times.size >= max) return false
        times.addLast(now)
        return true
    }
}
