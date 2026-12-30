package fr.monsolaire.app.ui

import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.monsolaire.app.AppSettings
import fr.monsolaire.app.FamilyState
import fr.monsolaire.core.GridReading
import fr.monsolaire.core.LiveBalance
import fr.monsolaire.core.PhaseReading
import fr.monsolaire.core.ShareCode
import fr.monsolaire.core.SharedHome
import java.time.LocalDate

internal const val WAITING_DAYS = "Les statistiques arrivent quand l'autre téléphone a la version 1.7 et que l'application y a été ouverte."

private const val FRESH_MS = 45 * 60_000L

@Composable
fun FamilyScreen(
    settings: AppSettings,
    state: FamilyState,
    follow: (String?) -> Unit,
    update: ((AppSettings) -> AppSettings) -> Unit,
) {
    if (settings.familyCode != null) {
        Card {
            Title("Tu suis ${state.home?.name ?: "une autre maison"}")
            Note("Dans les onglets Maison et Rapport, glisse à gauche ou à droite pour passer d'une maison à l'autre.")
            TextButton({ follow(null) }) { Text("Ne plus suivre cette maison") }
        }
    } else Follow(follow)
    ShareMine(settings, state, update)
}

@Composable
private fun Follow(follow: (String?) -> Unit) = Card {
    var text by remember { mutableStateOf("") }
    val code = ShareCode.parse(text)
    Title("Voir une autre maison")
    Note("Colle ici le code reçu de l'autre téléphone.")
    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Code reçu") }, maxLines = 3)
    if (text.isNotBlank() && code == null) Note("Ce texte ne contient pas de code complet.")
    Button({ follow(code!!.text) }, Modifier.fillMaxWidth().padding(top = 10.dp), enabled = code != null) { Text("Suivre cette maison") }
}

@Composable
private fun ShareMine(settings: AppSettings, state: FamilyState, update: ((AppSettings) -> AppSettings) -> Unit) = Card {
    val context = LocalContext.current
    val code = settings.shareCode
    Title("Partager ma maison")
    if (code == null) {
        Note("Crée un code à envoyer à ton proche. Il verra ta maison avec ses valeurs du moment, ses statistiques et ses économies, sans pouvoir commander tes appareils.")
        Button({ update { it.copy(shareCode = ShareCode.create().text) } }, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Créer mon code") }
        return@Card
    }
    var name by remember { mutableStateOf(settings.shareName) }
    Note("Partage activé. Garde ce code entre vous : toute personne qui l'a peut voir tes relevés. Ils passent chiffrés par le service ntfy.sh.")
    Note(
        when {
            state.sendError != null -> "Dernier envoi refusé : ${state.sendError}."
            state.sentMs > 0 -> "Dernier envoi ${age(System.currentTimeMillis() - state.sentMs)}"
            else -> "Le premier relevé part dès que tes appareils répondent."
        },
        Modifier.padding(top = 6.dp),
    )
    OutlinedTextField(
        name, { n -> name = n.take(40); update { it.copy(shareName = name.trim()) } }, Modifier.fillMaxWidth().padding(top = 8.dp),
        label = { Text("Nom affiché chez l'autre") }, singleLine = true,
    )
    Button({
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code), null))
    }, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Envoyer mon code") }
    TextButton({ update { it.copy(shareCode = null) } }) { Text("Arrêter le partage") }
}

internal fun age(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes < 1 -> "à l'instant"
        minutes < 60 -> "il y a $minutes min"
        minutes < 48 * 60 -> "il y a ${minutes / 60} h"
        else -> "il y a ${minutes / 1440} jours"
    }
}

/** Vrai si l'autre maison n'achetait rien au réseau lors d'un relevé encore récent. */
fun SharedHome.isGridFree(now: Long) = now - sentMs < FRESH_MS && (gridW ?: 1.0) < 0.5

@Composable
fun OtherHome(state: FamilyState, now: Long, today: LocalDate) {
    state.error?.let { Note(it) }
    val h = state.home
    if (h == null) {
        Card { Title("En attente du premier relevé"); Note("L'autre téléphone envoie un relevé environ toutes les 15 minutes, dès que son partage est activé.") }
        return
    }
    Note("Dernier relevé ${age(now - h.sentMs)}")
    // Une vieille puissance ne doit pas passer pour du direct.
    if (now - h.sentMs < FRESH_MS) HouseView(LiveBalance(h.gridW, h.solarW, h.storageW, null))
    else Card { Text("Pas de valeurs récentes."); Note("Le téléphone de l'autre maison n'a rien envoyé depuis plus de 45 minutes.") }
    Text("Aujourd'hui", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    val day = state.days[today]
    if (day == null) Note(if (state.days.isEmpty()) WAITING_DAYS else "Aucun bilan reçu pour aujourd'hui.")
    else DayCards(day.energy, day.cost) {
        if (day.energy.chargedWh != null) Card {
            Title("Stockage batterie")
            Note("Aujourd'hui : ${energy(day.energy.chargedWh).flat()} stockés, ${energy(day.energy.dischargedWh).flat()} restitués")
        }
    }
    val grid = h.gridW
    if (grid != null && h.phasesW.isNotEmpty() && now - h.sentMs < FRESH_MS) Phases(
        GridReading(grid, h.phasesW.mapIndexed { i, w -> PhaseReading("Phase ${i + 1}", w, null, null) }, h.triphase),
        if (h.triphase) "Ses trois phases" else "Ses trois pinces",
    )
}
