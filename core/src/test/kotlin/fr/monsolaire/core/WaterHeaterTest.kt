package fr.monsolaire.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WaterHeaterTest {
    private val fixed = Tariff(contract = Contract.BASE, base = 0.20)
    private val heater = WaterHeater()

    private fun day(grid: (Int) -> Double?) = emptyDay(LocalDate.of(2026, 6, 10))
        .copy(curve = (0 until 288).map { CurvePoint(it * 5, null, null, grid(it)) })

    @Test fun `surplus constant jusqu'a l'eau chaude`() {
        // 2 000 W de surplus pendant 5 h : le ballon est plein après 5 kWh, sans rien acheter.
        val r = day { if (it in 120 until 180) -2_000.0 else 300.0 }.simulate(heater, fixed)!!
        assertEquals(10_000.0, r.surplusWh, 0.1)
        assertEquals(5_000.0, r.fromSolarWh, 0.1)
        assertEquals(0.0, r.fromGridWh, 0.1)
        assertEquals(1, r.starts)
        assertEquals(1.0, r.savings, 0.001)
        assertEquals(182.0, r.minutes.toDouble(), 2.0)
    }

    @Test fun `le complement achete est deduit au prix de l'heure`() {
        // 1 000 W de surplus pendant 1 h : 55 min de chauffe, puis un créneau de trop avant l'arrêt.
        val r = day { if (it in 120 until 132) -1_000.0 else 300.0 }.simulate(heater, fixed)!!
        assertEquals(11_000.0 / 12, r.fromSolarWh, 0.1)
        assertEquals((11 * 650.0 + 1_650.0) / 12, r.fromGridWh, 0.1)
        assertEquals(60, r.minutes)
        assertEquals(r.fromSolarWh * 0.20 / 1000, r.savings, 1e-6)
        val peak = Tariff(peak = 0.30, offPeak = 0.10, offPeakRanges = listOf(TimeRange(0, 60)))
        val hp = day { if (it in 120 until 132) -1_000.0 else 300.0 }.simulate(heater, peak)!!
        assertEquals((hp.fromSolarWh * 0.10 - hp.fromGridWh * 0.20) / 1000, hp.savings, 1e-6)
    }

    @Test fun `petit surplus, trou de mesure et absence de compteur`() {
        assertEquals(0, day { -700.0 }.simulate(heater, fixed)!!.starts)
        // Pendant un trou, rien n'est compté, et la chauffe doit redémarrer ensuite.
        val gap = day { if (it in 130 until 140) null else if (it in 120 until 150) -2_000.0 else 0.0 }.simulate(heater, fixed)!!
        assertEquals(2, gap.starts)
        assertNull(day { null }.simulate(heater, fixed))
    }
}
