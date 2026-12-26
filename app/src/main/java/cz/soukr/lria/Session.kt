package cz.soukr.lria

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Co se ví o připojené kartě (jedna z možností se zobrazí jako hlavní stav obrazovky). */
internal sealed interface CardStatus {
    data object Searching : CardStatus
    data object NoCard : CardStatus
    data class NeedAccess(val volumes: List<RemovableVolume>) : CardStatus
    data class NotCamera(val uuid: String, val empty: Boolean) : CardStatus
    data class Error(val message: String) : CardStatus
    data class Found(
        val uuid: String,
        val fileCount: Int,
        /** Jmenovka svazku z systému (např. „NIKON D750"). */
        val name: String? = null,
    ) : CardStatus
}

internal sealed interface UiState {
    data object NoPermission : UiState
    /** [notice] je jednorázové upozornění (přesunutá složka, špatně vybraná složka karty). */
    data class Ready(val card: CardStatus, val notice: String? = null) : UiState
}

/** Probíhající načítání s průběhem; [total] = 0 znamená neurčitý průběh. */
internal data class Busy(val text: String, val done: Int = 0, val total: Int = 0)

/** Karta načtená a připravená k importu (metadata všech souborů už jsou přečtená). */
internal class Prepared(
    val cardUuid: String,
    val scan: CardScan,
    val metas: Map<SourceFile, Metadata>,
    /** Otisk seznamu souborů, podle kterého se pozná, že se karta mezitím nezměnila. */
    val signature: Int,
) {
    /**
     * Čas pořízení každého souboru tak, jak ho při importu použije [ImportPlanner]: u RAW+JPG dvojice
     * společný čas dvojice. Podle něj se počítají dny pro výběr i filtr.
     */
    val leadTimes: Map<SourceFile, java.time.LocalDateTime> by lazy {
        buildMap {
            metas.keys.groupBy(ImportPlanner::groupKey).values.forEach { group ->
                val ordered = ImportPlanner.rawFirst(group)
                val time = ImportPlanner.leadOf(ordered.map { metas.getValue(it) }).capturedAt
                group.forEach { put(it, time) }
            }
        }
    }
}

internal fun CardScan.signature(): Int =
    files.fold(files.size + 31 * ignored.size) { acc, f -> 31 * acc + f.relativePath.hashCode() + f.size.hashCode() }

/**
 * Stav obrazovky mimo Activity: přežije přepnutí do jiné appky, zámek obrazovky i znovuvytvoření
 * Activity (otočení). Ztratí se až se zabije proces.
 */
internal object Session {
    var state by mutableStateOf<UiState>(UiState.NoPermission)
    var lastScan by mutableStateOf<CardScan?>(null)
    var lastScanUuid by mutableStateOf<String?>(null)
    var prepared by mutableStateOf<Prepared?>(null)
    var busy by mutableStateOf<Busy?>(null)
    var cacheInfo by mutableStateOf("")
    /** Otevřené okno Logs a filtr, se kterým se otevřelo. */
    var logs by mutableStateOf<LogStatus?>(null)
    var remoteBackup by mutableStateOf(false)
    var cleanupInbox by mutableStateOf(false)
    var verifyBackup by mutableStateOf(false)
    var damageCheck by mutableStateOf(false)
    var settings by mutableStateOf(false)
    /** Zvýší se při každém návratu do appky, aby se přepočítalo, co z karty je ještě v telefonu. */
    var returns by mutableStateOf(0)
    var readerDiag by mutableStateOf(false)

    /** Výpis analýzy hlášení chyby sdíleného do appky (Sdílet → LR Import Assistant); zobrazí ho Reader diagnostics. */
    var incomingReport by mutableStateOf<String?>(null)
    var howItWorks by mutableStateOf(false)
    var phoneSelection by mutableStateOf<PhoneSelection?>(null)
    /** Běžící nebo poslední import je z telefonu (ne z karty); mění texty na obrazovce. */
    var importingPhone by mutableStateOf(false)
    var confirmForce by mutableStateOf(false)
    var repeatTestDialog by mutableStateOf(false)
    /** Čas výsledku importu, který už uživatel odklikl (Done, zopakování). */
    var dismissedResultAt by mutableStateOf(0L)
    /** Co je na načtené kartě už uložené; platí jen pro kartu ve dvojici, `null` = ještě se počítá. */
    var cardPlan by mutableStateOf<Pair<Prepared, CardPlan>?>(null)
    /** Poslední výběr z telefonu, aby šel nedokončený import zopakovat. */
    var lastPhonePlan: PhonePlan? = null
    /** Quit během importu: po zastavení se appka sama zavře. */
    var quitAfterStop by mutableStateOf(false)
    val slugInputs = mutableStateMapOf<String, String>()

    /** Přezdívky karet (UUID → název), uložené v appce. */
    val cardNames = mutableStateMapOf<String, String>()
    @Volatile var cardNamesLoaded = false
    /** UUID karty, kterou uživatel právě přejmenovává (otevřený dialog). */
    var renameTarget by mutableStateOf<String?>(null)

    /** Volné místo telefonu; obnovuje se průběžně, dokud je appka na obrazovce. */
    var space by mutableStateOf(StorageSpace.of(InboxLocation.dir()))

    /** Okno s náhledy po dnech je otevřené. */
    var pickDays by mutableStateOf(false)

    /**
     * Ručně zvolené dny z okna s náhledy; platí jen pro kartu, jejíž seznam souborů má otisk
     * [PickedDays.signature] (po výměně karty nebo změně souborů zaniká). Zrušení: klepnutí na rozsah.
     */
    var pickedDays by mutableStateOf<PickedDays?>(null)

    /** Rozdělané zaškrtnutí a rozbalené dny v otevřeném okně výběru; přežije otočení displeje. */
    var draftDays by mutableStateOf<PickedDays?>(null)
    var draftExpanded by mutableStateOf(emptySet<java.time.LocalDate>())

    /** Výměnné svazky, pro které je [state] platný; změna znamená nové hledání. */
    @Volatile var volumeUuids: Set<String>? = null
}

internal class PickedDays(val signature: Int, val days: Set<java.time.LocalDate>)
