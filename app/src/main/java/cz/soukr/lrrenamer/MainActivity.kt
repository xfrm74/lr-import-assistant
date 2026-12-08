package cz.soukr.lrrenamer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private var state by mutableStateOf<UiState>(UiState.NoPermission)
    private var lastScan by mutableStateOf<CardScan?>(null)
    private var checkResult by mutableStateOf("")

    /** Zahodí výsledky starších (pomalých) skenů, když mezitím proběhl nový. */
    @Volatile private var generation = 0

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
                                Button(onClick = ::openPermissionSettings) {
                                    Text("Povolit")
                                }
                            }
                            is UiState.Ready -> {
                                Text(s.message)
                                s.needAccess.forEach { v ->
                                    Button(onClick = { requestAccess(v) }) {
                                        Text("Povolit přístup ke kartě ${v.uuid}")
                                    }
                                }
                                Button(onClick = { refresh() }) { Text("Obnovit") }
                                lastScan?.let { scan ->
                                    Button(onClick = { runCheck(scan) }) { Text("Přečíst všechny soubory (test)") }
                                }
                                if (checkResult.isNotEmpty()) Text(checkResult)
                            }
                        }
                    }
                }
            }
        }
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
                    runOnUiThread { lastScan = scan }
                    val tList = (System.nanoTime() - t0) / 1_000_000
                    parts += "Karta ${v.uuid}: ${scan.files.size} souborů (seznam ${tList} ms), čtu metadata…"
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
}

private sealed interface UiState {
    data object NoPermission : UiState
    data class Ready(val message: String, val needAccess: List<RemovableVolume> = emptyList()) : UiState
}
