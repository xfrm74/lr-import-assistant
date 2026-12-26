package cz.soukr.lria

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Co má služba importovat: soubory z karty s už přečtenými metadaty. */
class ImportJob(
    val cardUuid: String,
    val files: List<SourceFile>,
    val metas: Map<SourceFile, Metadata>,
    /** Okamžik, kdy uživatel klepl na „Save"; podle něj se jmenuje složka dávky. */
    val startedAt: Long,
    /** Úplný backup: ignorovat log a zkopírovat všechno znovu (do nové dávky). */
    val force: Boolean = false,
    /** Jen soubory pořízené v posledních N dnech (kalendářních), `null` = všechny. */
    val sinceDays: Int? = null,
    /** Ručně zvolené dny z okna s náhledy; má přednost před [sinceDays], `null` = nezúženo ručně. */
    val onlyDays: Set<java.time.LocalDate>? = null,
    /** Jmenovka svazku, jak ji vidí systém (např. „NIKON D750"); jen pro zobrazení. */
    val cardName: String? = null,
    /** Po zkopírování zapsat novou dávku do výběru pro zálohu na Raspberry Pi (`.stignore`). */
    val markForPi: Boolean = false,
    /** Zkouška: číst kartu dokola podle scénáře, dokud se nezastaví; do inboxu ani do logu nic. `null` = import. */
    val test: TestScenario? = null,
    /** Časový limit zkoušky v minutách; 0 = bez limitu. */
    val testLimitMinutes: Int = 0,
    /** Kolik souborů na kartě appka neumí uložit a jakého jsou druhu (viz [CardScan.ignored]). */
    val ignored: Int = 0,
    val ignoredKinds: String = "",
)

/** [INSPECTING] = po zkopírování se hledá poškození v hotových souborech (karta už není potřeba). */
enum class Phase { PREPARING, CHECKING, COPYING, INSPECTING, FINISHED }

enum class Outcome { DONE, STOPPED, NO_SPACE, CARD_PROBLEM, TIMEOUT, FAILED }

/** Výsledek importu pro zobrazení (počty, důvod ukončení). */
data class ImportResult(
    val outcome: Outcome,
    val batch: String?,
    val copied: Int,
    val duplicates: Int,
    /** Soubory, které nešlo pojmenovat nebo přečíst (zapsané do logu chyb). */
    val problems: Int,
    /** Soubory, jejichž kopírování selhalo. */
    val failed: Int,
    val toCopy: Int,
    val bytesNeeded: Long = 0,
    val bytesFree: Long = 0,
    val firstProblem: String? = null,
    val message: String? = null,
    val force: Boolean = false,
    /** Soubory mimo zvolený rozsah dnů; na kartě zůstaly beze změny. */
    val outOfRange: Int = 0,
    /** Karta, ze které se importovalo; po jejím vyjmutí se výsledek automaticky odloží. */
    val cardUuid: String? = null,
    val cardName: String? = null,
    /** Nová dávka byla zapsána do výběru pro zálohu na Raspberry Pi. */
    val markedForPi: Boolean = false,
    /** Rychlost kopírování a kontrolního čtení, viz [ImportSpeed]. */
    val speed: String? = null,
    /** Výsledek zkoušky (Test import), která nic neukládá; jinak `null`. */
    val test: TestSummary? = null,
    val finishedAt: Long = System.currentTimeMillis(),
    /** Kolikrát čtečka vrátila při kopírování vadná data, která zachytilo druhé čtení. */
    val badReads: Int = 0,
    val ignored: Int = 0,
    val ignoredKinds: String = "",
    /** Proč se dávka nezařadila do zálohy na Raspberry Pi, i když měla; jinak `null`. */
    val piProblem: String? = null,
    /** Kolikrát karta při importu vypadla a zase se vrátila. */
    val losses: Int = 0,
    /** Kolik zkopírovaných souborů kontrola obsahu hlásí jako poškozené nebo podezřelé. */
    val damaged: Int = 0,
    /** Proč kontrola obsahu neproběhla celá; `null` = proběhla (nebo nebylo co). */
    val checkNote: String? = null,
) {
    /** Je tu něco, co má uživatel vidět? Takový výsledek se po odpojení čtečky sám neodloží. */
    val needsAttention: Boolean
        get() = if (test != null) !test.ok && !test.empty
        else outcome !in setOf(Outcome.DONE, Outcome.STOPPED) || errors > 0 || badReads > 0 || ignored > 0 || piProblem != null || damaged > 0 || checkNote != null

    val isPhone: Boolean get() = cardUuid == PhoneSource.UUID

    val errors: Int get() = problems + failed

    fun summaryLine(): String = if (test != null) "Test: ${test.text()}" else when (outcome) {
        Outcome.DONE -> "Copied $copied, skipped $duplicates duplicates" + if (errors > 0) ", $errors errors" else ""
        Outcome.STOPPED -> "Stopped: copied $copied of $toCopy"
        Outcome.NO_SPACE -> "Not enough space: need ${Bytes.format(bytesNeeded)}, free ${Bytes.format(bytesFree)}"
        Outcome.CARD_PROBLEM -> "Card removed or unreadable: copied $copied of $toCopy"
        Outcome.TIMEOUT -> "Stopped by the system: copied $copied of $toCopy"
        Outcome.FAILED -> "Import failed: ${message ?: "unknown error"}"
    }
}

