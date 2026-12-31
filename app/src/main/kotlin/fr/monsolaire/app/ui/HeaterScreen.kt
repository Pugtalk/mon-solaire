package fr.monsolaire.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.HeaterResult
import fr.monsolaire.core.Tariff
import fr.monsolaire.core.WaterHeater
import fr.monsolaire.core.simulate

/** Ce que le cumulus aurait absorbé sur la période affichée. */
@Composable
fun HeaterCard(days: List<DayEnergy>, heater: WaterHeater, tariff: Tariff) =
    HeaterCard(remember(days, heater, tariff) { days.mapNotNull { it.simulate(heater, tariff) } })

@Composable
fun HeaterCard(results: List<HeaterResult>) = Card {
    Title("Cumulus sur le surplus (simulation)")
    if (results.isEmpty()) {
        Note("Il faut les mesures du Pro 3EM pour simuler le cumulus.")
        return@Card
    }
    val r = results.reduce { a, b -> a + b }
    @Composable fun line(name: String, value: Pair<String, String>) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), fontSize = 15.sp)
            Value(value, 18.sp)
        }
    }
    line("Surplus disponible", energy(r.surplusWh)); HorizontalDivider()
    line("Surplus absorbé par le cumulus", energy(r.fromSolarWh)); HorizontalDivider()
    line("Complément acheté au réseau", energy(r.fromGridWh)); HorizontalDivider()
    line("Durée de chauffe", (if (r.minutes < 60) "${r.minutes}" to "min" else "${r.minutes / 60} h %02d".format(r.minutes % 60) to "")); HorizontalDivider()
    line("Démarrages", "${r.starts}" to ""); HorizontalDivider()
    line("Économie estimée", euros(r.savings))
    Note("Comparé à la même eau chaude chauffée au tarif le plus bas du contrat. Si le cumulus chauffe déjà en journée, le surplus réel est un peu plus élevé.", Modifier.padding(top = 6.dp))
}

@Composable
fun HeaterForm(old: WaterHeater?, close: () -> Unit, save: (WaterHeater?) -> Unit) = Card {
    val d = old ?: WaterHeater()
    var power by remember { mutableStateOf("${d.powerW.toInt()}") }
    var daily by remember { mutableStateOf(price(d.dailyWh / 1000)) }
    var start by remember { mutableStateOf("${d.startW.toInt()}") }
    var stop by remember { mutableStateOf("${d.stopW.toInt()}") }
    fun read(text: String, range: ClosedFloatingPointRange<Double>) = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in range }
    val p = read(power, 300.0..9_000.0)
    val e = read(daily, 0.5..30.0)
    val on = read(start, 50.0..9_000.0)
    val off = read(stop, 0.0..9_000.0)
    // Juste après le démarrage, l'achat vaut puissance moins surplus : il doit rester sous le seuil d'arrêt.
    val unstable = p != null && on != null && off != null && p - on >= off
    Title("Simulation du cumulus")
    Note("Calcul sur tes mesures seulement. L'application ne commande aucun appareil.")
    HeaterField("Puissance du cumulus, en W (sur son étiquette)", power) { power = it }
    HeaterField("Eau chaude par jour, en kWh", daily) { daily = it }
    Note("Environ 5 kWh pour 100 L chauffés de 15 à 60 °C.")
    HeaterField("Démarrer au-dessus de ce surplus, en W", start) { start = it }
    HeaterField("Arrêter au-dessus de cet achat, en W", stop) { stop = it }
    if (unstable) Note("Avec ces seuils, le cumulus s'arrêterait juste après chaque démarrage. Augmente l'un des deux.", Modifier.padding(top = 8.dp))
    Row(Modifier.align(Alignment.End)) {
        if (old != null) TextButton({ save(null); close() }) { Text("Retirer") }
        TextButton(close) { Text("Annuler") }
        TextButton({ save(WaterHeater(p!!, e!! * 1000, on!!, off!!)); close() }, enabled = p != null && e != null && on != null && off != null && !unstable) { Text("Enregistrer") }
    }
}

@Composable
private fun HeaterField(label: String, value: String, change: (String) -> Unit) = OutlinedTextField(
    value, change, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(label) }, singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
)
