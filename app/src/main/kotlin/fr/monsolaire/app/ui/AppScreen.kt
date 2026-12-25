package fr.monsolaire.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.monsolaire.app.MainViewModel
import fr.monsolaire.app.R
import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.GridFree
import java.time.LocalDate

private enum class Tab(val label: String, val icon: Int) {
    HOME("Maison", R.drawable.ic_home), REPORT("Rapport", R.drawable.ic_chart),
    FAMILY("Famille", R.drawable.ic_people), DEVICES("Appareils", R.drawable.ic_plug)
}

@Composable
fun AppScreen(model: MainViewModel) = SolarTheme {
    val settings by model.settings.collectAsStateWithLifecycle()
    val live by model.live.collectAsStateWithLifecycle()
    val family by model.familyState.collectAsStateWithLifecycle()
    val update by model.update.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) { message?.let { model.message.value = null; snackbar.showSnackbar(it) } }

    // Suit le changement de jour : l'état en direct se renouvelle toutes les quelques secondes.
    val today = remember(live.timeMs / 60_000) { LocalDate.now() }
    var day by remember(today, settings.demo) { mutableStateOf<DayEnergy?>(null) }
    LaunchedEffect(today, settings.demo) { model.days(listOf(today)).collect { day = it.first() } }

    var gridFree by remember { mutableStateOf(GridFree()) }
    LaunchedEffect(live) { gridFree = gridFree.next(live.balance, live.timeMs) }
    // Le fond parle de cette maison, pas de celle affichée dans l'onglet Famille.
    val green = gridFree.active && tab != Tab.FAMILY
    val background by animateColorAsState(if (green) Palette.gridFree else Palette.background, tween(if (green) 600 else 200), label = "fond")

    Scaffold(
        containerColor = background,
        contentColor = Palette.ink,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = Palette.card) {
                Tab.entries.forEach {
                    NavigationBarItem(tab == it, { tab = it }, { Icon(painterResource(it.icon), null) }, label = { Text(it.label) })
                }
            }
        },
    ) { padding ->
        key(tab) {
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(Modifier.widthIn(max = 560.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (tab == Tab.HOME) "Mon Solaire" else tab.label, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    if (settings.demo) Row(
                        Modifier.fillMaxWidth().background(Palette.raised, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(start = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Démo : données fictives", Modifier.weight(1f), fontSize = 14.sp)
                        TextButton({ model.update { it.copy(demo = false) } }) { Text("Quitter") }
                    }
                    if (tab == Tab.DEVICES || update.wantsAttention) UpdateCard(update, model::checkUpdate, model::downloadUpdate, model::installUpdate)
                    when (tab) {
                        Tab.HOME -> HomeScreen(settings, live, day, gridFree, model::setPlug, { tab = Tab.DEVICES }, { model.update { it.copy(demo = true) } })
                        Tab.REPORT -> ReportScreen(settings, today, model::days)
                        Tab.FAMILY -> FamilyScreen(settings, family, model::refreshFamily, model::follow, model::update)
                        Tab.DEVICES -> DevicesScreen(settings, live, model::localId, model::update)
                    }
                }
            }
        }
    }
}
