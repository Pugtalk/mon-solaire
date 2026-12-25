package fr.monsolaire.app

import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.GridReading
import fr.monsolaire.core.GridSlot
import fr.monsolaire.core.PhaseReading
import fr.monsolaire.core.PlugReading
import fr.monsolaire.core.PlugRole
import fr.monsolaire.core.Sample
import fr.monsolaire.core.computeBalance
import fr.monsolaire.core.computeDay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Installation fictive, clairement signalée à l'écran, pour découvrir l'application. */
object DemoData {
    private const val STEP_MS = 300_000L

    private fun solar(ms: Long, zone: ZoneId): Double {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val h = t.hour + t.minute / 60.0
        val sky = 0.35 + 0.65 * Random(t.toLocalDate().toEpochDay()).nextDouble()
        val cloud = 0.8 + 0.2 * Random(ms / STEP_MS).nextDouble()
        return if (h in 8.0..19.0) 1700 * sky * cloud * sin(PI * (h - 8) / 11).pow(1.6) else 0.0
    }

    private fun home(ms: Long, zone: ZoneId): Double {
        val t = Instant.ofEpochMilli(ms).atZone(zone)
        val h = t.hour + t.minute / 60.0
        val r = Random(ms / STEP_MS)
        val meal = if (h in 7.0..8.0 || h in 12.0..13.0 || h in 19.0..21.0) 900.0 else 0.0
        val heater = if (r.nextDouble() < 0.04) 1500.0 else 0.0
        return 260 + 90 * r.nextDouble() + meal * r.nextDouble() + heater
    }

    fun day(date: LocalDate, zone: ZoneId, nowMs: Long): DayEnergy {
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = minOf(nowMs, date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        val times = (start until end step STEP_MS).toList()
        return computeDay(
            date, zone, nowMs,
            (times + end).map { Sample(it, null, solar(it, zone), null, null) },
            times.dropLast(1).map { GridSlot(it / 1000, (home(it, zone) - solar(it, zone)) / 12) },
        )
    }

    fun live(clock: () -> Long = System::currentTimeMillis): Flow<LiveState> = flow {
        while (true) {
            val now = clock()
            val zone = ZoneId.systemDefault()
            val sun = solar(now, zone)
            val net = home(now, zone) - sun
            val phases = listOf(0.25, 0.15, 0.6).mapIndexed { i, share ->
                PhaseReading("Phase ${i + 1}", home(now, zone) * share - if (i == 0) sun else 0.0, 231.0 + i, null)
            }
            val grid = GridReading(net, phases, triphase = true)
            val plug = PlugReading(true, sun, 232.0, sun / 232, 48_200.0, 24.0)
            emit(LiveState(Reading(grid), Reading(plug), null, computeBalance(grid, plug, PlugRole.SOLAR, null, now), now))
            delay(3_000)
        }
    }
}
