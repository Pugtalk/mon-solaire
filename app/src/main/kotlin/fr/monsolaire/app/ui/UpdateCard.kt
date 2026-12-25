package fr.monsolaire.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fr.monsolaire.app.BuildConfig
import fr.monsolaire.app.Release
import fr.monsolaire.app.UpdateState
import java.io.File

/** Vrai quand la mise à jour mérite d'apparaître sur tous les écrans. */
val UpdateState.wantsAttention get() = this is UpdateState.Available || this is UpdateState.Downloading || this is UpdateState.Ready

@Composable
fun UpdateCard(state: UpdateState, check: () -> Unit, download: (Release) -> Unit, install: (File) -> Unit) = Card {
    val wide = Modifier.fillMaxWidth().padding(top = 10.dp)
    when (state) {
        is UpdateState.Available -> {
            Title("Version ${state.release.version} disponible")
            Note(state.release.notes.ifEmpty { "Tes réglages et ton historique sont conservés." })
            Button({ download(state.release) }, wide) { Text("Télécharger la mise à jour") }
        }
        is UpdateState.Downloading -> {
            Title("Téléchargement : ${state.percent} %")
            LinearProgressIndicator({ state.percent / 100f }, wide)
        }
        is UpdateState.Ready -> {
            Title("Version ${state.release.version} prête")
            Note("Android te demande de confirmer. La première fois, autorise Mon Solaire à installer des applications.")
            Button({ install(state.file) }, wide) { Text("Installer") }
        }
        else -> {
            Title("Version ${BuildConfig.VERSION_NAME}")
            when (state) {
                UpdateState.Checking -> Note("Recherche en cours")
                UpdateState.UpToDate -> Note("L'application est à jour.")
                is UpdateState.Failed -> Note(state.message)
                else -> Unit
            }
            OutlinedButton(check, wide, enabled = state != UpdateState.Checking) { Text("Rechercher une mise à jour") }
        }
    }
}
