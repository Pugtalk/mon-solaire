package fr.monsolaire.core

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TariffTest {
    private val zone = ZoneId.of("Europe/Paris")
    private val hphc = Tariff(Contract.PEAK_OFFPEAK, peak = 0.20, offPeak = 0.10, sell = 0.04,
        offPeakRanges = listOf(TimeRange.parse("22:30-06:30")!!, TimeRange.parse("12h30-14h30")!!))

    @Test fun `plages horaires`() {
        fun off(s: String) = hphc.isOffPeak(TimeRange.parseClock(s)!!)
        assertEquals(listOf(true, true, false, false, true, false), listOf("22:30", "6:29", "6h30", "12:29", "13", "14:30").map(::off))
        assertEquals("22:30-06:30", hphc.offPeakRanges[0].toString())
        listOf("25:00", "22:75", "abc", "").forEach { assertNull(TimeRange.parseClock(it)) }
        assertNull(TimeRange.parse("06:00-06:00"))
    }

    private fun day(date: LocalDate, grid: Double, solar: Double?): DayEnergy {
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val samples = if (solar == null) emptyList() else (start..end step 900_000).map { Sample(it, null, solar, null, null) }
        val slots = (start until end step 300_000).map { GridSlot(it / 1000, grid / 12) }
        return computeDay(date, zone, end, samples, slots)
    }

    @Test fun `achat reparti entre heures pleines et creuses`() {
        val c = day(LocalDate.of(2026, 6, 10), 1000.0, 500.0).cost(hphc)
        assertEquals(10_000.0, c.offPeakImportWh!!, 1.0)
        assertEquals(14_000.0, c.peakImportWh!!, 1.0)
        assertEquals(10 * 0.10 + 14 * 0.20, c.bought!!, 0.001)
        assertEquals((10 * 0.10 + 14 * 0.20) / 2, c.savings!!, 0.001)
    }

    @Test fun `plages a la minute pres`() {
        val c = day(LocalDate.of(2026, 6, 10), 1000.0, null).cost(Tariff())
        assertEquals(8_000.0, c.offPeakImportWh!!, 0.5)
        assertEquals(16_000.0, c.peakImportWh!!, 0.5)
        assertEquals(8 * 0.1589 + 16 * 0.2142, c.bought!!, 0.0005)
    }

    @Test fun `injection vendue, base inchangee, production inconnue`() {
        // 1000 W produits dont 400 W injectés, toute la journée.
        val d = day(LocalDate.of(2026, 6, 10), -400.0, 1000.0)
        assertEquals(0.6 * 24 * 0.1985, d.cost(Tariff(Contract.BASE)).savings!!, 0.001)
        assertEquals(0.6 * (10 * 0.10 + 14 * 0.20) + 0.4 * 24 * 0.04, d.cost(hphc).savings!!, 0.001)
        val unknown = day(LocalDate.of(2026, 6, 10), 1000.0, null).cost(hphc)
        assertNull(unknown.savings)
        assertEquals(3.8, unknown.bought!!, 0.001)
    }

    @Test fun `les heures creuses suivent l'horloge au changement d'heure`() {
        // Le 25 octobre dure 25 heures, dont une heure creuse de plus.
        assertEquals(11_000.0, day(LocalDate.of(2026, 10, 25), 1000.0, null).cost(hphc).offPeakImportWh!!, 1.0)
        assertEquals(9_000.0, day(LocalDate.of(2026, 3, 29), 1000.0, null).cost(hphc).offPeakImportWh!!, 1.0)
    }
}
