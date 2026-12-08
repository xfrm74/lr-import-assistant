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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
    private var checkResult by Session::checkResult
    private var prepared by Session::prepared
    private var prepareText by Session::prepareText
    private var logText by Session::logText
    private var confirmForce by Session::confirmForce
    private val slugInputs: SnapshotStateMap<String, String> get() = Session.slugInputs

    /** Zahodí výsledky starších (pomalých) skenů, když mezitím proběhl nový. */
    @Volatile private var generation = 0

    private val slugStore by lazy { SlugStore(PrefsStore(this)) }

    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { startImport() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.padding(24.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            "LR Renamer ${BuildConfig.VERSION_NAME} · ${BuildConfig.GIT_SHA} · ${BuildConfig.BUILD_TIME}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                        when (val s = state) {
                            UiState.NoPermission -> {
                                Text("Appka potřebuje přístup ke všem souborům.")
                                Button(onClick = ::openPermissionSettings) { Text("Povolit") }
                            }
                            is UiState.Ready -> ReadyContent(s)
                        }
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun ReadyContent(s: UiState.Ready) {
        Text(s.message)
        s.needAccess.forEach { v ->
            Button(onClick = { requestAccess(v) }) { Text("Povolit přístup ke kartě ${v.uuid}") }
        }
        Button(onClick = { refresh() }) { Text("Obnovit") }
        val importRunning = ImportState.progress?.let { !it.finished } == true
        if (!Session.volumeUuids.isNullOrEmpty()) {
            Button(onClick = ::openEject, enabled = !importRunning) { Text("Odpojit kartu (eject)") }
            Text(
                if (importRunning) "Probíhá import, s odpojením počkejte, až skončí."
                else "Appka na kartu nezapisuje. Systémové odpojení provedete v nastavení úložiště.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            "Poslední načtení: ${Session.lastRefresh}\nSvazky v systému:\n${Session.volumesInfo}",
            style = MaterialTheme.typography.bodySmall,
        )

        val progress = ImportState.progress
        if (progress != null && !progress.finished) {
            ProgressContent(progress)
        } else {
            progress?.summary?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            lastScan?.let { scan -> ImportSection(scan) }
        }

        Button(onClick = { logText = SqliteImportLog(this).recent(40).joinToString("\n").ifEmpty { "Log je prázdný." } }) {
            Text("Zobrazit log importu")
        }
        if (logText.isNotEmpty()) Text(logText, style = MaterialTheme.typography.bodySmall)

        lastScan?.let { scan ->
            Button(onClick = { runCheck(scan) }) { Text("Přečíst všechny soubory (test)") }
        }
        if (checkResult.isNotEmpty()) Text(checkResult)
    }

    @androidx.compose.runtime.Composable
    private fun ProgressContent(p: ImportProgress) {
        Text("${p.phase}: ${p.done}/${p.total}" + if (p.current.isNotEmpty()) "\n${p.current}" else "")
        val fraction = when {
            p.bytesTotal > 0 -> p.bytesDone.toFloat() / p.bytesTotal
            p.total > 0 -> p.done.toFloat() / p.total
            else -> 0f
        }.coerceIn(0f, 1f)
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        if (p.bytesTotal > 0) Text("${p.bytesDone / (1 shl 20)} / ${p.bytesTotal / (1 shl 20)} MB")
        Button(onClick = { ImportState.cancelRequested = true }) { Text("Zrušit") }
    }

    @androidx.compose.runtime.Composable
    private fun ImportSection(scan: CardScan) {
        val prep = prepared
        if (prep == null || prep.scan !== scan) {
            Button(onClick = { prepare(scan) }) { Text("Připravit import") }
            if (prepareText.isNotEmpty()) Text(prepareText)
            return
        }
        if (prepareText.isNotEmpty()) Text(prepareText, style = MaterialTheme.typography.bodySmall)
        // Souhrn podle modelů; neznámé modely vyžadují slug.
        val photoModels = prep.metas.entries.groupBy { it.value.model }
        val videos = prep.metas.keys.count { Media.isVideo(it.extension) }
        Text("Připraveno: ${prep.scan.files.size} souborů, z toho videí $videos")
        var unresolved = 0
        photoModels.forEach { (model, entries) ->
            if (model == null) {
                Text("(bez modelu v EXIF): ${entries.size} souborů, nelze pojmenovat a přeskočí se")
                return@forEach
            }
            val known = slugStore.slugFor(model)
            if (known != null) {
                Text("$model → $known (${entries.size})")
            } else {
                val typed = Slug.normalize(slugInputs[model].orEmpty())
                if (typed == null) unresolved++
                Text("Nový model: $model (${entries.size} souborů). Zadejte slug:")
                OutlinedTextField(
                    value = slugInputs[model].orEmpty(),
                    onValueChange = { slugInputs[model] = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    slugStore.knownSlugs().take(6).forEach { k ->
                        TextButton(onClick = { slugInputs[model] = k }) { Text(k) }
                    }
                }
            }
        }
        val errors = prep.metas.values.count { it.readError != null }
        if (errors > 0) Text("Pozor: u $errors souborů selhalo čtení metadat, ty se neimportují.")
        Button(onClick = { onSaveClicked(force = false) }, enabled = unresolved == 0) { Text("Ulož (jen nové)") }
        TextButton(onClick = { confirmForce = true }, enabled = unresolved == 0) {
            Text("Ulož vše znovu (úplný backup, ignoruje log)")
        }
        TextButton(onClick = { prepare(scan, fresh = true) }) {
            Text("Vynutit nové čtení karty (rescan bez uložených údajů)")
        }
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
    }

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

    private fun refresh(note: String? = null) {
        if (!Environment.isExternalStorageManager()) {
            state = UiState.NoPermission
            return
        }
        val root = File(Environment.getExternalStorageDirectory(), InboxFolder.NAME)
        val inbox = when (val r = InboxFolder(root).ensure()) {
            is InboxFolder.Status.Existed -> "Složka existuje: ${r.dir}"
            is InboxFolder.Status.Created -> "Složka vytvořena: ${r.dir}"
            is InboxFolder.Status.Failed -> "Chyba: ${r.reason} (${r.dir})"
        }
        val header = listOfNotNull(inbox, note).joinToString("\n")
        val gen = ++generation
        state = UiState.Ready("$header\n\nHledám kartu…")

        // Čtení karty může trvat (stovky souborů přes USB), proto mimo hlavní vlákno.
        thread {
            try {
                refreshBody(gen, header)
            } catch (e: Throwable) {
                publish(gen, header, "Chyba při načítání: ${e.javaClass.simpleName}: ${e.message}", emptyList())
            }
        }
    }

    private fun refreshBody(gen: Int, header: String) {
            Session.volumesInfo = describeVolumes()
            Session.lastRefresh = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
            val volumes = VolumeFinder.removable(this)
            Session.volumeUuids = volumes.map { it.uuid }.toSet()
            // Karta, ze které byl poslední sken, už ve čtečce není: zahodit ho hned.
            runOnUiThread { if (lastScanUuid != null && lastScanUuid !in volumes.map { it.uuid }) clearCard() }
            if (volumes.isEmpty()) {
                publish(gen, header, "Žádná výměnná karta.", emptyList())
                return
            }
            val parts = mutableListOf<String>()
            val needAccess = mutableListOf<RemovableVolume>()
            val scannedOk = mutableSetOf<String>()
            for (v in volumes) {
                val tree = CardAccess.treeUri(this, v.uuid)
                if (tree == null) {
                    needAccess += v
                    parts += "Karta ${v.uuid}: appka zatím nemá přístup. Klepněte na tlačítko níže a v systémovém " +
                        "výběru potvrďte „Použít tuto složku“ přímo v kořeni karty.\n$HINT"
                    publish(gen, header, parts.joinToString("\n\n"), needAccess)
                    continue
                }
                val rootNode = DocumentNode.root(contentResolver, tree)
                val t0 = System.nanoTime()
                val scan = try {
                    CardScanner.scan(rootNode)
                } catch (e: Exception) {
                    parts += "Karta ${v.uuid}: chyba při čtení: ${e.message}"
                    publish(gen, header, parts.joinToString("\n\n"), needAccess)
                    continue
                }
                if (scan == null) {
                    val empty = rootNode.children().isEmpty()
                    parts += "Karta ${v.uuid}: " + (if (empty) "je prázdná nebo už ve čtečce není.\n$HINT"
                        else "není z fotoaparátu") + "\n${diagnose(rootNode)}"
                    publish(gen, header, parts.joinToString("\n\n"), needAccess)
                } else {
                    scannedOk += v.uuid
                    // Stejná karta se stejným obsahem: ponech už připravený import (i slugy).
                    val keep = prepared?.let { it.cardUuid == v.uuid && it.signature == scan.signature() } == true
                    if (!keep) runOnUiThread { lastScan = scan; lastScanUuid = v.uuid; prepared = null; prepareText = "" }
                    val tList = (System.nanoTime() - t0) / 1_000_000
                    parts += "Karta ${v.uuid}: ${scan.files.size} souborů (seznam ${tList} ms), čtu ukázky…"
                    publish(gen, header, parts.joinToString("\n\n"), needAccess)
                    val t1 = System.nanoTime()
                    val cached = metadataCache().load(v.uuid)
                    val preview = CardPreview.build(
                        scan, slugFor = slugStore::slugFor,
                        read = { f -> CachedMetadata.lookup(cached, f) ?: MetadataReader.read(f) },
                    )
                    val tMeta = (System.nanoTime() - t1) / 1_000_000
                    parts[parts.lastIndex] =
                        "Karta ${v.uuid}: ${scan.files.size} souborů (seznam ${tList} ms, náhled ${tMeta} ms)\n\n$preview"
                    publish(gen, header, parts.joinToString("\n\n"), needAccess)
                    // Metadata se berou z cache; čte se jen nové nebo změněné. Bez ptaní, běží na pozadí.
                    if (!keep) prepareBlocking(scan, v.uuid, fresh = false)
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

    /** Všechny svazky, jak je vidí systém (i ty, které appka nepoužije), pro ladění. */
    private fun describeVolumes(): String =
        getSystemService(android.os.storage.StorageManager::class.java).storageVolumes.joinToString("\n") { v ->
            "• ${v.getDescription(this)}: uuid=${v.uuid}, stav=${v.state}, výměnné=${v.isRemovable}, primární=${v.isPrimary}"
        }

    // Karta po zasunutí prochází stavy (kontrola, připojení); na změnu stavu appka sama načte kartu znovu.
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val delayedRefresh = Runnable { if (Environment.isExternalStorageManager()) refresh() }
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

    /** Zahodí sken, přípravu importu i diagnostiku staré karty. */
    private fun clearCard() {
        lastScan = null
        lastScanUuid = null
        prepared = null
        prepareText = ""
        checkResult = ""
    }

    private fun publish(gen: Int, header: String, cards: String, needAccess: List<RemovableVolume>) {
        val snapshot = needAccess.toList()
        runOnUiThread {
            if (gen == generation) state = UiState.Ready("$header\n\n$cards", snapshot)
        }
    }

    private fun metadataCache() = MetadataCache(File(filesDir, "meta-cache"))

    /** Připraví import: metadata z cache a dočtení jen toho, co v ní chybí. [fresh] cache karty nejdřív smaže. */
    private fun prepare(scan: CardScan, fresh: Boolean = false) {
        val uuid = lastScanUuid ?: return
        prepareText = "Čtu metadata…"
        thread { prepareBlocking(scan, uuid, fresh) }
    }

    private fun prepareBlocking(scan: CardScan, uuid: String, fresh: Boolean) {
        runOnUiThread { prepareText = "Čtu metadata…" }
        val cache = metadataCache()
        if (fresh) cache.clear(uuid)
        val r = CachedMetadata.readAll(uuid, scan.files, cache, onProgress = { done, total ->
            if (done % 20 == 0) runOnUiThread { prepareText = "Čtu nové soubory… $done/$total" }
        })
        val metas = VideoModels.resolve(r.metas)
        runOnUiThread {
            if (lastScan === scan) {
                prepared = Prepared(uuid, scan, metas, scan.signature())
                prepareText = "Z uložených údajů ${r.reused}, nově přečteno ${r.read}."
            }
        }
    }

    private var pendingForce = false

    private fun onSaveClicked(force: Boolean) {
        pendingForce = force
        if (Build_VERSION_NEEDS_NOTIFICATION_PERMISSION &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)   // po odpovědi se import spustí
        } else {
            startImport()
        }
    }

    private fun startImport() {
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

    private fun runCheck(scan: CardScan) {
        checkResult = "Čtu…"
        thread {
            val text = MetadataCheck.run(scan) { done, total ->
                runOnUiThread { checkResult = "Čtu… $done/$total" }
            }
            runOnUiThread { checkResult = text }
        }
    }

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

    /** Co appka na kartě skutečně vidí (pro ladění detekce). */
    private fun diagnose(root: FsNode): String {
        fun names(d: FsNode?): String =
            d?.children()?.map { it.name }?.sorted()?.take(15)?.joinToString(", ") ?: "neexistuje"
        return "  kořen: ${names(root)}\n" +
            "  DCIM: ${names(root.child("DCIM"))}\n" +
            "  Android SDK ${android.os.Build.VERSION.SDK_INT}"
    }

    /** Obyčejná appka kartu odpojit nemůže; otevře se systémová obrazovka úložiště, kde je „Odpojit/Vysunout". */
    private fun openEject() {
        val actions = listOf(
            Settings.ACTION_MEMORY_CARD_SETTINGS,
            Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
            Settings.ACTION_SETTINGS,
        )
        for (a in actions) {
            try {
                startActivity(Intent(a))
                return
            } catch (e: android.content.ActivityNotFoundException) {
                // zkusit další
            }
        }
    }

    private fun openPermissionSettings() {
        startActivity(
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName"),
            )
        )
    }

    private companion object {
        val Build_VERSION_NEEDS_NOTIFICATION_PERMISSION = android.os.Build.VERSION.SDK_INT >= 33
    }
}
