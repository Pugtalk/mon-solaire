package fr.monsolaire.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import fr.monsolaire.app.AppSettings
import fr.monsolaire.app.LiveState
import fr.monsolaire.core.Contract
import fr.monsolaire.core.DayCost
import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.GridFree
import fr.monsolaire.core.GridReading
import fr.monsolaire.core.PlugRole
import fr.monsolaire.core.SunologyKind
import fr.monsolaire.core.cost
import fr.monsolaire.core.isNightInFrance
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.max

@Composable
fun HomeScreen(
    settings: AppSettings,
    live: LiveState,
    today: DayEnergy?,
    gridFree: GridFree,
    onPlug: (Boolean) -> Unit,
    onConfigure: () -> Unit,
    onDemo: () -> Unit,
) {
    if (!settings.configured && !settings.demo) {
        Welcome(onConfigure, onDemo)
        return
    }
    HouseView(live.balance)
    if (gridFree.active) Text("Tu n'achètes rien au réseau en ce moment", fontSize = 15.sp, fontWeight = FontWeight.Medium)
    if (gridFree.suspect) Card {
        Title("Mesure du réseau à vérifier")
        Note(
            "Le Pro 3EM annonce plus d'électricité renvoyée au réseau que la production mesurée par la prise. " +
                "Une pince est peut-être à l'envers, ou une partie des panneaux n'est pas branchée sur cette prise. " +
                "Les achats et la consommation affichés peuvent donc être faux.",
        )
    }
    Status(live)
    Text("Aujourd'hui", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    if (settings.tariff.contract == Contract.PEAK_OFFPEAK) {
        val now = LocalTime.now().let { it.hour * 60 + it.minute }
        val name = if (settings.tariff.isOffPeak(now)) "heures creuses" else "heures pleines"
        Note("En ce moment : $name, ${price(settings.tariff.priceAt(now))} €/kWh")
    }
    today?.let { d ->
        DayCards(d, remember(d, settings.tariff) { d.cost(settings.tariff) }) { Battery(live, d) }
    }
    live.grid?.value?.let { Phases(it) }
    if (live.plug != null) PlugCard(live, settings.plugRole, onPlug)
}

/** Bilan de la journée en cours, pour cette maison comme pour l'autre. */
@Composable
fun DayCards(d: DayEnergy, cost: DayCost, battery: @Composable () -> Unit) {
    Pair2({ m ->
        Card(m) {
            Title("Économies")
            Value(euros(cost.savings))
            Spacer(Modifier.height(8.dp))
            Note("Solaire utilisé sur place : ${energy(d.selfUsedWh).flat()}")
        }
    }, { m ->
        Card(m) {
            Title("Production")
            Value(energy(d.productionWh))
            Spacer(Modifier.height(8.dp))
            Sparkline(d.curve.mapNotNull { p -> p.solarW?.let { p.minuteOfDay to it } }, Palette.solar)
        }
    })
    Pair2({ m ->
        Card(m) {
            Title("Réseau")
            Note("Depuis le réseau")
            Value(energy(d.importWh), 22.sp)
            Note("Coût : ${euros(cost.bought).flat()}")
            Spacer(Modifier.height(6.dp))
            Note("Vers le réseau")
            Value(energy(d.exportWh), 22.sp)
        }
    }, { m ->
        Card(m) {
            Title("Consommation")
            Value(energy(d.homeWh))
            Spacer(Modifier.height(8.dp))
            Sparkline(d.curve.mapNotNull { p -> p.homeW?.let { p.minuteOfDay to it } }, Palette.home)
        }
    })
    battery()
    Shares(d.autonomy, d.selfConsumption)
    Coverage(d)
}

@Composable
private fun Pair2(a: @Composable (Modifier) -> Unit, b: @Composable (Modifier) -> Unit) =
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        a(Modifier.weight(1f).fillMaxHeight())
        b(Modifier.weight(1f).fillMaxHeight())
    }

@Composable
fun Title(text: String) = Text(text, Modifier.padding(bottom = 6.dp), fontSize = 15.sp, fontWeight = FontWeight.Medium)

@Composable
fun Note(text: String, modifier: Modifier = Modifier) = Text(text, modifier, color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp)

/** Batterie Sunology, lue par le STREAM Connect. Sans batterie mesurée, rien n'est inventé. */
@Composable
private fun Battery(live: LiveState, d: DayEnergy) = Card {
    Title("Stockage batterie")
    val batteries = live.sunology?.takeIf { it.connected }?.devices?.values
        ?.filter { it.isFresh(live.timeMs) && (it.batteryPct != null || it.kind == SunologyKind.BATTERY) }.orEmpty()
    if (batteries.isEmpty() && d.chargedWh == null) {
        Note("Pas de batterie. Si tu ajoutes une batterie Sunology, elle s'affichera ici avec le boîtier STREAM Connect.")
        return@Card
    }
    batteries.forEach { b ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(b.name, fontSize = 14.sp)
                val w = b.batteryW
                Note(
                    when {
                        w == null -> "Puissance inconnue"
                        w <= -5 -> "En charge : ${watts(-w).flat()}"
                        w >= 5 -> "En décharge : ${watts(w).flat()}"
                        else -> "Au repos"
                    },
                )
            }
            Value(percent(b.batteryPct?.div(100)), 22.sp)
        }
    }
    if (d.chargedWh != null) Note("Aujourd'hui : ${energy(d.chargedWh).flat()} stockés, ${energy(d.dischargedWh).flat()} restitués", Modifier.padding(top = 6.dp))
}

