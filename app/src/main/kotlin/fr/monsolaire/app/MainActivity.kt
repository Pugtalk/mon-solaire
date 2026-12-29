package fr.monsolaire.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.edit
import fr.monsolaire.app.ui.AppScreen

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()

    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    /** Demande une seule fois l'autorisation du bilan du dimanche, quand l'installation est déjà réglée. */
    private fun askForNews() {
        val s = model.settings.value
        val prefs = getSharedPreferences("news", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT < 33 || !s.configured || !s.weeklyNews || model.newsAllowed || prefs.getBoolean("asked", false)) return
        prefs.edit { putBoolean("asked", true) }
        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        super.onCreate(savedInstanceState)
        setContent { AppScreen(model) }
        askForNews()
    }
}
