package cz.soukr.lrrenamer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal sealed interface UiState {
    data object NoPermission : UiState
    data class Ready(
        val inbox: String,
        val cards: String,
        val needAccess: List<RemovableVolume> = emptyList(),
    ) : UiState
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
)

internal fun CardScan.signature(): Int =
    files.fold(files.size) { acc, f -> 31 * acc + f.relativePath.hashCode() + f.size.hashCode() }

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
    var prepareInfo by mutableStateOf("")
    var logText by mutableStateOf("")
    var confirmForce by mutableStateOf(false)
    var confirmForgetCard by mutableStateOf(false)
    /** Ukončit během importu: po zastavení se appka sama zavře. */
    var quitAfterStop by mutableStateOf(false)
    val slugInputs = mutableStateMapOf<String, String>()

    /** Výměnné svazky, pro které je [state] platný; změna znamená nové hledání. */
    @Volatile var volumeUuids: Set<String>? = null
}
