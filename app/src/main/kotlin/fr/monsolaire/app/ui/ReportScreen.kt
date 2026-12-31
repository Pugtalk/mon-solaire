package fr.monsolaire.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.monsolaire.app.AppSettings
import fr.monsolaire.app.CsvFile
import fr.monsolaire.app.FamilyState
import fr.monsolaire.app.R
import fr.monsolaire.core.Contract
import fr.monsolaire.core.DayCost
import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.Tariff
import fr.monsolaire.core.cost
import fr.monsolaire.core.emptyDay
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

enum class Period(val label: String) { DAY("Jour"), WEEK("Semaine"), MONTH("Mois"), YEAR("Année") }

private fun format(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.FRANCE)

internal fun Period.start(d: LocalDate): LocalDate = when (this) {
    Period.DAY -> d
    Period.WEEK -> d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    Period.MONTH -> d.withDayOfMonth(1)
    Period.YEAR -> d.withDayOfYear(1)
}

internal fun Period.move(d: LocalDate, by: Long): LocalDate = when (this) {
    Period.DAY -> d.plusDays(by)
    Period.WEEK -> d.plusWeeks(by)
    Period.MONTH -> d.plusMonths(by)
    Period.YEAR -> d.plusYears(by)
}

private fun Period.title(start: LocalDate) = when (this) {
    Period.DAY -> start.format(format("EEE d MMM yyyy"))
    Period.WEEK -> "${start.format(format("d MMM"))} – ${start.plusDays(6).format(format("d MMM"))}"
    Period.MONTH -> start.format(format("MMMM yyyy"))
    Period.YEAR -> "${start.year}"
}

/** Total d'une période. L'autonomie est recalculée sur les énergies, pas moyennée entre jours. */
internal data class Totals(
    val production: Double?, val imported: Double?, val exported: Double?, val home: Double?,
    val selfUsed: Double?, val autonomy: Double?, val selfConsumption: Double?, val savings: Double?,
    val charged: Double?, val discharged: Double?,
    val bought: Double?, val peakImport: Double?, val offPeakImport: Double?,
)

internal fun totals(days: List<DayEnergy>, tariff: Tariff) = totals(days) { it.cost(tariff) }

internal fun totals(days: List<DayEnergy>, cost: (DayEnergy) -> DayCost): Totals {
    val costs = days.map(cost)
    fun amount(v: (DayCost) -> Double?) = costs.mapNotNull(v).takeIf { it.isNotEmpty() }?.sum()
    fun sum(v: (DayEnergy) -> Double?) = days.mapNotNull(v).takeIf { it.isNotEmpty() }?.sum()
    fun ratio(share: (DayEnergy) -> Double?, of: (DayEnergy) -> Double?): Double? {
        val known = days.filter { share(it) != null && (of(it) ?: 0.0) > 0 }
        val total = known.sumOf { of(it)!! }
        return if (total > 0) known.sumOf { share(it)!! * of(it)!! } / total else null
    }
    return Totals(
        sum { it.productionWh }, sum { it.importWh }, sum { it.exportWh }, sum { it.homeWh }, sum { it.selfUsedWh },
        ratio({ it.autonomy }, { it.homeWh }), ratio({ it.selfConsumption }, { it.productionWh }), amount { it.savings },
        sum { it.chargedWh }, sum { it.dischargedWh },
        amount { it.bought }, amount { it.peakImportWh }, amount { it.offPeakImportWh },
    )
}

@Composable
fun ReportScreen(settings: AppSettings, today: LocalDate, load: (List<LocalDate>) -> Flow<List<DayEnergy>>) = Report(
    today, load, settings.tariff.contract, remember(settings.tariff) { { it.cost(settings.tariff) } },
    "Les relevés commencent quand tes appareils sont ajoutés.",
) { days, hourly ->
    settings.heater?.let { HeaterCard(days, it, settings.tariff) }
    ExportCard(hourly) { CsvFile.of(days, hourly, settings.tariff, settings.demo) }
}

/** Rapport de l'autre maison, avec les journées déjà reçues. */
@Composable
fun OtherReport(state: FamilyState, today: LocalDate) {
    val days = state.days
    Report(
        today, remember(days) { { dates -> flowOf(dates.map { days[it]?.energy ?: emptyDay(it) }) } },
        days.maxByOrNull { it.key }?.value?.contract ?: Contract.BASE,
        remember(days) { { days[it.date]?.cost ?: DayCost(null, null, null, null) } },
        if (days.isEmpty()) WAITING_DAYS else "L'autre téléphone n'a rien envoyé pour ces dates.",
    ) { shown, _ ->
        // Simulée sur l'autre téléphone, avec ses réglages et ses courbes complètes.
        val results = shown.mapNotNull { days[it.date]?.heater }
        if (results.isNotEmpty()) HeaterCard(results)
    }
}