/** Les deux camemberts : d'où vient la consommation, où va la production. */
@Composable
fun Shares(autonomy: Double?, selfConsumption: Double?) = Pair2({ m ->
    Card(m) {
        Title("Autonomie")
        Donut(autonomy, Palette.solar, Palette.grid, "Autonomie ${percent(autonomy).flat()}", Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(10.dp))
        LegendDot(Palette.solar, "Solaire")
        LegendDot(Palette.grid, "Réseau")
    }
}, { m ->
    Card(m) {
        Title("Autoconsommation")
        Donut(selfConsumption, Palette.solar, Palette.home, "Autoconsommation ${percent(selfConsumption).flat()}", Modifier.align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(10.dp))
        LegendDot(Palette.solar, "Utilisé sur place")
        LegendDot(Palette.home, "Injecté")
    }
})

@Composable
fun Coverage(d: DayEnergy) {
    val notes = buildList {
        if (d.coverage < 0.01) add("Pas encore assez de relevés pour calculer le bilan. Il se remplit au fil de la journée.")
        else if (d.coverage < 0.9) add("Bilan calculé sur ${percent(d.coverage).flat()} de la journée : le reste n'a pas été mesuré.")
        if (d.estimatedHours) add("Production totale mesurée, mais horaires estimés pendant une longue absence de relevé.")
    }
    notes.forEach { Note(it) }
}

@Composable
private fun Status(live: LiveState) {
    val notes = buildList {
        live.grid?.error?.let { add("Compteur : $it") }
        live.plug?.error?.let { add("Prise : $it") }
        live.deye?.error?.let { add(if (isNightInFrance(live.timeMs)) "Onduleur Deye éteint pour la nuit." else "Onduleur Deye : $it") }
        live.sunology?.error?.let { add("Sunology : $it") }
        if (live.balance.solarPartial) add("En attente des mesures des panneaux Sunology.")
        if (live.grid?.viaCloud == true || live.plug?.viaCloud == true) add("À distance, par le compte Shelly.")
        if (live.grid == null) add("Ajoute le Pro 3EM dans Appareils pour voir le réseau et la consommation.")
        if (live.balance.solarSource == null && live.plug?.error == null) add("Production inconnue : ajoute la prise solaire, l'onduleur Deye ou le boîtier Sunology dans Appareils.")
    }
    if (notes.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { notes.forEach { Note(it) } }
}

@Composable
fun Phases(g: GridReading, title: String = if (g.triphase) "Tes trois phases" else "Tes trois pinces") = Card {
    Title(title)
    val top = max(500.0, g.phases.maxOf { abs(it.powerW ?: 0.0) })
    g.phases.forEach { p ->
        val w = p.powerW
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(p.name, Modifier.width(66.dp), fontSize = 14.sp)
            Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Palette.raised)) {
                if (w != null) Box(
                    Modifier.fillMaxWidth((abs(w) / top).toFloat().coerceIn(0.01f, 1f)).fillMaxHeight()
                        .background(if (w < 0) Palette.home else Palette.grid, RoundedCornerShape(4.dp)),
                )
            }
            Text(
                watts(w).flat() + (p.voltage?.let { "\n${it.toInt()} V" } ?: ""), Modifier.width(76.dp),
                fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.End, lineHeight = 17.sp,
            )
        }
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        LegendDot(Palette.grid, "Soutirage")
        LegendDot(Palette.home, "Injection")
    }
}

@Composable
private fun PlugCard(live: LiveState, role: PlugRole, onPlug: (Boolean) -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val plug = live.plug?.value
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Title("Prise extérieure")
                Note(
                    when {
                        plug == null -> "En attente de la prise"
                        !plug.on -> "Éteinte"
                        role == PlugRole.SOLAR -> "Production : ${watts(abs(plug.powerW)).flat()}"
                        else -> "Appareil branché : ${watts(plug.powerW).flat()}"
                    } + (plug?.temperatureC?.let { ", ${it.toInt()} °C" } ?: ""),
                )
            }
            Switch(
                checked = plug?.on ?: false, enabled = plug != null,
                onCheckedChange = { if (!it && role == PlugRole.SOLAR) confirm = true else onPlug(it) },
                modifier = Modifier.semantics { contentDescription = "Prise extérieure" },
            )
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Couper la prise des panneaux ?") },
        text = { Text("Tes kits solaires ne produiront plus rien tant que la prise reste éteinte.") },
        confirmButton = { TextButton({ confirm = false; onPlug(false) }) { Text("Couper", color = Color(0xFFFF8A80)) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Laisser allumée") } },
    )
}

@Composable
private fun Welcome(onConfigure: () -> Unit, onDemo: () -> Unit) = Card {
    Text("Connecte ton installation", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(8.dp))
    Text(
        "Ajoute le Shelly Pro 3EM du tableau électrique et la prise où sont branchés tes kits Sunology. " +
            "Le téléphone doit être sur le Wi-Fi de la maison.",
        lineHeight = 22.sp,
    )
    Spacer(Modifier.height(16.dp))
    Button(onConfigure, Modifier.fillMaxWidth()) { Text("Ajouter mes appareils") }
    OutlinedButton(onDemo, Modifier.fillMaxWidth()) { Text("Voir une démo") }
}
