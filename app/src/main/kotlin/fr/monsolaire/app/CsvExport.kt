package fr.monsolaire.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import fr.monsolaire.core.Contract
import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.Tariff
import fr.monsolaire.core.cost
import java.io.File
import java.util.Locale

/** Tableau prêt pour un tableur français : point-virgule, virgule décimale, accents reconnus par Excel. */
data class CsvFile(val name: String, val content: String) {

    fun share(context: Context) {
        val folder = File(context.cacheDir, "exports").apply { deleteRecursively(); mkdirs() }
        val file = File(folder, name).apply { writeText(content) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Sans ClipData, l'écran de partage n'a pas le droit de lire le fichier.
        send.clipData = ClipData.newRawUri(name, uri)
        context.startActivity(Intent.createChooser(send, null))
    }

    companion object {
        /** Une ligne par heure pour un seul jour, sinon une ligne par jour. Une case vide est une mesure absente. */
        fun of(days: List<DayEnergy>, hourly: Boolean, tariff: Tariff, demo: Boolean): CsvFile {
            val rows = if (hourly) hours(days.first()) else days(days, tariff)
            val span = listOf(days.first().date, days.last().date).distinct().joinToString("_")
            return CsvFile(
                "mon-solaire${if (demo) "-demo" else ""}_$span.csv",
                rows.joinToString("\r\n", prefix = "\uFEFF", postfix = "\r\n") { it.joinToString(";") },
            )
        }

        private fun hours(day: DayEnergy) = listOf(
            listOf("Date", "Heure", "Solaire utilisé (kWh)", "Acheté au réseau (kWh)", "Renvoyé au réseau (kWh)"),
        ) + day.hours.filter { h -> day.curve.any { it.clockMinute / 60 == h.hour } }.map {
            listOf("${day.date}", "%02d:00".format(Locale.ROOT, it.hour), kwh(it.selfUsedWh), kwh(it.importWh), kwh(it.exportWh))
        }

        private fun days(days: List<DayEnergy>, tariff: Tariff): List<List<String>> {
            val split = tariff.contract == Contract.PEAK_OFFPEAK
            val battery = days.any { it.chargedWh != null }
            val header = buildList {
                add("Date"); add("Production solaire (kWh)"); add("Solaire utilisé sur place (kWh)")
                add("Renvoyé au réseau (kWh)"); add("Acheté au réseau (kWh)")
                if (split) { add("Acheté en heures pleines (kWh)"); add("Acheté en heures creuses (kWh)") }
                add("Consommation totale (kWh)"); add("Coût de l'achat hors abonnement (€)"); add("Économies estimées (€)")
                add("Autonomie (%)"); add("Autoconsommation (%)")
                if (battery) { add("Stocké en batterie (kWh)"); add("Rendu par la batterie (kWh)") }
                add("Part de la journée mesurée (%)")
            }
            return listOf(header) + days.map { d ->
                val c = d.cost(tariff)
                buildList {
                    add("${d.date}"); add(kwh(d.productionWh)); add(kwh(d.selfUsedWh))
                    add(kwh(d.exportWh)); add(kwh(d.importWh))
                    if (split) { add(kwh(c.peakImportWh)); add(kwh(c.offPeakImportWh)) }
                    add(kwh(d.homeWh)); add(number(c.bought, 2)); add(number(c.savings, 2))
                    add(number(d.autonomy?.times(100), 1)); add(number(d.selfConsumption?.times(100), 1))
                    if (battery) { add(kwh(d.chargedWh)); add(kwh(d.dischargedWh)) }
                    add(number(d.coverage * 100, 0))
                }
            }
        }

        private fun kwh(wh: Double?) = number(wh?.div(1000), 3)
        private fun number(v: Double?, decimals: Int) = v?.let { "%.${decimals}f".format(Locale.FRANCE, it) }.orEmpty()
    }
}
