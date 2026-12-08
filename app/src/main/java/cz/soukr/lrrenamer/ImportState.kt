package cz.soukr.lrrenamer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Co má služba importovat: soubory z karty s už přečtenými metadaty. */
class ImportJob(
    val cardUuid: String,
    val files: List<SourceFile>,
    val metas: Map<SourceFile, Metadata>,
    /** Okamžik, kdy uživatel klepl na „Ulož"; podle něj se jmenuje složka dávky. */
    val startedAt: Long,
    /** Úplný backup: ignorovat log a zkopírovat všechno znovu (do nové dávky). */
    val force: Boolean = false,
)

data class ImportProgress(
    val phase: String,
    val done: Int = 0,
    val total: Int = 0,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    val current: String = "",
    val finished: Boolean = false,
    val summary: String? = null,
    /** Kdy začalo samotné kopírování (pro rychlost a odhad zbývajícího času), 0 = ještě ne. */
    val copyStartedAt: Long = 0,
)

/** Sdílený stav mezi UI a službou (běží ve stejném procesu). */
object ImportState {
    var progress by mutableStateOf<ImportProgress?>(null)

    /** Předání zadání službě. */
    @Volatile var job: ImportJob? = null

    /** Tvrdé zrušení (vypršel limit služby): kopírování se přeruší i uprostřed souboru. */
    @Volatile var cancelRequested = false

    /** Uživatel chce skončit: dokončí se právě kopírovaný soubor a další se nezačnou. */
    var stopRequested by mutableStateOf(false)
}
