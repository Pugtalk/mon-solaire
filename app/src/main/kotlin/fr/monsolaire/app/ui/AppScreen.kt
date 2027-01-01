package fr.monsolaire.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.monsolaire.app.MainViewModel
import fr.monsolaire.app.R
import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.GridFree
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Tab(val label: String, val icon: Int) {
    HOME("Maison", R.drawable.ic_home), REPORT("Rapport", R.drawable.ic_chart),
    FAMILY("Famille", R.drawable.ic_people), DEVICES("Appareils", R.drawable.ic_plug);

    /** Onglets où l'on glisse d'une maison à l'autre. */
    val perHome get() = this == HOME || this == REPORT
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
    val followed = settings.familyCode != null && !settings.demo
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    if (followed) LaunchedEffect(settings.familyCode) {
        while (true) { model.refreshFamily(); now = System.currentTimeMillis(); delay(60_000) }
    }
    val pager = rememberPagerState { if (followed) 2 else 1 }
    val scope = rememberCoroutineScope()

    // Le fond suit la maison affichée.
    val showsOther = tab.perHome && pager.currentPage == 1
    val green = if (showsOther) family.home?.isGridFree(now) == true else gridFree.active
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
        @Composable fun page(title: String, content: @Composable () -> Unit) = Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                if (settings.demo) Row(
                    Modifier.fillMaxWidth().background(Palette.raised, RoundedCornerShape(12.dp)).padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Démo : données fictives", Modifier.weight(1f), fontSize = 14.sp)
                    TextButton({ model.update { it.copy(demo = false) } }) { Text("Quitter") }
                }
                if (tab == Tab.DEVICES || update.wantsAttention) UpdateCard(update, model::checkUpdate, model::downloadUpdate, model::installUpdate)
                content()
            }
        }
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (tab.perHome) {
                val other = family.home?.name ?: "L'autre maison"
                key(tab) {
                    HorizontalPager(pager, Modifier.weight(1f)) { index ->
                        when {
                            tab == Tab.HOME && index == 0 -> page("Mon Solaire") {
                                if (settings.configured && !settings.demo) BackgroundReminder()
                                HomeScreen(settings, live, day, gridFree, model::setPlug, { tab = Tab.DEVICES }, { model.update { it.copy(demo = true) } })
                            }
                            tab == Tab.HOME -> page(other) { OtherHome(family, now, today) }
                            index == 0 -> page(tab.label) { ReportScreen(settings, today, model::days) }
                            else -> page("${tab.label} : $other") { OtherReport(family, today) }
                        }
                    }
                }
                if (followed) Dots(pager.currentPage, listOf("Ma maison", other)) { scope.launch { pager.animateScrollToPage(it) } }
            } else key(tab) {
                page(tab.label) {
                    when (tab) {
                        Tab.FAMILY -> FamilyScreen(settings, family, model::follow, model::update)
                        else -> {
                            if (settings.configured && !settings.demo) BackgroundCard(model::wakes)
                            if (settings.hasMeter && !settings.demo) HistoryCard(settings.meter != null, model.history)
                            DevicesScreen(settings, live, model::localId, model::update)
                            NewsCard(settings.weeklyNews, model::newsAllowed, { on -> model.update { it.copy(weeklyNews = on) } }, model::previewNews)
                        }
                    }
                }
            }
        }
    }
}

/** Repère de la maison affichée ; un toucher change aussi de maison. */
@Composable
private fun Dots(current: Int, names: List<String>, select: (Int) -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.Center) {
    names.forEachIndexed { i, name ->
        Box(
            Modifier.size(48.dp).selectable(i == current, role = Role.Tab) { select(i) }.semantics { contentDescription = "Afficher $name" },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(if (i == current) 10.dp else 8.dp).background(if (i == current) Palette.ink else Palette.muted.copy(alpha = 0.5f), CircleShape))
        }
    }
}
