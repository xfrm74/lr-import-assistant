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
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.concurrent.thread

/** Karta načtená a připravená k importu (metadata všech souborů už jsou přečtená). */
private class Prepared(val cardUuid: String, val scan: CardScan, val metas: Map<SourceFile, Metadata>)

class MainActivity : ComponentActivity() {

    private var state by mutableStateOf<UiState>(UiState.NoPermission)
    private var lastScan by mutableStateOf<CardScan?>(null)
    private var lastScanUuid by mutableStateOf<String?>(null)
    private var checkResult by mutableStateOf("")
    private var prepared by mutableStateOf<Prepared?>(null)
    private var prepareText by mutableStateOf("")
    private var logText by mutableStateOf("")
    private val slugInputs: SnapshotStateMap<String, String> = mutableStateMapOf()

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
        // Souhrn podle modelů; neznámé modely vyžadují slug.
        val photoModels = prep.metas.entries
            .filter { !Media.isVideo(it.key.extension) }
            .groupBy { it.value.model }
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
        Button(onClick = ::onSaveClicked, enabled = unresolved == 0) { Text("Ulož") }
    }

    // Při každém spuštění i návratu z nastavení ověř složku.
    override fun onResume() {
        super.onResume()
        refresh()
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
            val volumes = VolumeFinder.removable(this)
            if (volumes.isEmpty()) {
                runOnUiThread { lastScan = null; prepared = null }
                publish(gen, header, "Žádná výměnná karta.", emptyList())
                return@thread
            }
            val parts = mutableListOf<String>()
            val needAccess = mutableListOf<RemovableVolume>()
            for (v in volumes) {
                val tree = CardAccess.treeUri(this, v.uuid)
                if (tree == null) {
                    needAccess += v
                    parts += "Karta ${v.uuid}: appka zatím nemá přístup. Klepněte na tlačítko níže a v systémovém " +
                        "výběru potvrďte „Použít tuto složku“ přímo v kořeni karty."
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
                    parts += "Karta ${v.uuid}: není z fotoaparátu\n${diagnose(rootNode)}"
                    publish(gen, header, parts.joinToString("\n\n"), needAccess)
                } else {
                    runOnUiThread { lastScan = scan; lastScanUuid = v.uuid; prepared = null; prepareText = "" }
                    val tList = (System.nanoTime() - t0) / 1_000_000
                    parts += "Karta ${v.uuid}: ${scan.files.size} souborů (seznam ${tList} ms), čtu ukázky…"
                    publish(gen, header, parts.joinToString("\n\n"), needAccess)
                    val t1 = System.nanoTime()
                    val preview = CardPreview.build(scan)
                    val tMeta = (System.nanoTime() - t1) / 1_000_000
                    parts[parts.lastIndex] =
                        "Karta ${v.uuid}: ${scan.files.size} souborů (seznam ${tList} ms, náhled ${tMeta} ms)\n\n$preview"
                    publish(gen, header, parts.joinToString("\n\n"), needAccess)
                }
            }
        }
    }

    private fun publish(gen: Int, header: String, cards: String, needAccess: List<RemovableVolume>) {
        val snapshot = needAccess.toList()
        runOnUiThread {
            if (gen == generation) state = UiState.Ready("$header\n\n$cards", snapshot)
        }
    }

    /** Přečte metadata všech souborů (paralelně), aby šlo zjistit modely a naplánovat názvy. */
    private fun prepare(scan: CardScan) {
        val uuid = lastScanUuid ?: return
        prepareText = "Čtu metadata…"
        thread {
            val metas = MetadataReader.readAll(scan.files, onProgress = { done, total ->
                if (done % 20 == 0) runOnUiThread { prepareText = "Čtu metadata… $done/$total" }
            })
            runOnUiThread {
                prepared = Prepared(uuid, scan, metas)
                prepareText = ""
            }
        }
    }

    private fun onSaveClicked() {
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
        ImportState.job = ImportJob(prep.cardUuid, prep.scan.files, prep.metas, startedAt = System.currentTimeMillis())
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

private sealed interface UiState {
    data object NoPermission : UiState
    data class Ready(val message: String, val needAccess: List<RemovableVolume> = emptyList()) : UiState
}
