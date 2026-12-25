package fr.monsolaire.core

import kotlin.math.max

/** Plage horaire en minutes depuis minuit. Elle peut passer minuit, comme 22 h 30 à 6 h 30. */
data class TimeRange(val start: Int, val end: Int) {
    operator fun contains(minute: Int) = if (start <= end) minute in start until end else minute >= start || minute < end

    override fun toString() = "${clock(start)}-${clock(end)}"

    companion object {
        fun clock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)

        /** Accepte « 22:30 », « 22h30 », « 22h » ou « 22 ». */
        fun parseClock(text: String): Int? {
            val m = Regex("(\\d{1,2})(?:\\s*[h:]\\s*(\\d{2})?)?", RegexOption.IGNORE_CASE).matchEntire(text.trim()) ?: return null
            val hour = m.groupValues[1].toInt()
            val minute = m.groupValues[2].ifEmpty { "0" }.toInt()
            return if (hour <= 23 && minute <= 59) hour * 60 + minute else if (hour == 24 && minute == 0) 0 else null
        }

        fun parse(text: String): TimeRange? {
            val parts = text.split('-').map { parseClock(it) ?: return null }
            return if (parts.size == 2 && parts[0] != parts[1]) TimeRange(parts[0], parts[1]) else null
        }
    }
}

enum class Contract { BASE, PEAK_OFFPEAK }

/**
 * Prix TTC en €/kWh, hors abonnement. Défauts : Tarif Bleu 12 kVA au 1er août 2026,
 * avec les heures creuses du logement pour lequel l'application est faite.
 */
data class Tariff(
    val contract: Contract = Contract.PEAK_OFFPEAK,
    val base: Double = 0.1992,
    val peak: Double = 0.2142,
    val offPeak: Double = 0.1589,
    val offPeakRanges: List<TimeRange> = listOf(TimeRange(2 * 60 + 26, 7 * 60 + 26), TimeRange(11 * 60 + 56, 14 * 60 + 56)),
    /** Zéro tant que le surplus n'est pas vendu. */
    val sell: Double = 0.0,
) {
    fun isOffPeak(minute: Int) = contract == Contract.PEAK_OFFPEAK && offPeakRanges.any { minute in it }

    fun priceAt(minute: Int) = when {
        contract == Contract.BASE -> base
        isOffPeak(minute) -> offPeak
        else -> peak
    }
}

/** Montants d'une journée. Null quand les mesures nécessaires manquent. */
data class DayCost(
    val savings: Double?,
    val bought: Double?,
    val peakImportWh: Double?,
    val offPeakImportWh: Double?,
)

/**
 * Chaque créneau de 5 minutes est compté au prix de son heure. Quand une plage commence
 * en cours de créneau (2 h 26), l'énergie est partagée selon les minutes de chaque côté.
 */
fun DayEnergy.cost(t: Tariff): DayCost {
    var savings = 0.0
    var bought = 0.0
    var peak = 0.0
    var offPeak = 0.0
    var gridKnown = false
    var solarKnown = false
    for (p in curve) {
        val grid = p.gridW ?: continue
        gridKnown = true
        val minutes = p.clockMinute until p.clockMinute + SLOT_MINUTES
        val price = minutes.sumOf { t.priceAt(it) } / SLOT_MINUTES
        val offPeakShare = minutes.count { t.isOffPeak(it) }.toDouble() / SLOT_MINUTES
        val imported = max(0.0, grid) * SLOT_HOURS
        val exported = max(0.0, -grid) * SLOT_HOURS
        bought += imported * price / 1000
        offPeak += imported * offPeakShare
        peak += imported * (1 - offPeakShare)
        val solar = p.solarW ?: continue
        solarKnown = true
        savings += (max(0.0, solar * SLOT_HOURS - exported) * price + exported * t.sell) / 1000
    }
    return DayCost(
        savings.takeIf { solarKnown }, bought.takeIf { gridKnown },
        peak.takeIf { gridKnown }, offPeak.takeIf { gridKnown },
    )
}

private const val SLOT_MINUTES = (ShellyClient.SLOT_SEC / 60).toInt()
private const val SLOT_HOURS = ShellyClient.SLOT_SEC / 3600.0
