package fr.monsolaire.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.max
import kotlin.math.roundToLong

/** Bilan d'une journée tel que l'autre maison le reçoit, avec les montants calculés à son propre tarif. */
data class SharedDay(val energy: DayEnergy, val cost: DayCost, val contract: Contract, val heater: HeaterResult? = null) {
    fun withoutCurve() = copy(energy = energy.copy(curve = emptyList(), hours = emptyList()))
}

fun emptyDay(date: LocalDate) =
    DayEnergy(date, null, null, null, null, null, null, null, null, null, emptyList(), emptyList(), 0.0, false)

/**
 * Écriture compacte des journées : le relais limite un message à 4 096 octets. Les courbes sont
 * écrites en écarts d'un créneau à l'autre, puis l'ensemble est compressé.
 */
object SharedDays {
    private const val FORMAT = 1
    private const val SLOT_MIN = (ShellyClient.SLOT_SEC / 60).toInt()

    fun write(days: List<SharedDay>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(bytes)).use { out ->
            out.writeByte(FORMAT)
            out.long(days.size.toLong())
            days.forEach { out.day(it) }
            // Placée à la fin : les versions 1.7 et 1.8 s'arrêtent avant et lisent le reste normalement.
            if (days.any { it.heater != null }) days.forEach { out.heater(it.heater) }
        }
        return bytes.toByteArray()
    }

    /** Vide si le contenu vient d'une version plus récente ou n'est pas lisible. */
    fun read(bytes: ByteArray): List<SharedDay> = try {
        DataInputStream(InflaterInputStream(ByteArrayInputStream(bytes))).use { input ->
            if (input.readByte().toInt() != FORMAT) emptyList() else {
                val days = List(input.long().toInt()) { input.day() }
                try {
                    days.map { it.copy(heater = input.heater()) }
                } catch (_: EOFException) {
                    days
                }
            }
        }
    } catch (_: IOException) {
        emptyList()
    }

    /** Répartit les journées dans des paquets d'au plus [limit] octets. */
    fun pack(days: List<SharedDay>, limit: Int): List<ByteArray> {
        if (days.isEmpty()) return emptyList()
        val bytes = write(days)
        if (bytes.size <= limit) return listOf(bytes)
        // Une seule journée trop lourde part sans sa courbe.
        if (days.size == 1) return listOf(write(days.map { it.withoutCurve() }))
        return days.chunked((days.size + 1) / 2).flatMap { pack(it, limit) }
    }

    private fun DataOutputStream.day(d: SharedDay) {
        val e = d.energy
        long(e.date.toEpochDay())
        writeByte((if (d.contract == Contract.PEAK_OFFPEAK) 1 else 0) + (if (e.estimatedHours) 2 else 0))
        for (wh in listOf(e.productionWh, e.importWh, e.exportWh, e.homeWh, e.selfUsedWh, e.chargedWh, e.dischargedWh, d.cost.peakImportWh, d.cost.offPeakImportWh)) scaled(wh, 1)
        for (part in listOf(e.autonomy, e.selfConsumption, e.coverage)) scaled(part, 1_000)
        for (amount in listOf(d.cost.savings, d.cost.bought)) scaled(amount, 10_000)
        val curve = e.curve
        long(curve.size.toLong())
        var slot = 0
        curve.forEach { long((it.minuteOfDay / SLOT_MIN - slot).toLong()); slot = it.minuteOfDay / SLOT_MIN }
        column(curve.map { it.solarW?.roundToLong() })
        column(curve.map { it.gridW?.roundToLong() })
        // La consommation se déduit presque toujours des deux autres : seul l'écart est écrit.
        curve.forEach { p -> value(p.homeW?.let { it.roundToLong() - expectedHome(p.solarW?.roundToLong(), p.gridW?.roundToLong()) }) }
    }

    private fun DataInputStream.day(): SharedDay {
        val date = LocalDate.ofEpochDay(long())
        val flags = readByte().toInt()
        val wh = List(9) { scaled(1) }
        val part = List(3) { scaled(1_000) }
        val amount = List(2) { scaled(10_000) }
        val count = long().toInt()
        var slot = 0
        val minutes = List(count) { slot += long().toInt(); slot * SLOT_MIN }
        val solar = column(count)
        val grid = column(count)
        val zone = ZoneId.systemDefault()
        val midnight = date.atStartOfDay(zone)
        val curve = List(count) { i ->
            val home = value()?.let { it + expectedHome(solar[i], grid[i]) }
            val time = midnight.plusMinutes(minutes[i].toLong())
            CurvePoint(minutes[i], solar[i]?.toDouble(), home?.toDouble(), grid[i]?.toDouble(), time.hour * 60 + time.minute)
        }
        return SharedDay(
            DayEnergy(
                date, wh[0], wh[1], wh[2], wh[3], part[0], part[1], wh[4], wh[5], wh[6],
                hours(curve), curve, part[2] ?: 0.0, flags and 2 != 0,
            ),
            DayCost(amount[0], amount[1], wh[7], wh[8]),
            if (flags and 1 != 0) Contract.PEAK_OFFPEAK else Contract.BASE,
        )
    }

    private fun DataOutputStream.heater(h: HeaterResult?) {
        scaled(h?.surplusWh, 1)
        if (h == null) return
        for (wh in listOf(h.fromSolarWh, h.fromGridWh)) scaled(wh, 1)
        value(h.minutes.toLong())
        value(h.starts.toLong())
        scaled(h.savings, 10_000)
    }

    private fun DataInputStream.heater(): HeaterResult? {
        val surplus = scaled(1) ?: return null
        fun number() = scaled(1) ?: 0.0
        return HeaterResult(surplus, number(), number(), number().toInt(), number().toInt(), scaled(10_000) ?: 0.0)
    }

    private fun expectedHome(solar: Long?, grid: Long?) = max(max(0, grid ?: 0), (solar ?: 0) + (grid ?: 0))

    private fun hours(curve: List<CurvePoint>): List<HourEnergy> {
        if (curve.isEmpty()) return emptyList()
        val byHour = curve.groupBy { it.clockMinute / 60 }
        return (0..23).map { hour ->
            val points = byHour[hour].orEmpty()
            fun wh(power: (CurvePoint) -> Double) = points.sumOf(power) * SLOT_MIN / 60
            HourEnergy(
                hour,
                wh { p -> if (p.homeW == null) 0.0 else max(0.0, (p.solarW ?: 0.0) - max(0.0, -(p.gridW ?: 0.0))) },
                wh { max(0.0, it.gridW ?: 0.0) },
                wh { max(0.0, -(it.gridW ?: 0.0)) },
            )
        }
    }

    private fun DataOutputStream.column(values: List<Long?>) {
        var previous = 0L
        values.forEach { v -> value(v?.minus(previous)); if (v != null) previous = v }
    }

    private fun DataInputStream.column(count: Int): List<Long?> {
        var previous = 0L
        return List(count) { value()?.let { previous += it; previous } }
    }

    private fun DataOutputStream.scaled(v: Double?, factor: Int) = value(v?.let { (it * factor).roundToLong() })
    private fun DataInputStream.scaled(factor: Int) = value()?.let { it.toDouble() / factor }

    /** Zéro signifie « inconnu » ; les autres nombres sont décalés de un. */
    private fun DataOutputStream.value(v: Long?) = long(if (v == null) 0 else ((v shl 1) xor (v shr 63)) + 1)
    private fun DataInputStream.value(): Long? = long().let { if (it == 0L) null else (it - 1).let { n -> (n ushr 1) xor -(n and 1) } }

    private fun DataOutputStream.long(v: Long) {
        var rest = v
        while (rest and 0x7F.inv() != 0L) { writeByte((rest and 0x7F or 0x80).toInt()); rest = rest ushr 7 }
        writeByte(rest.toInt())
    }

    private fun DataInputStream.long(): Long {
        var value = 0L
        var shift = 0
        while (shift < 64) {
            val b = readUnsignedByte()
            value = value or ((b and 0x7F).toLong() shl shift)
            if (b < 0x80) return value
            shift += 7
        }
        throw IOException("Nombre trop long")
    }
}