@Composable
private fun Report(
    today: LocalDate, load: (List<LocalDate>) -> Flow<List<DayEnergy>>, contract: Contract, cost: (DayEnergy) -> DayCost,
    empty: String, export: @Composable (List<DayEnergy>, Boolean) -> Unit = { _, _ -> },
) {
    var period by rememberSaveable { mutableStateOf(Period.DAY) }
    var anchor by rememberSaveable { mutableStateOf(today) }
    val start = period.start(anchor)
    val dates = remember(period, start, today) {
        generateSequence(start) { it.plusDays(1) }.takeWhile { it < period.move(start, 1) && it <= today }.toList()
    }
    var days by remember(dates) { mutableStateOf<List<DayEnergy>?>(null) }
    LaunchedEffect(dates, load) { load(dates).collect { days = it } }

    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        Period.entries.forEachIndexed { i, p ->
            SegmentedButton(p == period, { period = p }, SegmentedButtonDefaults.itemShape(i, Period.entries.size), icon = {}) {
                Text(p.label, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ anchor = period.move(start, -1) }) { Icon(painterResource(R.drawable.ic_prev), "Période précédente") }
        Text(
            period.title(start), Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.Medium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        IconButton({ anchor = minOf(today, period.move(start, 1)) }, enabled = period.move(start, 1) <= today) {
            Icon(painterResource(R.drawable.ic_next), "Période suivante")
        }
    }

    val d = days
    if (d == null) {
        Column(Modifier.fillMaxWidth().padding(48.dp), horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator() }
        return
    }
    val t = remember(d, cost) { totals(d, cost) }
    if (t.production == null && t.imported == null) {
        Card { Text("Aucune mesure sur cette période."); Note(empty) }
        return
    }
    Shares(t.autonomy, t.selfConsumption)
    if (period == Period.DAY) {
        if (d.first().curve.isEmpty()) Note("Le détail heure par heure de cette journée n'a pas été reçu.")
        else {
            DayCurveCard(d.first())
            BarsCard("Énergie par heure", d.first().hours.map {
                EnergyBar("${it.hour}h", "De ${it.hour} h à ${it.hour + 1} h", it.selfUsedWh, it.importWh, it.exportWh)
            })
        }
    } else if (period == Period.YEAR) {
        BarsCard("Énergie par mois", d.groupBy { YearMonth.from(it.date) }.map { (m, list) ->
            bar(m.format(format("MMM")).take(4), m.format(format("MMMM")), list)
        })
    } else {
        val label = if (period == Period.WEEK) "EEE" else "d"
        BarsCard("Énergie par jour", d.map { bar(it.date.format(format(label)), it.date.format(format("EEEE d MMMM")), listOf(it)) })
    }
    TotalsCard(t, contract)
    export(d, period == Period.DAY)
    if (period == Period.DAY) Coverage(d.first())
    else Note("Les jours sans relevé ne sont pas comptés dans ces totaux.")
}

private fun bar(label: String, title: String, days: List<DayEnergy>) =
    EnergyBar(label, title, days.sumOf { it.selfUsedWh ?: 0.0 }, days.sumOf { it.importWh ?: 0.0 }, days.sumOf { it.exportWh ?: 0.0 })

@Composable
private fun DayCurveCard(d: DayEnergy) = Card {
    var solar by rememberSaveable { mutableStateOf(true) }
    var home by rememberSaveable { mutableStateOf(true) }
    var grid by rememberSaveable { mutableStateOf(true) }
    var selected by remember(d.date) { mutableStateOf<Int?>(null) }
    // Le touché s'arrête à la dernière mesure : au-delà, il n'y a rien à lire.
    val at = selected?.coerceAtMost(d.curve.lastOrNull()?.minuteOfDay ?: 0)
    val point = d.curve.firstOrNull { it.minuteOfDay == at }
    Title(if (at == null) "Puissance sur 24 h" else "À %d h %02d".format(at / 60, at % 60))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SeriesChip("Solaire", Palette.solar, solar, point?.solarW, at != null) { solar = !solar }
        SeriesChip("Conso.", Palette.home, home, point?.homeW, at != null) { home = !home }
        SeriesChip("Réseau", Palette.grid, grid, point?.gridW, at != null) { grid = !grid }
    }
    DayCurve(
        d.curve,
        buildList {
            if (grid) add(CurveSeries(Palette.grid) { it.gridW })
            if (home) add(CurveSeries(Palette.home) { it.homeW })
            if (solar) add(CurveSeries(Palette.solar) { it.solarW })
        },
        at, { selected = it }, Modifier.padding(top = 8.dp),
    )
    Note("Réseau sous zéro : le surplus part vers le réseau.", Modifier.padding(top = 6.dp))
}

