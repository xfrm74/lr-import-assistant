package cz.soukr.lria

import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Switch
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.concurrent.thread
import kotlinx.coroutines.launch

/** Co se právě zobrazuje; odvozuje se ze stavu karty, přípravy a importu. */
private sealed interface Screen {
    data object NoPermission : Screen
    data object NoCard : Screen
    data class NeedAccess(val volumes: List<RemovableVolume>) : Screen
    data class Problem(val title: String, val body: String, val tone: Tone) : Screen
    data class Scanning(val card: CardStatus.Found?) : Screen
    data class Ready(val prep: Prepared, val card: CardStatus.Found) : Screen
    data class Importing(val progress: ImportProgress) : Screen
    data class Finished(val result: ImportResult) : Screen
}

/** Dávku z karty rovnou zařadit do zálohy na Raspberry Pi. */
private const val PREF_CARD_TO_PI = "card_to_pi"
private const val SAMSUNG_GALLERY = "com.sec.android.gallery3d"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
class MainActivity : ComponentActivity() {

    private var state by Session::state
    private var lastScan by Session::lastScan
    private var lastScanUuid by Session::lastScanUuid
    private var prepared by Session::prepared
    private var busy by Session::busy
    private var cacheInfo by Session::cacheInfo
    private var logs by Session::logs
    private var confirmForce by Session::confirmForce
    private var quitAfterStop by Session::quitAfterStop
    private val slugInputs: SnapshotStateMap<String, String> get() = Session.slugInputs

    /** Zahodí výsledky starších (pomalých) načtení, když mezitím proběhlo nové. */
    @Volatile private var generation = 0

    private val slugStore by lazy { SlugStore(PrefsStore(this)) }

