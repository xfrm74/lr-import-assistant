package cz.soukr.lrrenamer

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
                                Button(onClick = ::refresh) { Text("Obnovit") }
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

    private fun refresh() {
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
        val gen = ++generation
        state = UiState.Ready("$inbox\n\nHledám kartu…")

        // Čtení karty může trvat (stovky souborů přes USB), proto mimo hlavní vlákno.
        thread {
            val volumes = VolumeFinder.removable(this)
            if (volumes.isEmpty()) {
                publish(gen, inbox, "Žádná výměnná karta.")
                return@thread
            }
            val parts = mutableListOf<String>()
            for (v in volumes) {
                val scan = CardScanner.scan(v.root)
                if (scan == null) {
                    parts += "Karta ${v.uuid}: není z fotoaparátu\n${diagnose(v)}"
                    publish(gen, inbox, parts.joinToString("\n\n"))
                } else {
                    parts += "Karta ${v.uuid}: ${scan.files.size} souborů, čtu metadata…"
                    publish(gen, inbox, parts.joinToString("\n\n"))
                    val preview = CardPreview.build(scan)
                    parts[parts.lastIndex] = "Karta ${v.uuid}: ${scan.files.size} souborů\n\n$preview"
                    publish(gen, inbox, parts.joinToString("\n\n"))
                }
            }
        }
    }

    private fun publish(gen: Int, inbox: String, cards: String) {
        runOnUiThread {
            if (gen == generation) state = UiState.Ready("$inbox\n\n$cards")
        }
    }

    /** Co appka na kartě skutečně vidí (pro ladění detekce). */
    private fun diagnose(v: RemovableVolume): String {
        fun names(d: File): String =
            d.listFiles()?.map { it.name }?.sorted()?.take(15)?.joinToString(", ") ?: "nelze číst"
        val dcim = File(v.root, "DCIM")
        return "  použitá cesta: ${v.root} (čtení: ${v.root.canRead()})\n" +
            "  hlášená Androidem: ${v.reported} (čtení: ${v.reported.canRead()})\n" +
            "  /storage/${v.uuid}: existuje=${File("/storage", v.uuid).exists()}\n" +
            "  správa všech souborů: ${Environment.isExternalStorageManager()}, Android SDK ${android.os.Build.VERSION.SDK_INT}\n" +
            "  kořen: ${names(v.root)}\n" +
            "  DCIM: " + if (dcim.isDirectory) names(dcim) else "neexistuje"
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
    data class Ready(val message: String) : UiState
}
