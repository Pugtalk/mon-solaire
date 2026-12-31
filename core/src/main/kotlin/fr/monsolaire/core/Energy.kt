package fr.monsolaire.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Relevé périodique conservé sur le téléphone. */
data class Sample(
    val timeMs: Long,
    val gridW: Double?,
    val solarW: Double?,
    /** Compteur cumulé de production, quand la prise mesure les panneaux. */
    val solarCounterWh: Double?,
    val storageW: Double?,
)

data class HourEnergy(
    val hour: Int,
    val selfUsedWh: Double,
    val importWh: Double,
    val exportWh: Double,
)

/** Puissances moyennes sur un créneau de 5 minutes, pour la courbe de la journée. */
data class CurvePoint(
    /** Minutes écoulées depuis minuit. */
    val minuteOfDay: Int,
    val solarW: Double?,
    val homeW: Double?,
    val gridW: Double?,
    /** Heure lue sur l'horloge, en minutes. Elle diffère les jours de changement d'heure. */
    val clockMinute: Int = minuteOfDay,
)

data class DayEnergy(
    val date: LocalDate,
    val productionWh: Double?,
    val importWh: Double?,
    val exportWh: Double?,
    /** Consommation, sur les créneaux où réseau et production sont tous deux connus. */
    val homeWh: Double?,
    val autonomy: Double?,
    val selfConsumption: Double?,
    /** Production consommée sur place, sur les mêmes créneaux que [homeWh]. */
    val selfUsedWh: Double?,
    /** Énergie entrée dans la batterie, puis rendue par elle. Null sans batterie mesurée. */
    val chargedWh: Double?,
    val dischargedWh: Double?,
    val hours: List<HourEnergy>,
    val curve: List<CurvePoint>,
    /** Part de la journée écoulée pour laquelle le bilan est connu, de 0 à 1. */
    val coverage: Double,
    /** Une partie des horaires de production est estimée (longue absence du téléphone). */
    val estimatedHours: Boolean,
)

private const val SLOT_MS = ShellyClient.SLOT_SEC * 1000
private const val MAX_POWER_GAP_MS = 35 * 60_000L
private const val MAX_SOLAR_W = 36_000.0
private const val LONG_GAP_MS = 60 * 60_000L

/**
 * Calcule le bilan d'une journée par créneaux de 5 minutes.
 *
 * Réseau : l'historique du Pro 3EM est prioritaire, les relevés du téléphone complètent.
 * Production : la différence du compteur de la prise est exacte même après une absence ;
 * à défaut, la puissance est intégrée entre deux relevés assez proches.
 *
 * [coarseCounter] : compteur trop arrondi pour la courbe, utilisé seulement pour les absences.
 *
 * [samples] doit être trié, et peut déborder du jour pour en raccorder les bords.
 */