    private var pendingForce = false
    private var pendingTest: TestScenario? = null
    private var pendingTestMinutes = 0

    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            pendingPhone?.let { startPhoneImport(it) } ?: startImport()
            pendingPhone = null
        }

    private var pendingPhone: PhonePlan? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Dřívější rozsah „posledních X dnů" už appka nenabízí; uložená hodnota by jinak zůstala skrytým filtrem.
        getSharedPreferences("settings", MODE_PRIVATE).edit().remove("range_days").apply()
        if (!Session.cardNamesLoaded) {
            Session.cardNamesLoaded = true
            Session.cardNames.putAll(CardNames.loadAll(this))
        }
        ReaderMonitor.start(applicationContext)
        setContent { LrTheme { App() } }
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
    }

    /** Sdílení z Galerie („Sdílet → LR Import Assistant") skončí ve stejném souhrnu jako výběr z menu. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_SEND_MULTIPLE) return
        val uris = PhonePicker.urisOf(intent)
        val type = intent.type.orEmpty()
        intent.action = null    // po otočení displeje se stejné sdílení nezpracuje znovu
        if (type == "application/vnd.android.bugreport" || type == "application/zip") { analyseSharedReport(uris.firstOrNull()); return }
        handlePicked(uris)
    }

    /** „Take bug report → Sdílet → LR Import Assistant“: hlášení se projde přímo ze sdíleného adresu, bez ukládání do Downloads. */
    private fun analyseSharedReport(uri: Uri?) {
        if (uri == null) { ReaderEvents.log(applicationContext, "bug report shared, but without a file address"); return }
        ReaderEvents.log(applicationContext, "bug report received, analysing …")
        Session.incomingReport = "Analysing the shared bug report …"
        Session.readerDiag = true
        val app = applicationContext
        Thread {
            Session.incomingReport = try {
                val name = uri.lastPathSegment?.substringAfterLast('/') ?: "shared bug report"
                val r = app.contentResolver.openInputStream(uri)!!.use { BugReportAnalyzer.analyse(it) }
                ReaderEvents.log(app, "bug report analysed: $name: ${r.summary()}")
                val text = r.text()
                LastBugReport.save(app, name, text, r.fullText())
                val copied = runCatching {
                    app.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("bug report", text))
                }.isSuccess
                (if (copied) "Copied to clipboard.\n\n" else "") + text
            } catch (e: Exception) {
                ReaderEvents.log(app, "bug report could not be read: ${CardProbe.causeChain(e)}")
                "Could not read the shared bug report: ${CardProbe.causeChain(e)}"
            }
        }.start()
    }

    // ================================================================ UI

    @Composable
    private fun App() {
        val st = state
        val progress = ImportState.progress
        val importRunning = progress != null && !progress.finished
        val result = progress?.result?.takeIf { progress.finished && Session.dismissedResultAt != it.finishedAt }
        val prep = prepared?.takeIf { it.scan === lastScan }

        val screen: Screen = when {
            st is UiState.NoPermission -> Screen.NoPermission
            importRunning -> Screen.Importing(progress!!)
            result != null -> Screen.Finished(result)
            else -> when (val card = (st as UiState.Ready).card) {
                CardStatus.NoCard -> Screen.NoCard
                is CardStatus.NeedAccess -> Screen.NeedAccess(card.volumes)
                is CardStatus.NotCamera ->
                    if (card.empty) Screen.Problem(
                        "Card not detected",
                        "The card is empty or no longer in the reader. Android may still hold the old card: unplug the reader from the phone, then reconnect it.",
                        Tone.Warning,
                    ) else Screen.Problem(
                        "Not a camera card",
                        "No camera folders (such as DCIM/100…) were found on this card.",
                        Tone.Warning,
                    )
                is CardStatus.Error -> Screen.Problem(
                    "Card not readable",
                    "${card.message}\nThe card may be damaged or the reader lost power. Reconnect the reader and tap Refresh.",
                    Tone.Error,
                )
                CardStatus.Searching -> Screen.Scanning(null)
                is CardStatus.Found -> if (prep != null) Screen.Ready(prep, card) else Screen.Scanning(card)
            }
        }

        LaunchedEffect(prep, Session.dismissedResultAt, slugStore.knownSlugs().size, Session.cleanupInbox, Session.returns) {
            if (prep != null) Session.cardPlan = withContext(Dispatchers.IO) { prep to cardPlan(prep) }
        }

        // Displej se při čtení a importu nezhasíná (služba na popředí drží jen proces, ne displej).
        KeepScreenOn(importRunning || busy != null)
        // Při čtení karty se po minutě bez dotyku displej ztmaví na černou; diagnostiku otevřenou uživatelem nezakrývá.
        ScreenSaverOverlay(progress, enabled = importRunning && !Session.importingPhone && !Session.readerDiag)

        Scaffold(
            topBar = { TopBar(screen) },
            bottomBar = { BottomBar(screen) },
        ) { pad ->
            // Na velkém displeji (tablet, skládací telefon, telefon na šířku) se obsah nenatahuje přes celou šířku.
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = ContentMaxWidth).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val notice = (st as? UiState.Ready)?.notice
                    if (notice != null && screen !is Screen.Importing) Banner(notice, Tone.Warning)
                    Body(screen)
                }
            }
        }

        logs?.let { initial ->
            LogsSheet(
                initial,
                sourceLabel = { if (it == PhoneSource.UUID) PhoneSource.LABEL else cardDisplayName(it, null) ?: it },
                onClose = { logs = null },
            )
        }
        if (Session.remoteBackup) RemoteBackupSheet(InboxLocation.dir()) { Session.remoteBackup = false }
        if (Session.cleanupInbox) InboxCleanupSheet(InboxLocation.dir()) { Session.cleanupInbox = false }
        var inboxShown by remember { mutableStateOf(!InboxVisibility.hidden(this)) }
        if (Session.settings) AlertDialog(
            onDismissRequest = { Session.settings = false },
            title = { Text("Settings") },
            text = {
                Row(
                    Modifier.fillMaxWidth().toggleable(value = inboxShown, role = Role.Switch) { show ->
                        inboxShown = show
                        InboxVisibility.setHidden(applicationContext, !show)
                    },
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Show inbox in Gallery", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Photos in Pictures/lria-inbox appear in Samsung Gallery.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = inboxShown, onCheckedChange = null)
                }
            },
            confirmButton = { TextButton(onClick = { Session.settings = false }) { Text("Close") } },
        )
        if (Session.damageCheck) DamageCheckSheet(InboxLocation.dir()) { Session.damageCheck = false }
        if (Session.howItWorks) HowItWorksSheet { Session.howItWorks = false }
        if (Session.pickDays) {
            val prep = prepared
            if (prep == null) Session.pickDays = false
            else DayPickerDialog(prep, activeDays(prep), onApply = { days ->
                Session.pickDays = false
                // I když jsou zvolené všechny dny, zůstává označený ruční výběr; na všechny dny vrací jen tlačítko All days.
                Session.pickedDays = PickedDays(prep.signature, days)
            }, onClose = { Session.pickDays = false })
        }
        if (Session.readerDiag) ReaderDiagnosticsSheet { Session.readerDiag = false }
        if (Session.verifyBackup) VerifyBackupSheet(
            Session.lastScanUuid, Session.lastScan, InboxLocation.dir(),
            sourceLabel = { if (it == PhoneSource.UUID) PhoneSource.LABEL else cardDisplayName(it, null) ?: it },
        ) { Session.verifyBackup = false }
        Session.phoneSelection?.let { sel ->
            PhoneImportSheet(sel, slugStore, onStart = { plan, slug ->
                Session.phoneSelection = null
                onPhoneSaveClicked(plan, slug)
            }, onClose = { Session.phoneSelection = null })
        }
        Session.renameTarget?.let { RenameCardDialog(it) }
        if (confirmForce && prep != null) ConfirmSaveAll(prep)
        if (Session.repeatTestDialog) RepeatTestDialog()
        if (quitAfterStop && !importRunning) LaunchedEffect(Unit) { quitNow() }
    }

    @Composable
    private fun KeepScreenOn(on: Boolean) {
        DisposableEffect(on) {
            if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
    }

    /** Přezdívka karty, jinak jmenovka svazku ze systému (může chybět). */
    private fun cardDisplayName(uuid: String, systemName: String?): String? =
        Session.cardNames[uuid]?.takeIf { it.isNotBlank() } ?: systemName

    private fun keepCard(r: ImportResult) = if (r.isPhone) "" else "Do not erase the card yet. "

    // ---------------------------------------------------------------- horní lišta a menu

    @Composable
    private fun TopBar(screen: Screen) {
        var menu by remember { mutableStateOf(false) }
        var tools by remember { mutableStateOf(false) }
        val importing = screen is Screen.Importing
        val ready = screen is Screen.Ready
        TopAppBar(
            title = { Text("LR Import Assistant", style = MaterialTheme.typography.titleLarge) },
            actions = {
                IconButton(onClick = { Session.howItWorks = true }) {
                    Text("?", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { contentDescription = "How copying works" })
                }
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Menu") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false; tools = false }) {
                    @Composable
                    fun item(label: String, enabled: Boolean = true, onClick: () -> Unit) =
                        DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { menu = false; tools = false; onClick() })
                    if (tools) {
                        DropdownMenuItem(text = { Text("‹ Back") }, onClick = { tools = false })
                        HorizontalDivider()
                        item("Reader diagnostics") { Session.readerDiag = true }
                        if (!importing) {
                            item("Test import…", ready) { Session.repeatTestDialog = true }
                            // Popisek říká, kolik souborů se zkopíruje a jestli jsou to všechny, nebo jen vybrané dny.
                            val prep = prepared
                            val count = prep?.let { selected(it).size }
                            val again = when {
                                count == null -> "Save files again…"
                                count == prep.metas.size -> "Save all ${Fmt.num(count)} files again…"
                                else -> "Save selected ${Fmt.num(count)} files again…"
                            }
                            item(again, ready && count != 0) { confirmForce = true }
                            item("Re-read card", ready) { rereadCard() }
                            item("Damage check accuracy test…") { Session.damageCheck = true }
                        }
                    } else {
                        // Pořadí: karta a import → zálohy v telefonu → ostatní.
                        if (!importing) {
                            item("Refresh") { refresh(manual = true) }
                            item("Import from phone…") { pickFromGallery() }
                            HorizontalDivider()
                            item("Verify backup…") { Session.verifyBackup = true }
                        }
                        if (!importing) item("Delete from inbox…") { Session.cleanupInbox = true }
                        HorizontalDivider()
                        item("Logs") { logs = LogStatus.ALL }
                        item("Settings…") { Session.settings = true }
                        item("Back up to Raspberry Pi…") { Session.remoteBackup = true }
                        DropdownMenuItem(text = { Text("Diagnostics & tools ›") }, onClick = { tools = true })
                        HorizontalDivider()
                        item("Quit") { onQuitClicked() }
                        DropdownMenuItem(
                            text = { Text("Version ${BuildConfig.VERSION_NAME} · ${BuildConfig.GIT_SHA} · ${BuildConfig.BUILD_TIME}", style = MaterialTheme.typography.labelSmall) },
                            enabled = false, onClick = {},
                        )
                    }
                }
            },
        )
    }

    // ---------------------------------------------------------------- obsah podle stavu

    @Composable
    private fun Body(screen: Screen) {
        val space = Session.space
        when (screen) {
            Screen.NoPermission -> Hero(
                Icons.Default.Lock, "Allow file access",
                "LR Import Assistant needs “All files access” to save photos into Pictures/lria-inbox. It never writes to your card.",
            )
            Screen.NoCard -> {
                Hero(
                    Icons.Default.Search, "Insert a card",
                    "Connect a card reader with a camera card. The app detects it automatically.\n\n" +
                        "If the card is in the reader but not detected, unplug the reader from the phone and reconnect it.",
                )
                ReaderTile { Session.readerDiag = true }
                StorageCard(space)
                LastActivityTile()
            }
            is Screen.NeedAccess -> Hero(
                Icons.Default.Lock, "Allow access to the card",
                "Tap Grant access, then in the system picker choose the root of the card and tap “Use this folder”.",
            )
            is Screen.Problem -> {
                Hero(
                    if (screen.tone == Tone.Error) Icons.Default.Warning else Icons.Default.Info,
                    screen.title, screen.body, screen.tone,
                )
                ReaderTile { Session.readerDiag = true }
            }
            is Screen.Scanning -> {
                ScanningBody(screen.card)
                ReaderTile { Session.readerDiag = true }
            }
            is Screen.Ready -> ReadyBody(screen, space)
            is Screen.Importing -> {
                ImportingBody(screen.progress, space)
                if (!Session.importingPhone) ReaderTile(compact = true) { Session.readerDiag = true }
            }
            is Screen.Finished -> FinishedBody(screen.result)
        }
    }

    /** Poslední aktivita z logu (přežije i zavření appky); klepnutím se otevřou Logs. */
    @Composable
    private fun LastActivityTile() {
        val result = ImportState.progress?.result
        var last by remember { mutableStateOf<SqliteImportLog.Activity?>(null) }
        // Znovu se načte i po zavření oken, která mění log (mazání dávek).
        androidx.compose.runtime.LaunchedEffect(result?.finishedAt, Session.cleanupInbox, Session.phoneSelection, Session.logs == null) {
            last = withContext(Dispatchers.IO) { SqliteImportLog.get(this@MainActivity).lastActivity() }
        }
        val a = last ?: return
        // Čerstvý výsledek z této relace má bohatší souhrn (duplicity, důvod ukončení) než log.
        val fresh = result?.takeIf { !a.deleted && it.test == null && it.finishedAt >= a.time - 1_000 }
        val source = when {
            a.deleted -> "Inbox"
            a.cardUuid == PhoneSource.UUID -> PhoneSource.LABEL
            else -> Fmt.cardLabel(cardDisplayName(a.cardUuid, fresh?.cardName), a.cardUuid)
        }
        val summary = if (a.deleted) "Deleted batch · ${a.note.orEmpty()}" else fresh?.summaryLine() ?: buildString {
            append("Copied ${a.copied} (${Bytes.format(a.bytes)})")
            if (a.errors > 0) append(", ${a.errors} errors")
        }
        Card(onClick = { logs = LogStatus.ALL }, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Last activity", style = MaterialTheme.typography.titleSmall)
                Text(source, style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.bodyMedium)
                Text(
                    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(java.util.Date(a.time)) +
                        (a.batch?.let { " · Pictures/lria-inbox/$it" } ?: ""),
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Tap to open the logs", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }

    @Composable
    private fun ScanningBody(card: CardStatus.Found?) {
        val b = busy
        val step = if (b != null && b.total > 0) "Step 2 of 2: reading photo details" else "Step 1 of 2: looking for files"
        Hero(Icons.Default.Refresh, "Reading card…", "$step. Nothing is written to the card.") {
            if (card != null) {
                CardLabelRow(
                    Fmt.cardLabel(cardDisplayName(card.uuid, card.name), card.uuid),
                    onEdit = { Session.renameTarget = card.uuid },
                )
            }
            if (b != null && b.total > 0) {
                Text("${Fmt.num(b.done)} / ${Fmt.num(b.total)}", style = MaterialTheme.typography.displaySmall)
                ThickProgress(b.done.toFloat() / b.total, "Reading metadata, ${b.done * 100 / b.total} percent")
            } else {
                Text(b?.text ?: "Looking for files…", style = MaterialTheme.typography.bodyMedium)
                ThickProgress(null, "Looking for files")
            }
        }
    }

    /**
     * Pořadí: kompaktní hlavička, vše co blokuje Save (nový model, soubory bez modelu, varování), známé modely,
     * rozsah dnů a nakonec místo v telefonu. Zapamatované volby jsou nahoře, aby se nedostaly pod okraj obrazovky.
     */
    @Composable
    private fun ReadyBody(s: Screen.Ready, space: StorageSpace) {
        val prep = s.prep
        val sel = selected(prep)
        val status = saveStatus(prep, sel)
        // Už uložené soubory se přeskočí, místo se proto počítá jen pro nové.
        val total = status?.newBytes ?: sel.sumOf { it.key.size }
        val tight = total > space.free
        // Zelený panel jen když je uložená celá karta; při nedostatku místa jantarový, jinak neutrální.
        CompactHero(
            when {
                tight -> Icons.Default.Warning
                status?.everythingSaved == true -> Icons.Default.Check
                else -> Icons.Default.Info
            },
            status?.title() ?: "${Fmt.num(sel.size)} files · ${Bytes.format(total)}",
            when {
                tight -> Tone.Warning
                status?.everythingSaved == true -> Tone.Success
                else -> Tone.Neutral
            },
            above = {
                CardLabelRow(
                    Fmt.cardLabel(cardDisplayName(prep.cardUuid, s.card.name), prep.cardUuid),
                    onEdit = { Session.renameTarget = prep.cardUuid },
                )
            },
        ) {
            (status?.details() ?: listOf("Checking what is already saved…")).forEach {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            if (status == null) ThickProgress(null, "Checking what is already saved")
            if (tight) Text("Not enough free space for the new files.", style = MaterialTheme.typography.bodyMedium)
            ReaderWarningLine { Session.readerDiag = true }
        }

        val byModel = sel.groupBy { it.value.model }
        val models = byModel.filterKeys { it != null }.toSortedMap(compareBy { it })
        // 1) co blokuje Save: nové modely se slugem, soubory bez modelu, upozornění
        models.filterKeys { slugStore.slugFor(it!!) == null }.forEach { (m, e) -> ModelCard(m!!, e) }
        byModel[null]?.let { entries ->
            Banner("No camera model · ${Fmt.num(entries.size)} files · will be skipped", Tone.Error)
        }
        val noTime = sel.count { it.value.source == TimeSource.MTIME && it.value.readError == null }
        val unreadable = sel.count { it.value.readError != null }
        if (noTime > 0 || unreadable > 0) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Check before saving", style = MaterialTheme.typography.titleMedium)
                    if (noTime > 0) Banner("${Fmt.num(noTime)} files have no capture time. The file date will be used.", Tone.Warning)
                    if (unreadable > 0) Banner("${Fmt.num(unreadable)} files could not be read. They will not be imported.", Tone.Error)
                }
            }
        }
        if (prep.scan.ignored.isNotEmpty()) Banner(ignoredText(prep.scan.ignored.size, prep.scan.ignoredKinds), Tone.Warning)
        // 2) rozsah dnů, 3) známé modely, 4) záloha na Pi, 5) stav čtečky, 6) místo v telefonu
        RangeRow(prep)
        models.filterKeys { slugStore.slugFor(it!!) != null }.forEach { (m, e) -> ModelCard(m!!, e) }
        PiRow()
        ReaderTile(compact = true) { Session.readerDiag = true }
        StorageCard(space, adding = total, compact = true)
    }

    private fun ignoredText(count: Int, kinds: String) =
        "${Fmt.num(count)} ${if (count == 1) "file" else "files"} on the card cannot be saved by this app ($kinds). Copy them another way before you erase the card."

    private fun cardPlan(prep: Prepared): CardPlan {
        val inbox = InboxLocation.dir()
        return CardPlan.of(
            prep.scan.files, slugStore::slugFor, { prep.metas.getValue(it) }, ignored = prep.scan.ignored.size,
            onPhone = { batches, name, size -> batches.any { java.io.File(java.io.File(inbox, it), name).length() == size } },
            copiedIn = SqliteImportLog.get(this)::copiedIn,
        )
    }

    /** Stav uložení karty pro zvolené soubory; `null`, dokud se počítá. */
    private fun saveStatus(prep: Prepared, sel: List<Map.Entry<SourceFile, Metadata>>): CardSaveStatus? =
        Session.cardPlan?.takeIf { it.first === prep }?.second?.status(sel.map { it.key })

    /** Přepínač, zda novou dávku rovnou zařadit do zálohy na Raspberry Pi; volba se pamatuje. */
    @Composable
    private fun PiRow() {
        val prefs = remember { getSharedPreferences("settings", MODE_PRIVATE) }
        var on by remember { mutableStateOf(prefs.getBoolean(PREF_CARD_TO_PI, false)) }
        Row(
            Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch) {
                on = it
                prefs.edit().putBoolean(PREF_CARD_TO_PI, it).apply()
            }.padding(vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Back up to Raspberry Pi", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Marks the new batch for Syncthing.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = on, onCheckedChange = null)
        }
    }

    /** Ručně zvolené dny z okna s náhledy, pokud platí pro právě načtenou kartu; jinak `null`. */
    private fun activeDays(prep: Prepared): Set<java.time.LocalDate>? =
        Session.pickedDays?.takeIf { it.signature == prep.signature }?.days

    private fun selected(prep: Prepared): List<Map.Entry<SourceFile, Metadata>> {
        val days = activeDays(prep)
        return prep.metas.entries.filter { RangeFilter.keep(days, null, prep.leadTimes[it.key]) }
    }

    /** Které dny se uloží: všechny, nebo ručně zvolené v okně s náhledy (jako v importním okně Lightroomu). */
    @Composable
    private fun RangeRow(prep: Prepared) {
        val picked = activeDays(prep)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("What to save", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ScopeButton("All days", selected = picked == null, modifier = Modifier.weight(1f)) { Session.pickedDays = null }
                // Otevře výběr dnů s náhledy; označené je, dokud platí ruční výběr.
                ScopeButton(picked?.let { RangeFilter.describeDays(it.size) } ?: "Choose days…", selected = picked != null, modifier = Modifier.weight(1f)) { Session.pickDays = true }
            }
        }
    }

    /** Přepínač rozsahu zálohy: zvolený je vyplněný se zaškrtnutím, druhý jen s okrajem. Zelená je vyhrazená pro stav „uloženo". */
    @Composable
    private fun ScopeButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
        if (selected) {
            val c = MaterialTheme.colorScheme
            Button(
                onClick = onClick, modifier = modifier,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = c.primaryContainer, contentColor = c.onPrimaryContainer),
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(label)
            }
        } else {
            OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
        }
    }

    @Composable
    private fun ModelCard(model: String, entries: List<Map.Entry<SourceFile, Metadata>>) {
        val videos = entries.count { Media.isVideo(it.key.extension) }
        val known = slugStore.slugFor(model)
        val typed = slugInputs[model].orEmpty()
        val preview = known ?: Slug.normalize(typed, Slug.MAX_LENGTH) ?: "a7c"
        val count = "${Fmt.num(entries.size)} files" + if (videos > 0) " · $videos videos" else ""
        Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            if (known != null) {
                // Známý model: jeden kompaktní řádek.
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(model, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("→ $known", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleSmall)
                    Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(model, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        // Pouhý štítek, ne tlačítko (čtečka obrazovky ho nemá ohlašovat jako ovladač).
                        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.small) {
                            Text(
                                "New model", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Text(count, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { slugInputs[model] = it },
                        singleLine = true,
                        label = { Text("Name tag (slug)") },
                        supportingText = { Text("Used in file names, e.g. 20260101_101500_0001_$preview.ARW") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        slugStore.knownSlugs().forEach { k ->
                            FilterChip(selected = Slug.normalize(typed, Slug.MAX_LENGTH) == k, onClick = { slugInputs[model] = k }, label = { Text(k) })
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ImportingBody(p: ImportProgress, space: StorageSpace) {
        when {
            p.waiting -> CardLost(p)
            p.breakUntil > 0 -> TestBreak(p)
            p.test -> Hero(Icons.Default.Refresh, "Test import: ${p.scenario?.title}", "Nothing is saved to the phone.") {
                Text("File ${Fmt.num(p.done)} of ${Fmt.num(p.total)} in this round", style = MaterialTheme.typography.titleMedium)
                ThickProgress(if (p.total > 0) p.done.toFloat() / p.total else null, "Test round progress")
                Text(
                    "Running ${Fmt.duration((System.currentTimeMillis() - p.copyStartedAt) / 1000)} · ${Bytes.format(p.bytesDone)} read",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    p.current, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                KeepUnlocked()
            }
            p.phase == Phase.COPYING -> {
                val pct = if (p.bytesTotal > 0) (p.bytesDone * 100 / p.bytesTotal).toInt() else 0
                Hero(Icons.Default.Refresh, "Copying", null) {
                    Text("$pct%", style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"))
                    ThickProgress(
                        if (p.bytesTotal > 0) p.bytesDone.toFloat() / p.bytesTotal else null,
                        "Copying, $pct percent",
                    )
                    Text("${Bytes.format(p.bytesDone)} of ${Bytes.format(p.bytesTotal)}", style = MaterialTheme.typography.bodyLarge)
                    Text("File ${Fmt.num(p.done)} of ${Fmt.num(p.total)}${transferRate(p)}", style = MaterialTheme.typography.bodyMedium)
                    Text("Each file is copied, then read ${CardVerify.READS - 1} more times to verify it.", style = MaterialTheme.typography.bodySmall)
                    Text(
                        p.current, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!Session.importingPhone) KeepUnlocked()
                StorageCard(space, adding = (p.bytesTotal - p.bytesDone).coerceAtLeast(0), addingNote = "when finished")
            }
            p.phase == Phase.INSPECTING -> Hero(Icons.Default.Refresh, "Looking for damaged files") {
                Text("${Fmt.num(p.done)} / ${Fmt.num(p.total)}", style = MaterialTheme.typography.titleMedium)
                ThickProgress(if (p.total > 0) p.done.toFloat() / p.total else null, "Looking for damaged files")
                Text(
                    "${Fmt.num(p.copied)} files are saved. This check reads them on the phone" +
                        if (Session.importingPhone) "." else ", so you can unplug the reader.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            else -> Hero(Icons.Default.Refresh, if (p.phase == Phase.CHECKING) "Checking duplicates…" else "Preparing…") {
                if (p.total > 0) {
                    Text("${Fmt.num(p.done)} / ${Fmt.num(p.total)}", style = MaterialTheme.typography.titleMedium)
                    ThickProgress(p.done.toFloat() / p.total, "Checking duplicates")
                } else ThickProgress(null, "Preparing")
                if (!Session.importingPhone) KeepUnlocked()
            }
        }
    }

    /** Proč nezamykat a jak šetřit displej. Jantarová je vyhrazená pro ztracenou kartu, tahle připomínka je neutrální. */
    @Composable
    private fun KeepUnlocked() {
        Banner(
            "Keep the reader plugged in, stay in this app and do not lock the phone: a locked phone cannot reconnect the card. " +
                "The screen turns black by itself after 1 minute to save power.",
            Tone.Neutral, action = { TextButton(onClick = { ScreenSaver.dimNow() }) { Text("Dim now") } },
        )
    }

    /** Pauza mezi dávkami testu. */
    @Composable
    private fun TestBreak(p: ImportProgress) {
        var now by remember { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(p.breakUntil) {
            while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1_000) }
        }
        Hero(Icons.Default.Refresh, "Break, the card is resting", "Keep the reader plugged in. Nothing is saved to the phone.") {
            Text("Reading continues in ${Fmt.duration(((p.breakUntil - now) / 1000).coerceAtLeast(0))}.", style = MaterialTheme.typography.bodyLarge)
            Text("${Bytes.format(p.bytesDone)} read so far", style = MaterialTheme.typography.bodyMedium)
            KeepUnlocked()
        }
    }

    /** Karta vypadla: import stojí a sám pokračuje, když se do vypršení času vrátí. */
    @Composable
    private fun CardLost(p: ImportProgress) {
        var now by remember { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(p.waitUntil) {
            while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1_000) }
        }
        val what = if (p.test) "test" else "import"
        Hero(
            Icons.Default.Warning,
            if (p.advice == RecoveryAdvice.RECONNECTING) "Card lost, reconnecting…" else "Card lost, $what paused",
            null, Tone.Warning,
        ) {
            Text(
                when (p.advice) {
                    RecoveryAdvice.RECONNECTING -> "The app is reconnecting the reader. You do not need to do anything, keep it plugged in."
                    RecoveryAdvice.UNLOCK -> "Unlock the phone. Android connects the card only when the phone is unlocked."
                    RecoveryAdvice.ALLOW_ACCESS -> "Allow access to the reader so the app can reconnect it, or unplug it and plug it in again."
                    RecoveryAdvice.REPLUG -> "1. Unlock the phone.\n2. Unplug the reader from the phone.\n3. Plug it in again and wait a few seconds."
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                "The $what continues by itself. Waiting ${Fmt.duration(((p.waitUntil - now) / 1000).coerceAtLeast(0))} more.",
                style = MaterialTheme.typography.bodyLarge,
            )
            if (p.advice == RecoveryAdvice.ALLOW_ACCESS) Button(onClick = { UsbPing.requestIfNeeded(this@MainActivity, force = true) }) { Text("Allow access") }
            if (p.phase == Phase.COPYING && !p.test) Text(
                if (p.copied == 1) "1 file is already safe on the phone." else "${Fmt.num(p.copied)} files are already safe on the phone.",
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }

    private fun transferRate(p: ImportProgress): String {
        val elapsed = (System.currentTimeMillis() - p.copyStartedAt) / 1000.0
        if (p.copyStartedAt == 0L || elapsed < 3 || p.bytesDone <= 0) return ""
        val rate = p.bytesDone / elapsed
        val left = ((p.bytesTotal - p.bytesDone) / rate).toLong()
        return " · %.0f MB/s · %s left".format(Locale.ROOT, rate / (1024 * 1024), Fmt.duration(left))
    }

    /** Je výsledek „v pořádku" (zelená, Done je hlavní tlačítko), nebo je potřeba něco zkontrolovat či zopakovat? */
    private fun isSuccess(r: ImportResult) = r.outcome == Outcome.DONE && r.errors == 0

    @Composable
    private fun FinishedBody(r: ImportResult) {
        r.test?.let { t ->
            Hero(
                if (t.ok) Icons.Default.Check else Icons.Default.Warning,
                if (t.ok) "Test finished without errors" else if (t.empty) "Test stopped" else "Test found problems",
                "${t.text()}.\nNothing was saved to the phone and nothing was written to the card. Details are in Reader diagnostics.",
                if (t.ok) Tone.Success else if (t.empty) Tone.Info else Tone.Warning,
            )
            return
        }
        when {
            // Kontrola obsahu něco našla: to je důležitější než jakékoli „hotovo".
            r.damaged > 0 ->
                Hero(Icons.Default.Warning, "Saved, but ${Fmt.num(r.damaged)} ${if (r.damaged == 1) "file looks" else "files look"} damaged",
                    "Do not erase the card. Open the result below and look at the pictures.", Tone.Warning)
            isSuccess(r) && r.checkNote != null ->
                Hero(Icons.Default.Info, "Saved, content not checked",
                    "${r.checkNote} Keep the card until you run Verify backup.", Tone.Info)
            // Zvolené dny jsou uložené, ale zbytek karty tenhle import nekontroloval: nesmí to vypadat jako hotová karta.
            !r.isPhone && isSuccess(r) && r.outOfRange > 0 ->
                Hero(Icons.Default.Check, "Selected days are saved",
                    "${Fmt.num(r.outOfRange)} files from other days were not part of this import. " +
                        "Before you erase the card, check the main screen. You can remove the card now.", Tone.Info)
            r.isPhone && isSuccess(r) && r.copied == 0 ->
                Hero(Icons.Default.Check, "Done", "Nothing new to save: everything in this range was already saved.", Tone.Success)
            r.isPhone && isSuccess(r) ->
                Hero(Icons.Default.Check, "Done", "Saved from the phone. The originals were not changed.", Tone.Success)
            // Na kartě zůstaly soubory, které appka neumí: nesmí to vypadat jako hotová karta.
            isSuccess(r) && r.ignored > 0 ->
                Hero(Icons.Default.Warning, "Done, but ${Fmt.num(r.ignored)} ${if (r.ignored == 1) "file was" else "files were"} not saved",
                    "The rest is saved and you can unplug the reader. Do not erase the card yet.", Tone.Warning)
            isSuccess(r) && r.copied == 0 && r.duplicates > 0 ->
                Hero(Icons.Default.Check, "Done", "Nothing new to save: all these files were copied before. You can unplug the reader.", Tone.Success)
            isSuccess(r) ->
                Hero(Icons.Default.Check, "Done",
                    "Every copied file was read ${CardVerify.READS} times and matched, and no damage was found. You can unplug the reader.\n" +
                        "Erase the card only when the photos are also in Lightroom or on the Raspberry Pi.", Tone.Success)
            r.outcome == Outcome.DONE && r.copied > 0 ->
                Hero(Icons.Default.Warning, "Done with ${r.errors} errors",
                    "Nothing was written to the card, so you can remove it. " + keepCard(r) + "Review the errors below.", Tone.Warning)
            r.outcome == Outcome.DONE ->
                Hero(Icons.Default.Warning, "Nothing was saved",
                    "${Fmt.num(r.errors)} files could not be saved. Nothing was written to the card, so you can remove it. " +
                        keepCard(r) + "Review the errors below.", Tone.Error)
            r.outcome == Outcome.STOPPED ->
                Hero(Icons.Default.Info, "Stopped · ${Fmt.num(r.copied)} of ${Fmt.num(r.toCopy)} copied",
                    "Tap Save the rest to continue. Nothing was written to the card, so you can also remove it.", Tone.Info)
            r.outcome == Outcome.NO_SPACE ->
                Hero(Icons.Default.Warning, "Phone storage is full",
                    "Need ${Bytes.format(r.bytesNeeded)}, free ${Bytes.format(r.bytesFree)}. Nothing was copied. " +
                        "Free up space and tap Try again.", Tone.Error)
            r.outcome == Outcome.CARD_PROBLEM ->
                Hero(Icons.Default.Warning, "Card not readable",
                    (if (r.copied == 0) "The app could not read the files from the card. "
                    else "Import stopped after ${Fmt.num(r.copied)} files. ") +
                        "The card may have been removed or the reader lost contact. Unplug the reader from the phone, " +
                        "reconnect it and tap Refresh; files already copied are skipped. " + keepCard(r), Tone.Error)
            r.outcome == Outcome.TIMEOUT ->
                Hero(Icons.Default.Info, "Stopped by the system",
                    "Android limits long background transfers. ${Fmt.num(r.copied)} files were copied. " +
                        "Tap Save the rest to continue; copied files are skipped.", Tone.Info)
            else -> Hero(Icons.Default.Warning, "Something went wrong", r.message ?: "Unknown error", Tone.Error)
        }
        if (r.outcome == Outcome.DONE || r.outcome == Outcome.STOPPED || r.outcome == Outcome.CARD_PROBLEM || r.outcome == Outcome.TIMEOUT) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile(r.copied, "Copied", Tone.Neutral, Modifier.weight(1f).fillMaxHeight())
                StatTile(r.duplicates, "Skipped", Tone.Neutral, Modifier.weight(1f).fillMaxHeight())
                StatTile(
                    r.errors, "Errors", if (r.errors > 0) Tone.Error else Tone.Neutral, Modifier.weight(1f).fillMaxHeight(),
                    onClick = if (r.errors > 0) ({ logs = LogStatus.ERRORS }) else null,
                )
            }
        }
        // Chyby musí jít otevřít vždycky, i když se příčina prvního souboru nezná.
        if (r.errors > 0) {
            Banner(r.firstProblem?.replace("reading from the card failed: ", "") ?: "${Fmt.num(r.errors)} files were not saved.", Tone.Error, action = {
                TextButton(onClick = { logs = LogStatus.ERRORS }) { Text("View errors") }
            })
        }
        if (r.damaged > 0) Banner(
            "The list icon next to this batch in Verify backup opens the result.", Tone.Warning,
            action = { TextButton(onClick = { Session.verifyBackup = true }) { Text("Verify backup") } },
        )
        if (r.badReads > 0) Banner(
            "The reader returned wrong data ${if (r.badReads == 1) "once" else "${Fmt.num(r.badReads)} times"}. " +
                "It was read again until ${CardVerify.READS} reads agreed.",
            Tone.Warning, action = { TextButton(onClick = { Session.readerDiag = true }) { Text("Details") } },
        )
        if (r.losses > 0) Banner(
            "The card was lost ${if (r.losses == 1) "once" else "${Fmt.num(r.losses)} times"} and came back. Interrupted files were started again from the beginning.",
            Tone.Neutral, action = { TextButton(onClick = { Session.readerDiag = true }) { Text("Details") } },
        )
        if (r.ignored > 0) Banner(ignoredText(r.ignored, r.ignoredKinds), Tone.Warning)
        r.piProblem?.let {
            Banner("The batch was not marked for the Raspberry Pi: $it", Tone.Warning, action = {
                TextButton(onClick = { Session.remoteBackup = true }) { Text("Mark it") }
            })
        }
        // Místo v telefonu se ukáže jen tam, kde je to příčina problému.
        if (r.outcome == Outcome.NO_SPACE) StorageCard(Session.space)
        r.speed?.let {
            Text("Speed: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        r.batch?.let {
            Text("Saved to Pictures/lria-inbox/$it", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        if (r.markedForPi) Text(
            "Marked for backup to Raspberry Pi. Syncthing sends it when it is running and connected.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (r.outOfRange > 0 && !isSuccess(r)) {
            Text(
                "${Fmt.num(r.outOfRange)} files outside the selected date range were left " + (if (r.isPhone) "untouched." else "on the card."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    // ---------------------------------------------------------------- spodní lišta (hlavní akce)

    @Composable
    private fun BottomBar(screen: Screen) {
        // Nízká obrazovka (telefon na šířku): bez pomocného řádku a tlačítka vedle sebe, ať lišta nesežere polovinu displeje.
        val short = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
        val big = Modifier.fillMaxWidth().height(if (short) 56.dp else 64.dp)
        ActionBar {
            // Mimo čtení karty by jinak nebylo vidět, že appka pracuje („Checking the card…“, soubory z telefonu).
            busy?.takeIf { screen !is Screen.Scanning }?.let {
                Text(it.text, style = MaterialTheme.typography.labelMedium)
                ThickProgress(null, it.text)
            }
            when (screen) {
                Screen.NoPermission -> Button(onClick = ::openPermissionSettings, modifier = big) { Text("Open settings") }
                Screen.NoCard -> {
                    FilledTonalButton(onClick = ::pickFromGallery, modifier = big) { Text("Import from phone") }
                    if (!short) TextButton(onClick = { refresh(manual = true) }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Look for the card again") }
                }
                is Screen.Problem -> FilledTonalButton(onClick = { refresh(manual = true) }, modifier = big) { Text("Refresh") }
                is Screen.NeedAccess -> screen.volumes.forEach { v ->
                    if (screen.volumes.size > 1) Text("Card ${v.uuid}", style = MaterialTheme.typography.labelMedium)
                    Button(onClick = { requestAccess(v) }, modifier = big) { Text("Grant access") }
                }
                is Screen.Scanning -> Button(onClick = {}, enabled = false, modifier = big) { Text("Reading card…") }
                is Screen.Ready -> {
                    val unresolved = unresolvedModels(screen.prep)
                    val sel = selected(screen.prep)
                    // Jedna až dvě řádky s minimální výškou, aby tlačítko neskákalo a při velkém písmu se nic neořízlo.
                    val helper = when {
                        sel.isEmpty() -> "No files in the selected date range."
                        unresolved.isNotEmpty() -> "Enter a name tag for ${unresolved.first()} to continue."
                        else -> "Saves to Pictures/lria-inbox · the card stays read-only"
                    }
                    if (!short || sel.isEmpty() || unresolved.isNotEmpty()) {
                        Text(
                            helper, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.heightIn(min = 20.dp),
                        )
                    }
                    val status = saveStatus(screen.prep, sel)
                    val enabled = unresolved.isEmpty() && sel.isNotEmpty() && busy == null
                    val label = status?.saveLabel() ?: "Save"
                    // Když není nic nového, jde vedle kontroly i uložit znovu (zvolené dny, nebo vše); nejdřív se potvrdí počet.
                    if (status != null && status.newFiles == 0 && sel.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val half = big.weight(1f)
                            Button(onClick = { onSaveClicked(force = false) }, enabled = enabled, modifier = half) { Text(label) }
                            OutlinedButton(onClick = { confirmForce = true }, enabled = enabled, modifier = half) { Text("Save again") }
                        }
                    } else Button(onClick = { onSaveClicked(force = false) }, enabled = enabled, modifier = big) { Text(label) }
                }
                is Screen.Importing -> {
                    if (screen.progress.phase == Phase.INSPECTING) {
                        OutlinedButton(onClick = { ImportState.skipCheck = true }, modifier = big) { Text("Skip the check") }
                    } else if (ImportState.stopRequested) {
                        Text(
                            "Finishing the current file…", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.heightIn(min = 20.dp),
                        )
                        OutlinedButton(onClick = {}, enabled = false, modifier = big) { Text("Stopping…") }
                    } else {
                        OutlinedButton(onClick = { ImportState.stopRequested = true }, modifier = big) {
                            Text("Stop", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                is Screen.Finished -> {
                    val r = screen.result
                    val actions = finishedActions(r) { Session.dismissedResultAt = r.finishedAt }
                    // Hlavní tlačítko a případně jedno vedlejší; na nízké obrazovce vedle sebe.
                    if (short) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            actions.forEachIndexed { i, (label, act) ->
                                val m = Modifier.weight(1f).height(48.dp)
                                if (i == 0) Button(onClick = act, modifier = m) { Text(label) } else OutlinedButton(onClick = act, modifier = m) { Text(label) }
                            }
                        }
                    } else actions.forEachIndexed { i, (label, act) ->
                        if (i == 0) Button(onClick = act, modifier = big) { Text(label) }
                        else OutlinedButton(onClick = act, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text(label) }
                    }
                }
            }
        }
    }

    /** Tlačítka obrazovky „Finished", první je hlavní. Zopakování rovnou znovu spustí import; už uložené soubory se přeskočí. */
    private fun finishedActions(r: ImportResult, dismiss: () -> Unit): List<Pair<String, () -> Unit>> {
        val done = "Done" to dismiss
        val again: () -> Unit = { dismiss(); repeatImport(r) }
        return when {
            r.outcome == Outcome.CARD_PROBLEM -> listOf("Refresh" to { refresh(manual = true) }, done)
            r.test != null || isSuccess(r) -> listOf(done)
            // Úplný backup log nebere v úvahu, takže zopakování znamená všechno znovu.
            r.force -> listOf("Save again" to again, done)
            r.outcome == Outcome.STOPPED || r.outcome == Outcome.TIMEOUT -> listOf("Save the rest" to again, done)
            r.outcome == Outcome.NO_SPACE -> listOf("Try again" to again, done)
            else -> listOf("Retry" to again, done)
        }
    }

    private fun repeatImport(r: ImportResult) {
        when {
            r.isPhone -> Session.lastPhonePlan?.let { startPhoneImport(it) }
            // Ve čtečce mezitím může být jiná karta; zopakovat import jde jen z té, které se výsledek týká.
            prepared?.cardUuid == r.cardUuid -> onSaveClicked(force = r.force)
            else -> refresh(manual = true)
        }
    }

    // ---------------------------------------------------------------- dialogy a spodní list

    @Composable
    private fun RenameCardDialog(uuid: String) {
        val current = Session.cardNames[uuid].orEmpty()
        var text by remember(uuid) { mutableStateOf(current) }
        val systemName = (state as? UiState.Ready)?.card.let { (it as? CardStatus.Found)?.name }
        AlertDialog(
            onDismissRequest = { Session.renameTarget = null },
            title = { Text("Rename card") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it.take(40) }, singleLine = true,
                        label = { Text("Card name") }, placeholder = { Text(systemName ?: "e.g. D750 card 1") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "The name is stored only on this phone. Nothing is ever written to the card.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clean = text.trim().take(40)
                    CardNames.set(this@MainActivity, uuid, clean)
                    if (clean.isEmpty()) Session.cardNames.remove(uuid) else Session.cardNames[uuid] = clean
                    Session.renameTarget = null
                }) { Text("Rename") }
            },
            dismissButton = { TextButton(onClick = { Session.renameTarget = null }) { Text("Cancel") } },
        )
    }

    /** Volba časového limitu zkoušky; volba hned zkoušku spustí. */
    @Composable
    private fun RepeatTestDialog() {
        var scenario by remember { mutableStateOf(TestScenario.READ_ONLY) }
        AlertDialog(
            onDismissRequest = { Session.repeatTestDialog = false },
            title = { Text("Test import") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "Reads the card over and over and checks every file. Nothing is saved to the inbox and nothing is written to the card.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TestScenario.entries.forEach { t ->
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = scenario == t, role = Role.RadioButton) { scenario = t }.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            RadioButton(selected = scenario == t, onClick = null)
                            Column(Modifier.weight(1f)) {
                                Text(t.title, style = MaterialTheme.typography.titleSmall)
                                Text(t.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Text("How long? You can stop it any time.", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        scenario.minutes.forEach { min ->
                            OutlinedButton(onClick = {
                                Session.repeatTestDialog = false
                                pendingTestMinutes = min
                                onSaveClicked(force = true, test = scenario)
                            }) { Text(when { min == 0 -> "Until I stop it"; min < 60 -> "$min min"; else -> "${min / 60} h" }) }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { Session.repeatTestDialog = false }) { Text("Cancel") } },
        )
    }

    @Composable
    private fun ConfirmSaveAll(prep: Prepared) {
        val sel = selected(prep)
        val total = sel.sumOf { it.key.size }
        AlertDialog(
            onDismissRequest = { confirmForce = false },
            title = {
                Text(if (sel.size == prep.metas.size) "Save all ${Fmt.num(sel.size)} files again?" else "Save ${Fmt.num(sel.size)} selected files again?")
            },
            text = {
                Text(
                    (if (sel.size == prep.metas.size) "Every file on the card" else "Only the files from the selected days, ${Fmt.num(sel.size)} of ${Fmt.num(prep.metas.size)},") +
                        " (${Bytes.format(total)}) will be copied into a new batch folder, even if saved before. Nothing is overwritten and nothing changes on the card."
                )
            },
            confirmButton = { TextButton(onClick = { confirmForce = false; onSaveClicked(force = true) }) { Text("Save ${Fmt.num(sel.size)} files") } },
            dismissButton = { TextButton(onClick = { confirmForce = false }) { Text("Cancel") } },
        )
    }

    private fun unresolvedModels(prep: Prepared): List<String> =
        selected(prep).mapNotNull { it.value.model }.distinct().sorted()
            .filter { slugStore.slugFor(it) == null && Slug.normalize(slugInputs[it].orEmpty(), Slug.MAX_LENGTH) == null }

    // ================================================================ logika

    /** Zahodí uložená metadata karty a načte ji od začátku. Log importu zůstává; kopírovat znovu umí „Save … files again". */
    private fun rereadCard() {
        val uuid = prepared?.cardUuid ?: return
        busy = Busy("Re-reading card…")
        thread {
            metadataCache().clear(uuid)
            runOnUiThread {
                clearCard()
                refresh(manual = true)
            }
        }
    }

    private fun onQuitClicked() {
        val running = ImportState.progress?.let { !it.finished } == true
        if (running) {
            // Dokončí se rozpracovaný soubor, pak se import zastaví a appka se zavře.
            quitAfterStop = true
            ImportState.stopRequested = true
            Toast.makeText(this, "The import will stop after the current file.", Toast.LENGTH_LONG).show()
        } else {
            quitNow()
        }
    }

    private fun quitNow() {
        quitAfterStop = false
        Toast.makeText(this, "Nothing is being copied.", Toast.LENGTH_LONG).show()
        finishAndRemoveTask()
    }

    // ---------------------------------------------------------------- životní cyklus a načítání karty

    // Při návratu do appky (jiná appka, zámek obrazovky) se karta znovu nečte, pokud se nic nezměnilo;
    // jinak by se zahodila už přečtená metadata.
    override fun onUserInteraction() {
        super.onUserInteraction()
        ScreenSaver.touched()
    }

    override fun onResume() {
        super.onResume()
        ScreenSaver.touched()
        // Dialog USB přístupu se zobrazí jen v popředí; ze služby na pozadí by se neukázal. Ptá se se jednou za připojení čtečky.
        UsbPing.requestIfNeeded(this)
        if (needsRefresh()) refresh()
    }

    private fun needsRefresh(): Boolean {
        if (!Environment.isExternalStorageManager()) return true
        // Během importu si appka bere čtečku pro sebe a svazek karty mizí; to se jako změna karty nebere.
        if (ImportState.progress?.let { !it.finished } == true) return false
        if (state !is UiState.Ready) return true
        val shown = Session.volumeUuids ?: return true
        return VolumeFinder.removable(this).map { it.uuid }.toSet() != shown
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val delayedRefresh = Runnable {
        if (Environment.isExternalStorageManager() && ImportState.progress?.let { !it.finished } != true) refresh()
    }

    // Karta po zasunutí prochází stavy (kontrola, připojení); na změnu stavu appka sama načte kartu znovu.
    private val storageCallback = object : android.os.storage.StorageManager.StorageVolumeCallback() {
        override fun onStateChanged(volume: android.os.storage.StorageVolume) {
            handler.removeCallbacks(delayedRefresh)
            handler.postDelayed(delayedRefresh, 1000)
        }
    }

    /** Volné místo se obnovuje každé 2 s, dokud je appka vidět (kopírování i mazání souborů z jiných appek). */
    private val spaceTick = object : Runnable {
        override fun run() {
            Session.space = StorageSpace.of(InboxLocation.dir())
            handler.postDelayed(this, 2000)
        }
    }

    override fun onStart() {
        super.onStart()
        ScreenHold.appVisible = true
        if (DisconnectAlert.shouldAlert(ImportState.progress)) ReaderEvents.log(this, "app is in front again")
        getSystemService(android.os.storage.StorageManager::class.java)
            .registerStorageVolumeCallback(mainExecutor, storageCallback)
        handler.removeCallbacks(spaceTick)
        spaceTick.run()
        Session.returns++   // mezitím mohly soubory z inboxu zmizet (Lightroom, správce souborů)
    }

    override fun onStop() {
        super.onStop()
        ScreenHold.appVisible = false
        if (DisconnectAlert.shouldAlert(ImportState.progress)) ReaderEvents.log(this, "app is no longer in front")
        handler.removeCallbacks(spaceTick)
        handler.removeCallbacks(delayedRefresh)
        getSystemService(android.os.storage.StorageManager::class.java).unregisterStorageVolumeCallback(storageCallback)
    }

    /** [manual]: uživatel sám klepl na Refresh, takže se odklikne i starý výsledek importu. */
    private fun refresh(manual: Boolean = false, note: String? = null) {
        if (!Environment.isExternalStorageManager()) {
            state = UiState.NoPermission
            return
        }
        if (manual) ImportState.progress?.result?.let { Session.dismissedResultAt = it.finishedAt }
        val gen = ++generation
        state = UiState.Ready(CardStatus.Searching, note)
        busy = Busy("Looking for files…")

        // Čtení karty i práce se složkou lria-inbox mohou trvat, proto mimo hlavní vlákno.
        thread {
            var notice: String? = note
            try {
                notice = listOfNotNull(note, prepareInbox()).joinToString("\n").ifEmpty { null }
                refreshBody(gen, notice)
            } catch (e: Throwable) {
                publish(gen, CardStatus.Error("${e.javaClass.simpleName}: ${e.message}"), notice)
            } finally {
                runOnUiThread { if (gen == generation) busy = null }
            }
        }
    }

    /** Přejmenuje starý `lr-inbox` na `Pictures/lria-inbox` a zajistí, že složka existuje; vrací upozornění pro uživatele. */
    private fun prepareInbox(): String? {
        val moved = when (val m = InboxLocation.migrateLegacy()) {
            is InboxLocation.Migration.Moved -> "Your existing lr-inbox folder was renamed to Pictures/lria-inbox."
            is InboxLocation.Migration.BothExist ->
                "An old lr-inbox folder still exists next to lria-inbox. It was left untouched."
            is InboxLocation.Migration.Failed -> "Could not move the old lr-inbox folder: ${m.reason}"
            InboxLocation.Migration.NotNeeded -> null
        }
        val ensured = when (val r = InboxFolder(InboxLocation.dir()).ensure()) {
            is InboxFolder.Status.Failed -> "Cannot use ${r.dir}: ${r.reason}"
            else -> null
        }
        InboxVisibility.apply(applicationContext)
        return listOfNotNull(moved, ensured).joinToString("\n").ifEmpty { null }
    }

    private fun refreshBody(gen: Int, notice: String?) {
        val volumes = VolumeFinder.removable(this)
        Session.volumeUuids = volumes.map { it.uuid }.toSet()
        // Výsledek importu patří ke kartě; když ve čtečce už není, obrazovka „Done" se odloží a ukáže se aktuální stav.
        ImportState.progress?.result?.let { r ->
            // Výsledek s chybami zůstane, dokud ho uživatel neodklepne nebo nevloží jinou kartu.
            val gone = r.cardUuid != null && !r.isPhone && r.cardUuid !in Session.volumeUuids.orEmpty()
            if (gone && (!r.needsAttention || volumes.isNotEmpty())) Session.dismissedResultAt = r.finishedAt
        }
        // Karta, ze které byl poslední sken, už ve čtečce není: zahodit ho hned.
        runOnUiThread { if (lastScanUuid != null && lastScanUuid !in volumes.map { it.uuid }) clearCard() }
        if (volumes.isEmpty()) {
            publish(gen, CardStatus.NoCard, notice)
            return
        }
        val needAccess = mutableListOf<RemovableVolume>()
        var other: CardStatus? = null
        var found: CardStatus.Found? = null
        val scannedOk = mutableSetOf<String>()
        for (v in volumes) {
            val tree = CardAccess.treeUri(this, v.uuid)
            if (tree == null) { needAccess += v; continue }
            val rootNode = DocumentNode.root(contentResolver, tree)
            val scan = try {
                CardScanner.scan(rootNode)
            } catch (e: Exception) {
                if (other == null) other = CardStatus.Error("${e.javaClass.simpleName}: ${e.message} (volume state: ${v.state})")
                continue
            }
            if (scan == null) {
                if (other == null) other = CardStatus.NotCamera(v.uuid, rootNode.children().isEmpty())
                continue
            }
            scannedOk += v.uuid
            val f = CardStatus.Found(v.uuid, scan.files.size, name = v.volume.getDescription(this))
            found = f
            publish(gen, f, notice)
            // Stejná karta se stejným obsahem: ponech už připravený import (i slugy).
            val keep = prepared?.let { it.cardUuid == v.uuid && it.signature == scan.signature() } == true
            if (!keep) {
                runOnUiThread { lastScan = scan; lastScanUuid = v.uuid; prepared = null; cacheInfo = "" }
                // Metadata se berou z uložených údajů; čte se jen nové nebo změněné.
                prepareBlocking(scan, v.uuid, fresh = false)
            }
        }
        if (found == null) {
            publish(gen, if (needAccess.isNotEmpty()) CardStatus.NeedAccess(needAccess) else other ?: CardStatus.NoCard, notice)
        }
        // Karta, ze které byl sken, se už nepodařilo načíst (bez přístupu, vyčištěná, jiný obsah).
        runOnUiThread {
            if (gen == generation && lastScanUuid != null && lastScanUuid !in scannedOk) clearCard()
        }
    }

    /** Zahodí sken a přípravu importu staré karty. */
    private fun clearCard() {
        lastScan = null
        lastScanUuid = null
        prepared = null
        cacheInfo = ""
    }

    private fun publish(gen: Int, card: CardStatus, notice: String?) {
        runOnUiThread { if (gen == generation) state = UiState.Ready(card, notice) }
    }

    private fun metadataCache() = MetadataCache(java.io.File(filesDir, "meta-cache"))

    private fun prepareBlocking(scan: CardScan, uuid: String, fresh: Boolean) {
        busy = Busy("Reading metadata…")
        try {
            val cache = metadataCache()
            if (fresh) cache.clear(uuid)
            val r = CachedMetadata.readAll(uuid, scan.files, cache, onProgress = { done, total ->
                if (done % 10 == 0 || done == total) busy = Busy("Reading new files…", done, total)
            })
            val metas = VideoModels.resolve(r.metas)
            runOnUiThread {
                if (lastScan === scan) {
                    prepared = Prepared(uuid, scan, metas, scan.signature())
                    cacheInfo = if (r.read == 0) "Card data loaded from memory."
                    else "${Fmt.num(r.reused)} from memory, ${Fmt.num(r.read)} newly read."
                }
            }
        } catch (e: Throwable) {
            runOnUiThread { cacheInfo = "Reading metadata failed: ${e.javaClass.simpleName}: ${e.message}" }
        } finally {
            busy = null
        }
    }

    // ---------------------------------------------------------------- uložení

    private fun onSaveClicked(force: Boolean, test: TestScenario? = null) {
        pendingForce = force
        pendingTest = test
        val prep = prepared ?: return
        // Karta mohla mezitím zmizet (vyjmutá, čtečka ztratila spojení) a v paměti zůstala stará příprava.
        busy = Busy("Checking the card…")
        thread {
            val reachable = try { prep.scan.root.children().isNotEmpty() } catch (e: Exception) { false }
            runOnUiThread {
                busy = null
                if (!reachable) {
                    clearCard()
                    Session.volumeUuids = null   // další návrat do appky načte kartu znovu
                    state = UiState.Ready(
                        CardStatus.Error("The card is no longer available (removed, or the reader lost contact)."),
                    )
                } else if (android.os.Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)   // po odpovědi se import spustí
                } else {
                    startImport()
                }
            }
        }
    }

    // ---------------------------------------------------------------- výběr z telefonu (Galerie)

    private val pickMedia = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) handlePicked(PhonePicker.urisOf(r.data))
    }

    /** Otevře výběr fotek a videí s více položkami; přednost má Samsung Galerie, jinak systémový výběr. */
    private fun pickFromGallery() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        try {
            pickMedia.launch(Intent(intent).setPackage(SAMSUNG_GALLERY))
        } catch (_: android.content.ActivityNotFoundException) {
            pickMedia.launch(Intent.createChooser(intent, "Choose photos and videos"))
        }
    }

    /** Převede vybrané adresy na soubory (mimo hlavní vlákno) a ukáže souhrn před uložením. */
    private fun handlePicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        busy = Busy("Reading selected files…")
        thread {
            try {
                val sel = PhonePicker.resolve(this, uris)
                runOnUiThread { Session.phoneSelection = sel }
            } catch (e: Throwable) {
                runOnUiThread { Toast.makeText(this, "Reading the selection failed: ${e.message}", Toast.LENGTH_LONG).show() }
            } finally {
                runOnUiThread { busy = null }
            }
        }
    }

    /** Uložení z telefonu: zapamatuje slug, případně vyžádá oprávnění k notifikacím a spustí službu. */
    private fun onPhoneSaveClicked(plan: PhonePlan, slugInput: String?) {
        if (slugInput != null && slugInput.isNotBlank()) slugStore.remember(android.os.Build.MODEL, slugInput)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            pendingPhone = plan
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startPhoneImport(plan)
        }
    }

    private fun startPhoneImport(plan: PhonePlan) {
        if (ImportState.progress?.let { !it.finished } == true) return
        Session.importingPhone = true
        Session.lastPhonePlan = plan
        ImportState.job = ImportJob(
            PhoneSource.UUID, plan.files, plan.metas,
            startedAt = System.currentTimeMillis(), cardName = PhoneSource.LABEL,
            markForPi = plan.markForPi,
        )
        ImportState.progress = ImportProgress(Phase.PREPARING)
        startForegroundService(Intent(this, ImportService::class.java))
    }

    private fun startImport() {
        if (ImportState.progress?.let { !it.finished } == true) return   // už běží
        Session.importingPhone = false
        val prep = prepared ?: return
        // Zapamatuj slugy zadané pro nové modely.
        slugInputs.forEach { (model, text) -> if (text.isNotBlank()) slugStore.remember(model, text) }
        ImportState.job = ImportJob(
            prep.cardUuid, prep.scan.files, prep.metas,
            startedAt = System.currentTimeMillis(), force = pendingForce, onlyDays = activeDays(prep),
            test = pendingTest,
            markForPi = pendingTest == null && getSharedPreferences("settings", MODE_PRIVATE).getBoolean(PREF_CARD_TO_PI, false), testLimitMinutes = pendingTestMinutes,
            ignored = prep.scan.ignored.size, ignoredKinds = prep.scan.ignoredKinds,
            cardName = VolumeFinder.removable(this).firstOrNull { it.uuid == prep.cardUuid }?.volume?.getDescription(this),
        )
        ImportState.progress = ImportProgress(Phase.PREPARING)
        startForegroundService(Intent(this, ImportService::class.java))
    }

    // ---------------------------------------------------------------- přístup ke kartě

    private var pendingVolume: RemovableVolume? = null

    private val pickTree = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val v = pendingVolume ?: return@registerForActivityResult
        val uri = result.data?.data
        if (uri == null) {
            refresh(note = "Card selection was cancelled.")
        } else if (CardAccess.grant(this, v.uuid, uri)) {
            refresh()
        } else {
            refresh(note = "That was not the card root. Try again.")
        }
    }

    private fun requestAccess(v: RemovableVolume) {
        pendingVolume = v
        pickTree.launch(v.volume.createOpenDocumentTreeIntent())
    }

    private fun openPermissionSettings() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName"),
            )
        )
    }
}
