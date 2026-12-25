package fr.monsolaire.core

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnergyTest {
    private val zone = ZoneId.of("Europe/Paris")
    private val day = LocalDate.of(2026, 6, 10)
    private val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun h(h: Double) = start + (h * 3_600_000).toLong()
    private val end = h(24.0)

    @Test fun `autonomie et autoconsommation depuis les releves`() {
        // 10 h à 14 h : 1000 W produits. Réseau : -400 W pendant 2 h, puis +500 W pendant 2 h.
        val samples = (0..16).map { i ->
            val t = 10 + i * 0.25
            Sample(h(t), null, 1000.0, null, null)
        }
        val slots = (0 until 48).map { GridSlot(h(10.0) / 1000 + it * 300L, if (it < 24) -400 / 12.0 else 500 / 12.0) }
        val d = computeDay(day, zone, end, samples, slots)
        assertEquals(4000.0, d.productionWh!!, 1.0)
        assertEquals(800.0, d.exportWh!!, 1.0)
        assertEquals(1000.0, d.importWh!!, 1.0)
        assertEquals(4200.0, d.homeWh!!, 1.0)
        assertEquals(1 - 1000 / 4200.0, d.autonomy!!, 0.001)
        assertEquals(0.8, d.selfConsumption!!, 0.001)
        assertEquals(600.0, d.hours[10].selfUsedWh, 1.0)
        assertEquals(4 / 24.0, d.coverage, 0.01)
        assertEquals(48, d.curve.size)
        assertEquals(CurvePoint(600, 1000.0, 600.0, -400.0).toString(), d.curve[0].copy(solarW = Math.round(d.curve[0].solarW!!).toDouble(), homeW = Math.round(d.curve[0].homeW!!).toDouble(), gridW = Math.round(d.curve[0].gridW!!).toDouble()).toString())
    }

    @Test fun `le compteur de la prise reste exact apres une longue absence`() {
        val samples = listOf(
            Sample(h(-1.0), null, 0.0, 1000.0, null),
            Sample(h(8.0), null, 100.0, 1050.0, null),
            Sample(h(18.0), null, 200.0, 4050.0, null),
            Sample(h(25.0), null, 0.0, 4150.0, null),
        )
        val d = computeDay(day, zone, end, samples, emptyList())
        assertEquals(3150.0, d.productionWh!!, 2.0)
        assertTrue(d.estimatedHours)
        assertNull(d.autonomy)
    }

    @Test fun `un trou sans compteur reste inconnu`() {
        val d = computeDay(day, zone, end, listOf(Sample(h(9.0), 100.0, 500.0, null, null), Sample(h(15.0), 100.0, 500.0, null, null)), emptyList())
        assertNull(d.productionWh)
        assertNull(d.importWh)
        assertEquals(0.0, d.coverage, 0.0)
    }

    @Test fun `batterie chargee puis dechargee`() {
        val samples = (0..8).map { i -> Sample(h(12 + i * 0.25), 100.0, 800.0, null, if (i <= 4) -400.0 else 200.0) }
        val d = computeDay(day, zone, end, samples, emptyList())
        assertEquals(400.0, d.chargedWh!!, 30.0)
        assertEquals(150.0, d.dischargedWh!!, 30.0)
        assertEquals(500.0, d.curve.first().homeW!!, 1.0) // 800 produits + 100 achetés - 400 en charge
        assertNull(computeDay(day, zone, end, emptyList(), emptyList()).chargedWh)
    }

    @Test fun `remise a zero du compteur`() {
        val d = computeDay(day, zone, end, listOf(
            Sample(h(12.0), null, 600.0, 9000.0, null), Sample(h(12.25), null, 600.0, 10.0, null)), emptyList())
        assertEquals(150.0, d.productionWh!!, 0.5)
    }

    @Test fun `changement d'heure`() {
        val dst = LocalDate.of(2026, 10, 25)
        val s = dst.atStartOfDay(zone).toInstant().epochSecond
        val slots = (0 until 25 * 12).map { GridSlot(s + it * 300L, 10.0) }
        val d = computeDay(dst, zone, Long.MAX_VALUE, emptyList(), slots)
        assertEquals(3000.0, d.importWh!!, 0.1)
        assertEquals(240.0, d.hours[2].importWh, 0.1)
    }
}