/** Souhrn zkoušky čtečky; soubory se jen četly a kopie se zahodily. */
data class TestSummary(val rounds: Int, val files: Int, val bytes: Long, val failed: Int, val different: Int, val badReads: Int,
    /** Kolikrát karta vypadla a zase se vrátila. */
    val losses: Int = 0,
    val scenario: TestScenario = TestScenario.READ_ONLY,
    /** Všechny výpadky podle toho, kdy přišly; i ty, po kterých se karta nevrátila. */
    val lossTimes: List<LossTime> = emptyList(),
) {
    private fun count(t: LossTime) = lossTimes.count { it == t }

    /** Test se zastavil dřív, než se cokoli zjistilo. */
    val empty get() = files == 0 && failed == 0 && lossTimes.isEmpty()

    val ok get() = files > 0 && failed == 0 && different == 0 && badReads == 0 && losses == 0 && lossTimes.isEmpty()

    fun text(): String = "${scenario.title}: ${Fmt.num(files)} files read (${Bytes.format(bytes)}), $failed failed, $different differences, $badReads bad reads" +
        (if (losses > 0) ", card lost and recovered $losses×" else "") +
        if (scenario == TestScenario.WITH_BREAKS && lossTimes.isNotEmpty())
            ". Dropouts: ${count(LossTime.READING)} while reading, ${count(LossTime.IN_BREAK)} during a break, ${count(LossTime.AFTER_BREAK)} right after a break"
        else ""
}

data class ImportProgress(
    val phase: Phase,
    val done: Int = 0,
    val total: Int = 0,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val current: String = "",
    /** Kdy začalo samotné kopírování (pro rychlost a odhad zbývajícího času), 0 = ještě ne. */
    val copyStartedAt: Long = 0,
    val result: ImportResult? = null,
    /** Běží zkouška (Test import), ne ukládání. */
    val scenario: TestScenario? = null,
    /** Pauza mezi dávkami testu trvá do tohoto času; 0 = nečeká se. */
    val breakUntil: Long = 0,
    /** Karta vypadla a import čeká na její návrat do tohoto času; 0 = nečeká. */
    val waitUntil: Long = 0,
    /** Kolik souborů už je v tomto importu bezpečně zkopírovaných. */
    val copied: Int = 0,
    /** Co při čekání na kartu dělá appka, nebo má udělat uživatel. */
    val advice: RecoveryAdvice = RecoveryAdvice.REPLUG,
) {
    val test: Boolean get() = scenario != null
    val waiting: Boolean get() = waitUntil > 0
    val finished: Boolean get() = phase == Phase.FINISHED
}

/** Sdílený stav mezi UI a službou (běží ve stejném procesu). */
object ImportState {
    var progress by mutableStateOf<ImportProgress?>(null)

    /** Předání zadání službě. */
    @Volatile var job: ImportJob? = null

    /** Tvrdé zrušení (vypršel limit služby): kopírování se přeruší i uprostřed souboru. */
    @Volatile var cancelRequested = false

    /** Uživatel přeskočil kontrolu obsahu po importu. */
    @Volatile var skipCheck = false

    /** Uživatel chce skončit: dokončí se právě kopírovaný soubor a další se nezačnou. */
    var stopRequested by mutableStateOf(false)
}
