package fr.monsolaire.app.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun NewsCard(on: Boolean, allowed: () -> Boolean, change: (Boolean) -> Unit, preview: () -> Unit) = Card {
    val context = LocalContext.current
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        refused = !granted
        if (granted) preview()
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Title("Bilan du dimanche")
            Note("Une notification le dimanche vers midi, avec tes économies des sept derniers jours.")
        }
        Switch(on, change, Modifier.semantics { contentDescription = "Bilan du dimanche" })
    }
    if (on) OutlinedButton({
        when {
            allowed() -> { refused = false; preview() }
            Build.VERSION.SDK_INT >= 33 && !refused -> ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
    }, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text(if (refused) "Autoriser dans les réglages" else "Essayer maintenant") }
    if (refused) Note("Android bloque les notifications de Mon Solaire.", Modifier.padding(top = 6.dp))
}
