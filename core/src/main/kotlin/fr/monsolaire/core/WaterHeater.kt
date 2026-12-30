package fr.monsolaire.core

import kotlin.math.max
import kotlin.math.min

/** Cumulus imaginé pour la simulation. Rien ici ne commande un appareil. */
data class WaterHeater(
    val powerW: Double = 1_650.0,
    /** Énergie à remettre chaque jour dans le ballon. Au-delà, le thermostat coupe. */
    val dailyWh: Double = 5_000.0,
    /** Démarre après 5 minutes de surplus supérieur à cette puissance. */
    val startW: Double = 800.0,
    /** S'arrête après 5 minutes d'achat supérieur à cette puissance. */
    val stopW: Double = 1_100.0,
)

data class HeaterResult(
    /** Surplus renvoyé au réseau sans le cumulus. */
    val surplusWh: Double,
    /** Part de ce surplus que le cumulus aurait absorbée. */
    val fromSolarWh: Double,
    /** Complément acheté au réseau pendant la chauffe solaire. */
    val fromGridWh: Double,
    val minutes: Int,
    val starts: Int,
    /** Écart avec la même chaleur achetée au tarif le plus bas du contrat. */
    val savings: Double,
) {
    operator fun plus(o: HeaterResult) = HeaterResult(
        surplusWh + o.surplusWh, fromSolarWh + o.fromSolarWh, fromGridWh + o.fromGridWh,
        minutes + o.minutes, starts + o.starts, savings + o.savings,
    )
}

/**
 * Rejoue une journée mesurée comme si le cumulus suivait le surplus, par créneaux de 5 minutes.
 * La décision prise sur un créneau s'applique au suivant, comme le délai de 5 minutes prévu.
 * Null si le réseau n'a pas été mesuré.
 */
fun DayEnergy.simulate(heater: WaterHeater, tariff: Tariff): HeaterResult? {
    val points = curve.filter { it.gridW != null }
    if (points.isEmpty()) return null
    val usualPrice = if (tariff.contract == Contract.BASE) tariff.base else min(tariff.peak, tariff.offPeak)
    var on = false
    var previous: Int? = null
    var room = heater.dailyWh
    var total = HeaterResult(0.0, 0.0, 0.0, 0, 0, 0.0)
    for (p in points) {
        val net = p.gridW!!
        // Sans mesure, la commande s'arrête par sécurité.
        if (previous != null && p.minuteOfDay - previous > SLOT_MIN) on = false
        previous = p.minuteOfDay
        val surplus = max(0.0, -net)
        var solar = 0.0
        var bought = 0.0
        var used = 0.0
        if (on && room > 0) {
            // Le thermostat peut couper avant la fin du créneau.
            used = min(1.0, room / (heater.powerW * SLOT_H))
            solar = min(surplus, heater.powerW) * SLOT_H * used
            bought = heater.powerW * SLOT_H * used - solar
            room -= solar + bought
            if (room < 0.01) room = 0.0
        }
        val price = (p.clockMinute until p.clockMinute + SLOT_MIN).sumOf { tariff.priceAt(it) } / SLOT_MIN
        val saved = ((solar + bought) * usualPrice - bought * price - solar * tariff.sell) / 1000
        val wasOn = on
        on = room > 0 && if (on) net + heater.powerW <= heater.stopW else surplus > heater.startW
        total += HeaterResult(surplus * SLOT_H, solar, bought, (used * SLOT_MIN).toInt(), if (on && !wasOn) 1 else 0, saved)
    }
    return total
}

private const val SLOT_MIN = (ShellyClient.SLOT_SEC / 60).toInt()
private const val SLOT_H = ShellyClient.SLOT_SEC / 3600.0
