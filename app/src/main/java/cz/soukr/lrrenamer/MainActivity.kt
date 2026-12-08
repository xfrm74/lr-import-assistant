package cz.soukr.lrrenamer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private var state by Session::state
    private var lastScan by Session::lastScan
    private var lastScanUuid by Session::lastScanUuid
    private var prepared by Session::prepared
    private var busy by Session::busy
    private var prepareInfo by Session::prepareInfo
    private var logText by Session::logText
    private var confirmForce by Session::confirmForce
    private var confirmForgetCard by Session::confirmForgetCard
    private var quitAfterStop by Session::quitAfterStop
    private val slugInputs: SnapshotStateMap<String, String> get() = Session.slugInputs

    /** Zahodí výsledky starších (pomalých) načtení, když mezitím proběhlo nové. */
    @Volatile private var generation = 0

    private val slugStore by lazy { SlugStore(PrefsStore(this)) }

    private var pendingForce = false

    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startImport() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.padding(20.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("LR Renamer", style = MaterialTheme.typography.headlineSmall)
                        when (val s = state) {
                            UiState.NoPermission -> {
                                Text("Appka potřebuje přístup ke všem souborům, aby mohla ukládat do složky lr-inbox.")
                                Button(onClick = ::openPermissionSettings) { Text("Povolit") }
                            }
                            is UiState.Ready -> ReadyContent(s)
                        }
                        Text(
                            "Verze ${BuildConfig.VERSION_NAME} · ${BuildConfig.GIT_SHA} · ${BuildConfig.BUILD_TIME}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- UI

    @Composable
    private fun ReadyContent(s: UiState.Ready) {
        val progress = ImportState.progress
        val importRunning = progress != null && !progress.finished
        val prep = prepared?.takeIf { it.scan === lastScan }

        Text(s.inbox, style = MaterialTheme.typography.labelMedium)

        CardBlock(s, prep)

        if (importRunning) {
            ImportProgressBlock(progress!!)
        } else {
            progress?.summary?.let { summary ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Poslední import", style = MaterialTheme.typography.titleMedium)
                        Text(summary)
                    }
                }
            }
            if (prep != null) Actions(prep)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { refresh() }, enabled = !importRunning) { Text("Obnovit") }
            TextButton(onClick = { toggleLog(errorsOnly = false) }) { Text("Log") }
            TextButton(onClick = { toggleLog(errorsOnly = true) }) { Text("Chyby") }
            TextButton(onClick = ::onQuitClicked) { Text("Ukončit") }
        }
        if (logText.isNotEmpty()) Text(logText, style = MaterialTheme.typography.bodySmall)

        // Po „Ukončit" během importu: až se import zastaví, appka se zavře.
        if (quitAfterStop && !importRunning) {
            androidx.compose.runtime.LaunchedEffect(Unit) { quitNow() }
        }
    }

    @Composable
    private fun CardBlock(s: UiState.Ready, prep: Prepared?) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s.cards.ifEmpty { "Karta" }, style = MaterialTheme.typography.titleMedium)
                busy?.let { b ->
                    Text(b.text, style = MaterialTheme.typography.bodyMedium)
                    if (b.total > 0) {
                        LinearProgressIndicator(progress = { b.done.toFloat() / b.total }, modifier = Modifier.fillMaxWidth())
                        Text("${b.done} / ${b.total}", style = MaterialTheme.typography.bodySmall)
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                s.needAccess.forEach { v ->
                    Button(onClick = { requestAccess(v) }) { Text("Povolit přístup ke kartě ${v.uuid}") }
                }
                if (prep != null) Summary(prep)
                if (prepareInfo.isNotEmpty()) Text(prepareInfo, style = MaterialTheme.typography.bodySmall)
                val importRunning = ImportState.progress?.let { !it.finished } == true
                if (lastScan != null && busy == null && !importRunning) {
                    Text("Nic se nezapisuje, kartu můžete odpojit.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    @Composable
    private fun Summary(prep: Prepared) {
        val byModel = prep.metas.entries.groupBy { it.value.model }.toSortedMap(compareBy { it ?: "" })
        byModel.forEach { (model, entries) ->
            val name = model ?: "Bez modelu v EXIF"
            val videos = entries.count { Media.isVideo(it.key.extension) }
            val count = "${entries.size} souborů" + if (videos > 0) ", z toho $videos videí" else ""
            val known = model?.let { slugStore.slugFor(it) }
            if (known != null) {
                Text("$name → $known · $count")
            } else if (model != null) {
                Text("$name · $count\nNový model, zadejte slug pro názvy souborů:")
                OutlinedTextField(
                    value = slugInputs[model].orEmpty(),
                    onValueChange = { slugInputs[model] = it },
                    singleLine = true,
                    label = { Text("slug") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    slugStore.knownSlugs().take(6).forEach { k ->
                        TextButton(onClick = { slugInputs[model] = k }) { Text(k) }
                    }
                }
            } else {
                Text("$name · $count\nPřeskočí se a zapíše do logu chyb.")
            }
        }
        val noTime = prep.metas.values.count { it.source == TimeSource.MTIME && it.readError == null }
        if (noTime > 0) Text("$noTime souborů nemá čas pořízení v metadatech, použije se datum souboru.", style = MaterialTheme.typography.bodySmall)
        val errors = prep.metas.values.count { it.readError != null }
        if (errors > 0) Text("U $errors souborů selhalo čtení metadat, ty se neimportují.", style = MaterialTheme.typography.bodySmall)
    }

    @Composable
    private fun Actions(prep: Prepared) {
        val unresolved = unresolvedModels(prep)
        Button(
            onClick = { onSaveClicked(force = false) },
            enabled = unresolved.isEmpty() && busy == null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Ulož") }
        if (unresolved.isNotEmpty()) Text("Doplňte slug u nových modelů.", style = MaterialTheme.typography.bodySmall)

        TextButton(onClick = { confirmForce = true }, enabled = unresolved.isEmpty() && busy == null) {
            Text("Ulož vše znovu (úplný backup)")
        }
        TextButton(onClick = { confirmForgetCard = true }, enabled = busy == null) { Text("Zapomeň kartu") }

        if (confirmForce) {
            val total = prep.scan.files.sumOf { it.size }
            AlertDialog(
                onDismissRequest = { confirmForce = false },
                title = { Text("Úplný backup?") },
                text = {
                    Text(
                        "Zkopíruje se všech ${prep.scan.files.size} souborů (${total / (1 shl 20)} MB) znovu do nové dávky, " +
                            "i když už jsou v logu. Nic se nepřepíše a na kartě se nic nemění."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { confirmForce = false; onSaveClicked(force = true) }) { Text("Zkopírovat vše") }
                },
                dismissButton = { TextButton(onClick = { confirmForce = false }) { Text("Zrušit") } },
            )
        }
        if (confirmForgetCard) {
            val n = SqliteImportLog.get(this).countCard(prep.cardUuid)
            AlertDialog(
                onDismissRequest = { confirmForgetCard = false },
                title = { Text("Zapomenout kartu?") },
                text = {
                    Text(
                        "Smaže se log importu této karty ($n záznamů) i uložené údaje o jejích souborech a karta se načte " +
                            "od začátku. Další „Ulož“ pak zkopíruje všechno znovu. Soubory v lr-inbox se nemažou. " +
                            "Nelze vrátit."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { confirmForgetCard = false; forgetCard(prep.cardUuid) }) { Text("Zapomenout") }
                },
                dismissButton = { TextButton(onClick = { confirmForgetCard = false }) { Text("Zrušit") } },
            )
        }
    }

    @Composable
    private fun ImportProgressBlock(p: ImportProgress) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(p.phase, style = MaterialTheme.typography.titleMedium)
                if (p.phase == "Kopíruji" && p.bytesTotal > 0) {
                    LinearProgressIndicator(
                        progress = { (p.bytesDone.toFloat() / p.bytesTotal).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Soubor ${p.done} z ${p.total}: ${p.current}")
                    Text(transferText(p), style = MaterialTheme.typography.bodySmall)
                } else if (p.total > 0) {
                    LinearProgressIndicator(
                        progress = { (p.done.toFloat() / p.total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("${p.done} / ${p.total}")
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (ImportState.stopRequested) {
                    Text("Zastavuji po dokončení aktuálního souboru…", style = MaterialTheme.typography.bodySmall)
                } else {
                    Button(onClick = { ImportState.stopRequested = true }) { Text("Zastavit") }
                }
            }
        }
    }

    private fun transferText(p: ImportProgress): String {
        val mb = 1024L * 1024
        val base = "${p.bytesDone / mb} / ${p.bytesTotal / mb} MB"
        val elapsed = (System.currentTimeMillis() - p.copyStartedAt) / 1000.0
        if (p.copyStartedAt == 0L || elapsed < 3 || p.bytesDone <= 0) return base
        val rate = p.bytesDone / elapsed
        val remaining = ((p.bytesTotal - p.bytesDone) / rate).toLong()
        return "$base · %.1f MB/s · zbývá %d:%02d".format(rate / mb, remaining / 60, remaining % 60)
    }

    private fun unresolvedModels(prep: Prepared): List<String> =
        prep.metas.values.mapNotNull { it.model }.distinct()
            .filter { slugStore.slugFor(it) == null && Slug.normalize(slugInputs[it].orEmpty()) == null }

    private fun toggleLog(errorsOnly: Boolean) {
        val title = if (errorsOnly) "Chyby" else "Log"
        if (logText.startsWith(title)) { logText = ""; return }
        val lines = SqliteImportLog.get(this).recent(40, errorsOnly)
        logText = "$title (posledních ${lines.size}):\n" + lines.joinToString("\n").ifEmpty { "nic" }
    }

    /** Zapomene kartu: smaže její log i uložená metadata a načte ji od začátku. */
    private fun forgetCard(uuid: String) {
        busy = Busy("Zapomínám kartu…")
        thread {
            val deleted = SqliteImportLog.get(this).deleteCard(uuid)
            metadataCache().clear(uuid)
            runOnUiThread {
                clearCard()
                logText = ""
                refresh("Karta zapomenuta (smazáno $deleted záznamů logu).")
            }
        }
    }

    private fun onQuitClicked() {
        val running = ImportState.progress?.let { !it.finished } == true
        if (running) {
            // Dokončí se rozpracovaný soubor, pak se import zastaví a appka se zavře.
            quitAfterStop = true
            ImportState.stopRequested = true
            android.widget.Toast.makeText(
                this, "Import se zastaví po dokončení aktuálního souboru.", android.widget.Toast.LENGTH_LONG,
            ).show()
        } else {
            quitNow()
        }
    }

    private fun quitNow() {
        quitAfterStop = false
        android.widget.Toast.makeText(this, "Nic se nezapisuje, kartu můžete odpojit.", android.widget.Toast.LENGTH_LONG).show()
        finishAndRemoveTask()
    }

    // ---------------------------------------------------------------- životní cyklus a načítání karty

    // Při návratu do appky (jiná appka, zámek obrazovky) se karta znovu nečte, pokud se nic nezměnilo;
    // jinak by se zahodila už přečtená metadata.
    override fun onResume() {
        super.onResume()
        if (needsRefresh()) refresh()
    }

    private fun needsRefresh(): Boolean {
        if (!Environment.isExternalStorageManager()) return true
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

    override fun onStart() {
        super.onStart()
        getSystemService(android.os.storage.StorageManager::class.java)
            .registerStorageVolumeCallback(mainExecutor, storageCallback)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(delayedRefresh)
        getSystemService(android.os.storage.StorageManager::class.java).unregisterStorageVolumeCallback(storageCallback)
    }

    private fun refresh(note: String? = null) {
        if (!Environment.isExternalStorageManager()) {
            state = UiState.NoPermission
            return
        }
        val root = File(Environment.getExternalStorageDirectory(), InboxFolder.NAME)
        val inbox = when (val r = InboxFolder(root).ensure()) {
            is InboxFolder.Status.Existed, is InboxFolder.Status.Created -> "Ukládá se do ${r.dir}"
            is InboxFolder.Status.Failed -> "Chyba: ${r.reason} (${r.dir})"
        } + (note?.let { "\n$it" } ?: "")
        val gen = ++generation
        state = UiState.Ready(inbox, "", emptyList())
        busy = Busy("Hledám kartu…")

        // Čtení karty může trvat (stovky souborů přes USB), proto mimo hlavní vlákno.
        thread {
            try {
                refreshBody(gen, inbox)
            } catch (e: Throwable) {
                publish(gen, inbox, "Chyba při načítání: ${e.javaClass.simpleName}: ${e.message}", emptyList())
            } finally {
                runOnUiThread { if (gen == generation) busy = null }
            }
        }
    }

    private fun refreshBody(gen: Int, inbox: String) {
        val volumes = VolumeFinder.removable(this)
        Session.volumeUuids = volumes.map { it.uuid }.toSet()
        // Karta, ze které byl poslední sken, už ve čtečce není: zahodit ho hned.
        runOnUiThread { if (lastScanUuid != null && lastScanUuid !in volumes.map { it.uuid }) clearCard() }
        if (volumes.isEmpty()) {
            publish(gen, inbox, "Žádná výměnná karta", emptyList())
            return
        }
        val lines = mutableListOf<String>()
        val needAccess = mutableListOf<RemovableVolume>()
        val scannedOk = mutableSetOf<String>()
        for (v in volumes) {
            val tree = CardAccess.treeUri(this, v.uuid)
            if (tree == null) {
                needAccess += v
                lines += "Karta ${v.uuid}: appka zatím nemá přístup. Klepněte na tlačítko a v systémovém výběru " +
                    "potvrďte „Použít tuto složku“ přímo v kořeni karty.\n$HINT"
                publish(gen, inbox, lines.joinToString("\n\n"), needAccess)
                continue
            }
            val rootNode = DocumentNode.root(contentResolver, tree)
            val scan = try {
                CardScanner.scan(rootNode)
            } catch (e: Exception) {
                lines += "Karta ${v.uuid}: chyba při čtení: ${e.message}"
                publish(gen, inbox, lines.joinToString("\n\n"), needAccess)
                continue
            }
            if (scan == null) {
                lines += "Karta ${v.uuid}: " +
                    if (rootNode.children().isEmpty()) "je prázdná nebo už ve čtečce není.\n$HINT"
                    else "není z fotoaparátu."
                publish(gen, inbox, lines.joinToString("\n\n"), needAccess)
                continue
            }
            scannedOk += v.uuid
            lines += "Karta ${v.uuid} · ${scan.files.size} souborů"
            publish(gen, inbox, lines.joinToString("\n\n"), needAccess)
            // Stejná karta se stejným obsahem: ponech už připravený import (i slugy).
            val keep = prepared?.let { it.cardUuid == v.uuid && it.signature == scan.signature() } == true
            if (!keep) {
                runOnUiThread { lastScan = scan; lastScanUuid = v.uuid; prepared = null; prepareInfo = "" }
                // Metadata se berou z uložených údajů; čte se jen nové nebo změněné.
                prepareBlocking(scan, v.uuid, fresh = false)
            }
        }
        // Karta, ze které byl sken, se už nepodařilo načíst (bez přístupu, vyčištěná, jiný obsah).
        runOnUiThread {
            if (gen == generation && lastScanUuid != null && lastScanUuid !in scannedOk) clearCard()
        }
    }

    private val HINT =
        "Pokud v čtečce karta už není nebo jste ji vyměnili, odpojte čtečku od telefonu a zapojte ji znovu: " +
            "Android jinak drží starý svazek."

    /** Zahodí sken a přípravu importu staré karty. */
    private fun clearCard() {
        lastScan = null
        lastScanUuid = null
        prepared = null
        prepareInfo = ""
    }

    private fun publish(gen: Int, inbox: String, cards: String, needAccess: List<RemovableVolume>) {
        val snapshot = needAccess.toList()
        runOnUiThread {
            if (gen == generation) state = UiState.Ready(inbox, cards, snapshot)
        }
    }

    private fun metadataCache() = MetadataCache(File(filesDir, "meta-cache"))

    /** Znovu připraví import; [fresh] nejdřív smaže uložená metadata karty. */
    private fun prepare(scan: CardScan, fresh: Boolean) {
        val uuid = lastScanUuid ?: return
        thread { prepareBlocking(scan, uuid, fresh) }
    }

    private fun prepareBlocking(scan: CardScan, uuid: String, fresh: Boolean) {
        busy = Busy("Čtu metadata souborů…")
        try {
            val cache = metadataCache()
            if (fresh) cache.clear(uuid)
            val r = CachedMetadata.readAll(uuid, scan.files, cache, onProgress = { done, total ->
                if (done % 10 == 0 || done == total) busy = Busy("Čtu nové soubory…", done, total)
            })
            val metas = VideoModels.resolve(r.metas)
            runOnUiThread {
                if (lastScan === scan) {
                    prepared = Prepared(uuid, scan, metas, scan.signature())
                    prepareInfo = if (r.read == 0) "Údaje karty načteny z paměti."
                    else "Z paměti ${r.reused}, nově přečteno ${r.read} souborů."
                }
            }
        } catch (e: Throwable) {
            runOnUiThread { prepareInfo = "Čtení metadat selhalo: ${e.javaClass.simpleName}: ${e.message}" }
        } finally {
            busy = null
        }
    }

    // ---------------------------------------------------------------- uložení

    private fun onSaveClicked(force: Boolean) {
        pendingForce = force
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)   // po odpovědi se import spustí
        } else {
            startImport()
        }
    }

    private fun startImport() {
        if (ImportState.progress?.let { !it.finished } == true) return   // už běží
        val prep = prepared ?: return
        // Zapamatuj slugy zadané pro nové modely.
        slugInputs.forEach { (model, text) -> if (text.isNotBlank()) slugStore.remember(model, text) }
        ImportState.job = ImportJob(
            prep.cardUuid, prep.scan.files, prep.metas,
            startedAt = System.currentTimeMillis(), force = pendingForce,
        )
        ImportState.progress = ImportProgress("Připravuji")
        startForegroundService(Intent(this, ImportService::class.java))
    }

    // ---------------------------------------------------------------- přístup ke kartě

    private var pendingVolume: RemovableVolume? = null

    private val pickTree = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val v = pendingVolume ?: return@registerForActivityResult
        val uri = result.data?.data
        if (uri == null) {
            refresh("Výběr karty byl zrušen.")
        } else if (CardAccess.grant(this, v.uuid, uri)) {
            refresh()
        } else {
            refresh("Vybrali jste jinou složku než kořen karty ${v.uuid}. Zkuste to znovu.")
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