@Composable
private fun SeriesChip(name: String, color: androidx.compose.ui.graphics.Color, on: Boolean, value: Double?, showValue: Boolean, toggle: () -> Unit) =
    FilterChip(on, toggle, label = {
        Column(Modifier.padding(vertical = 4.dp)) {
            LegendDot(if (on) color else Palette.line, name)
            if (showValue) Text(watts(value).flat(), fontSize = 14.sp)
        }
    })

@Composable
private fun BarsCard(title: String, bars: List<EnergyBar>) = Card {
    var selected by remember(title, bars.size, bars.firstOrNull()?.title) { mutableStateOf<Int?>(null) }
    val b = selected?.let { bars.getOrNull(it) }
    Title(b?.title?.replaceFirstChar { it.uppercase() } ?: title)
    fun text(name: String, v: Double?) = if (v == null) name else "$name ${energy(v).flat()}"
    LegendDot(Palette.solar, text("Solaire utilisé", b?.selfUsedWh))
    LegendDot(Palette.grid, text("Depuis le réseau", b?.importWh))
    LegendDot(Palette.home, text("Vers le réseau", b?.exportWh))
    EnergyBars(bars, selected, { selected = it }, Modifier.padding(top = 10.dp))
}

@Composable
private fun ExportCard(hourly: Boolean, csv: () -> CsvFile) = Card {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<CsvFile?>(null) }
    var failed by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val file = pending
        if (uri != null && file != null) failed = try {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(file.content.toByteArray()) }
            false
        } catch (_: java.io.IOException) {
            true
        }
    }
    Title("Exporter en CSV")
    Note(if (hourly) "Une ligne par heure, pour Excel ou Google Sheets." else "Une ligne par jour, pour Excel ou Google Sheets.")
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton({ csv().let { pending = it; save.launch(it.name) } }, Modifier.weight(1f)) { Text("Enregistrer") }
        Button({ csv().share(context) }, Modifier.weight(1f)) { Text("Partager") }
    }
    if (failed) Note("Le fichier n'a pas pu être enregistré. Essaie un autre dossier.")
}

@Composable
private fun TotalsCard(t: Totals, contract: Contract) = Card {
    Title("Totaux")
    @Composable fun line(name: String, value: Pair<String, String>) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.weight(1f), fontSize = 15.sp)
            Value(value, 18.sp)
        }
    }
    line("Production solaire", energy(t.production)); HorizontalDivider()
    line("Solaire utilisé sur place", energy(t.selfUsed)); HorizontalDivider()
    line("Renvoyé au réseau", energy(t.exported)); HorizontalDivider()
    line("Acheté au réseau", energy(t.imported)); HorizontalDivider()
    if (contract == Contract.PEAK_OFFPEAK) {
        line("dont heures pleines", energy(t.peakImport)); HorizontalDivider()
        line("dont heures creuses", energy(t.offPeakImport)); HorizontalDivider()
    }
    line("Coût de l'achat, hors abonnement", euros(t.bought)); HorizontalDivider()
    line("Consommation totale", energy(t.home)); HorizontalDivider()
    if (t.charged != null) {
        line("Stocké en batterie", energy(t.charged)); HorizontalDivider()
        line("Rendu par la batterie", energy(t.discharged)); HorizontalDivider()
    }
    line("Économies estimées", euros(t.savings)); HorizontalDivider()
    line("CO₂ évité (moyenne RTE 2025)", (t.production?.let { "%.2f".format(Locale.FRANCE, it / 1000 * CO2_KG_PER_KWH) } ?: UNKNOWN) to "kg")
    Spacer(Modifier.height(2.dp))
}

/** Intensité de l'électricité consommée en France en 2025 : 20,0 g/kWh (RTE, bilan électrique 2025). */
private const val CO2_KG_PER_KWH = 0.020
