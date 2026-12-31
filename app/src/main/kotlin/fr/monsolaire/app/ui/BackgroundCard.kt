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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import fr.monsolaire.app.BackgroundLog
import fr.monsolaire.app.Wake
import kotlinx.coroutines.delay

private fun Context.unrestricted() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

internal fun describe(wakes: List<Wake>, now: Long): String {
    val last = wakes.lastOrNull() ?: return "Aucun relevé automatique pour l'instant. Le premier arrive environ 15 minutes après l'installation."
    val day = wakes.count { it.ok && now - it.timeMs < BackgroundLog.DAY_MS }
    return "Dernier relevé automatique ${age(now - last.timeMs)}" + (if (last.ok) "" else ", mais aucun appareil n'a répondu") +
        ".\nRéussis sur 24 h : $day, pour environ 96 au mieux."
}

/** Dit si l'historique se remplit application fermée, et ouvre l'autorisation qui l'y aide. */
@SuppressLint("BatteryLife")
@Composable
fun BackgroundCard(wakes: () -> List<Wake>) = Card {
    val context = LocalContext.current
    var free by remember { mutableStateOf(context.unrestricted()) }
    var text by remember { mutableStateOf(describe(wakes(), System.currentTimeMillis())) }
    LaunchedEffect(Unit) {
        while (true) { delay(30_000); text = describe(wakes(), System.currentTimeMillis()); free = context.unrestricted() }
    }
    val back = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { free = context.unrestricted() }
    Title("Relevés application fermée")
    Note(text)
    if (free) Note("Android autorise l'application à travailler sans restriction de batterie.", Modifier.padding(top = 6.dp))
    else {
        Note("Android peut espacer les relevés pour économiser la batterie.", Modifier.padding(top = 6.dp))
        OutlinedButton({
            val app = Uri.parse("package:${context.packageName}")
            try {
                back.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app))
            } catch (_: ActivityNotFoundException) {
                back.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
            }
        }, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Autoriser en arrière-plan") }
    }
}
