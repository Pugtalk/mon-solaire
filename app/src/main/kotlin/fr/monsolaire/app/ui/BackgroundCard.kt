package fr.monsolaire.app.ui

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.monsolaire.app.BackgroundLog
import fr.monsolaire.app.Wake
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

private fun Context.unrestricted() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

internal fun describe(wakes: List<Wake>, now: Long): String {
    val last = wakes.lastOrNull() ?: return "Aucun relevé automatique pour l'instant. Le premier arrive environ 15 minutes après l'installation."
    val day = wakes.count { it.ok && now - it.timeMs < BackgroundLog.DAY_MS }
    return "Dernier relevé automatique ${age(now - last.timeMs)}" + (if (last.ok) "" else ", mais aucun appareil n'a répondu") +
        ".\nRéussis sur 24 h : $day, pour environ 96 au mieux."
}

/** Jusqu'où l'historique du Pro 3EM a été copié : sans lui, les totaux du jour restent incomplets. */
@Composable
fun HistoryCard(local: Boolean, history: Flow<Pair<Long?, String?>>) = Card {
    val state by history.collectAsStateWithLifecycle(null)
    Title("Historique du Pro 3EM")
    val (end, error) = state ?: return@Card
    Note(
        if (end == null) "Rien n'a encore été relu."
        else "Relu jusqu'au " + DateTimeFormatter.ofPattern("d MMM à HH:mm", Locale.FRANCE).format(Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault())) + ".",
    )
    if (!local) Note("Ajoute l'adresse IP du Pro 3EM : son historique ne se lit que sur le Wi-Fi de la maison.", Modifier.padding(top = 6.dp))
    else if (error != null) Note("Dernier essai : $error", Modifier.padding(top = 6.dp))
}

/** État de l'autorisation, tenu à jour au retour des réglages, et de quoi ouvrir la bonne page. */
private class Permission(val granted: Boolean, val ask: () -> Unit, val openSettings: () -> Unit)

@SuppressLint("BatteryLife")
@Composable
private fun rememberPermission(): Permission {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.unrestricted()) }
    LifecycleResumeEffect(Unit) { granted = context.unrestricted(); onPauseOrDispose {} }
    val back = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { granted = context.unrestricted() }
    val app = Uri.parse("package:${context.packageName}")
    val openSettings = { back.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)) }
    return Permission(granted, {
        try {
            back.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app))
        } catch (_: ActivityNotFoundException) {
            openSettings()
        }
    }, openSettings)
}

/** Rappel sur l'écran Maison, tant que l'autorisation manque. */
@Composable
fun BackgroundReminder() {
    val permission = rememberPermission()
    var hidden by rememberSaveable { mutableStateOf(false) }
    if (permission.granted || hidden) return
    Card {
        Title("Relevés application fermée : pas autorisés")
        Note("Sans cette autorisation, Android peut sauter des relevés et laisser des trous dans tes statistiques.")
        Button(permission.ask, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Autoriser en arrière-plan") }
        TextButton({ hidden = true }, Modifier.align(Alignment.End)) { Text("Plus tard") }
    }
}

/** Autorisation en arrière-plan, et preuve que les relevés se font application fermée. */
@Composable
fun BackgroundCard(wakes: () -> List<Wake>) = Card {
    val permission = rememberPermission()
    var text by remember { mutableStateOf(describe(wakes(), System.currentTimeMillis())) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); text = describe(wakes(), System.currentTimeMillis()) } }
    Title("Relevés application fermée")
    Text(if (permission.granted) "✓ Autorisé en arrière-plan" else "✗ Pas encore autorisé en arrière-plan", Modifier.padding(bottom = 6.dp), fontWeight = FontWeight.SemiBold)
    Note(text)
    if (permission.granted) OutlinedButton(permission.openSettings, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Voir dans les réglages Android") }
    else Button(permission.ask, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Autoriser en arrière-plan") }
    Note("Certaines marques ont en plus un réglage « Démarrage automatique » : active-le aussi s'il existe.", Modifier.padding(top = 6.dp))
}