fun computeDay(date: LocalDate, zone: ZoneId, nowMs: Long, samples: List<Sample>, gridSlots: List<GridSlot>, coarseCounter: Boolean = false): DayEnergy {
    val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val count = ((end - start) / SLOT_MS).toInt()
    val production = SlotSeries(start, count)
    val gridFromPhone = SlotSeries(start, count)
    val storage = SlotSeries(start, count)
    var estimated = false

    samples.zipWithNext { a, b ->
        val gap = b.timeMs - a.timeMs
        if (gap <= 0) return@zipWithNext
        val counterDelta = if (a.solarCounterWh != null && b.solarCounterWh != null) b.solarCounterWh - a.solarCounterWh else null
        val usePower = coarseCounter && gap <= MAX_POWER_GAP_MS && a.solarW != null && b.solarW != null
        // Un saut impossible vient d'un changement d'appareil, pas des panneaux.
        val possible = counterDelta != null && counterDelta in 0.0..(MAX_SOLAR_W * gap / 3_600_000 + 100)
        if (possible && counterDelta != null && !usePower) {
            val long = gap > LONG_GAP_MS
            if (long && counterDelta > 0 && b.timeMs > start && a.timeMs < end) estimated = true
            production.add(a.timeMs, b.timeMs, counterDelta) { if (long) daylight(it, zone) else 1.0 }
        } else if (gap <= MAX_POWER_GAP_MS) {
            production.addPower(a.timeMs, b.timeMs, a.solarW, b.solarW)
        }
        if (gap <= MAX_POWER_GAP_MS) {
            gridFromPhone.addPower(a.timeMs, b.timeMs, a.gridW, b.gridW)
            storage.addPower(a.timeMs, b.timeMs, a.storageW, b.storageW)
        }
    }

    if (bridgeCounter(samples, production, zone, start, end)) estimated = true

    val gridHistory = arrayOfNulls<Double>(count)
    gridSlots.forEach { s ->
        val i = Math.floorDiv(s.startSec * 1000 - start, SLOT_MS)
        if (i in 0 until count) gridHistory[i.toInt()] = s.netWh
    }

    var prodTotal: Double? = null
    var importTotal: Double? = null
    var exportTotal: Double? = null
    var home = 0.0
    var homeImport = 0.0
    var knownProduction = 0.0
    var selfUsedTotal = 0.0
    var knownSlots = 0
    val self = DoubleArray(24)
    val imported = DoubleArray(24)
    val exported = DoubleArray(24)

    val curve = ArrayList<CurvePoint>(count)

    for (i in 0 until count) {
        val time = Instant.ofEpochMilli(start + i * SLOT_MS).atZone(zone)
        val hour = time.hour
        val prod = production[i]
        val net = gridHistory[i] ?: gridFromPhone[i]
        if (prod != null) prodTotal = (prodTotal ?: 0.0) + prod
        val imp = net?.let { max(0.0, it) }
        val exp = net?.let { max(0.0, -it) }
        if (imp != null && exp != null) {
            importTotal = (importTotal ?: 0.0) + imp
            exportTotal = (exportTotal ?: 0.0) + exp
            imported[hour] += imp
            exported[hour] += exp
        }
        val slotHome = if (prod != null && net != null) max(max(0.0, net), prod + net + (storage[i] ?: 0.0)) else null
        if (prod != null || net != null) {
            curve += CurvePoint((i * SLOT_MS / 60_000).toInt(), prod?.toWatts(), slotHome?.toWatts(), net?.toWatts(), hour * 60 + time.minute)
        }
        if (slotHome != null && prod != null && imp != null && exp != null) {
            val selfUsed = max(0.0, prod - exp)
            knownSlots++
            home += slotHome
            homeImport += imp
            knownProduction += prod
            selfUsedTotal += selfUsed
            self[hour] += selfUsed
        }
    }

    val elapsed = ((min(nowMs, end) - start) / SLOT_MS).coerceIn(0L, count.toLong())
    return DayEnergy(
        date = date,
        productionWh = prodTotal,
        importWh = importTotal,
        exportWh = exportTotal,
        homeWh = home.takeIf { knownSlots > 0 },
        autonomy = if (home > 0) (1 - homeImport / home).coerceIn(0.0, 1.0) else null,
        selfConsumption = if (knownProduction > 0) (selfUsedTotal / knownProduction).coerceIn(0.0, 1.0) else null,
        selfUsedWh = selfUsedTotal.takeIf { knownSlots > 0 },
        chargedWh = storage.sum { max(0.0, -it) },
        dischargedWh = storage.sum { max(0.0, it) },
        curve = curve,
        hours = (0..23).map { HourEnergy(it, self[it], imported[it], exported[it]) },
        coverage = if (elapsed > 0) min(1.0, knownSlots.toDouble() / elapsed) else 0.0,
        estimatedHours = estimated,
    )
}

/**
 * Rattrape la production quand le compteur est resté illisible alors que d'autres relevés avaient lieu,
 * par exemple le réseau lu à distance pendant que l'onduleur n'est joignable qu'à la maison.
 * Ce qui n'a pas été vu entre deux lectures du compteur est réparti sur les seuls moments non mesurés.
 * Renvoie vrai si une partie de la journée en devient estimée.
 */
