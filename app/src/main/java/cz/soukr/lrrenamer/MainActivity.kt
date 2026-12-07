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

class MainActivity : ComponentActivity() {

    private var state by mutableStateOf<UiState>(UiState.NoPermission)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when (val s = state) {
                            UiState.NoPermission -> {
                                Text("Appka potřebuje přístup ke všem souborům.")
                                Button(onClick = ::openPermissionSettings) {
                                    Text("Povolit")
                                }
                            }
                            is UiState.Ready -> {
                                Text(s.message)
                                Button(onClick = { state = refresh() }) { Text("Obnovit") }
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
        state = refresh()
    }

    private fun refresh(): UiState {
        if (!Environment.isExternalStorageManager()) return UiState.NoPermission
        val root = File(Environment.getExternalStorageDirectory(), InboxFolder.NAME)
        val inbox = when (val r = InboxFolder(root).ensure()) {
            is InboxFolder.Status.Existed -> "Složka existuje: ${r.dir}"
            is InboxFolder.Status.Created -> "Složka vytvořena: ${r.dir}"
            is InboxFolder.Status.Failed -> "Chyba: ${r.reason} (${r.dir})"
        }
        val volumes = VolumeFinder.removable(this)
        val cards = if (volumes.isEmpty()) {
            "Žádná výměnná karta."
        } else volumes.joinToString("\n") { v ->
            val scan = CardScanner.scan(v.root)
            if (scan == null) "Karta ${v.uuid}: není z fotoaparátu\n${diagnose(v.root)}"
            else "Karta ${v.uuid}: ${scan.files.size} souborů"
        }
        return UiState.Ready("$inbox\n\n$cards")
    }

    /** Co appka na kartě skutečně vidí (pro ladění detekce). */
    private fun diagnose(root: File): String {
        fun names(d: File): String =
            d.listFiles()?.map { it.name }?.sorted()?.take(15)?.joinToString(", ") ?: "nelze číst"
        val dcim = File(root, "DCIM")
        return "  cesta: $root (čtení: ${root.canRead()})\n" +
            "  kořen: ${names(root)}\n" +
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