private fun bridgeCounter(samples: List<Sample>, production: SlotSeries, zone: ZoneId, start: Long, end: Long): Boolean {
    var estimated = false
    val known = samples.indices.filter { samples[it].solarCounterWh != null }
    known.zipWithNext { i, j ->
        if (j == i + 1) return@zipWithNext
        val span = samples[j].timeMs - samples[i].timeMs
        val delta = samples[j].solarCounterWh!! - samples[i].solarCounterWh!!
        if (delta !in 0.0..(MAX_SOLAR_W * span / 3_600_000 + 100)) return@zipWithNext
        val (measured, missing) = (i until j).map { samples[it] to samples[it + 1] }.partition { (a, b) ->
            b.timeMs - a.timeMs <= MAX_POWER_GAP_MS && a.solarW != null && b.solarW != null
        }
        val seen = measured.sumOf { (a, b) -> (a.solarW!! + b.solarW!!) / 2 * (b.timeMs - a.timeMs) / 3_600_000.0 }
        val rest = max(0.0, delta - seen)
        val weights = missing.map { (a, b) -> (a.timeMs until b.timeMs step SLOT_MS).sumOf { daylight(it + min(SLOT_MS, b.timeMs - it) / 2, zone) * min(SLOT_MS, b.timeMs - it) } }
        val total = weights.sum()
        if (total <= 0) return@zipWithNext
        missing.forEachIndexed { k, (a, b) ->
            val energy = rest * weights[k] / total
            production.add(a.timeMs, b.timeMs, energy) { daylight(it, zone) }
            if (energy > 100 && b.timeMs > start && a.timeMs < end) estimated = true
        }
    }
    return estimated
}

private fun Double.toWatts() = this * 3600 / ShellyClient.SLOT_SEC

/** Forme approximative d'une journée ensoleillée, pour répartir une production cumulée. */
private fun daylight(timeMs: Long, zone: ZoneId): Double {
    val t = Instant.ofEpochMilli(timeMs).atZone(zone)
    val h = t.hour + t.minute / 60.0
    return if (h in 7.0..20.0) sin(PI * (h - 7) / 13) else 0.0
}

/** Énergie en Wh par créneau ; un créneau couvert à moins de moitié reste inconnu. */
private class SlotSeries(private val startMs: Long, private val count: Int) {
    private val wh = DoubleArray(count)
    private val coveredMs = LongArray(count)

    operator fun get(i: Int): Double? = if (coveredMs[i] * 2 >= SLOT_MS) wh[i] else null

    fun sum(part: (Double) -> Double): Double? =
        (0 until count).mapNotNull { get(it) }.takeIf { it.isNotEmpty() }?.sumOf(part)

    fun addPower(from: Long, to: Long, w1: Double?, w2: Double?) {
        if (w1 == null || w2 == null) return
        add(from, to, (w1 + w2) / 2 * (to - from) / 3_600_000.0) { 1.0 }
    }

    /** Répartit [energy] entre [from] et [to] selon [weight], y compris hors de la journée. */
    fun add(from: Long, to: Long, energy: Double, weight: (Long) -> Double) {
        val first = Math.floorDiv(from - startMs, SLOT_MS)
        val last = Math.floorDiv(to - 1 - startMs, SLOT_MS)
        fun overlap(i: Long) = min(to, startMs + (i + 1) * SLOT_MS) - max(from, startMs + i * SLOT_MS)
        fun share(i: Long) = overlap(i) * weight(startMs + i * SLOT_MS + SLOT_MS / 2)
        var total = 0.0
        for (i in first..last) total += share(i)
        for (i in max(first, 0)..min(last, count - 1L)) {
            val part = if (total > 0) share(i) / total else overlap(i).toDouble() / (to - from)
            wh[i.toInt()] += energy * part
            coveredMs[i.toInt()] += overlap(i)
        }
    }
}
