package fr.monsolaire.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

class DeyeTest {
    private inline fun refused(work: () -> Unit) = try {
        work()
        throw AssertionError("aurait dû échouer")
    } catch (e: UnexpectedReplyException) {
        e.message!!
    }

    private val page = """<script>var webdata_sn = "0000000000";
        var webdata_now_p = "380"; var webdata_today_e = "8.40"; var webdata_total_e = "1234.5";</script>"""

    @Test fun `lit la page de l'onduleur avec son mot de passe`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(page))
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(404))
            val client = DeyeClient(DeyeConfig("127.0.0.1:${server.port}", password = "secret"))
            assertEquals(DeyeReading(380.0, 1_234_500.0), client.read())
            val request = server.takeRequest()
            assertEquals("/status.html", request.path)
            assertEquals(Credentials.basic("admin", "secret"), request.getHeader("Authorization"))
            assertTrue("mot de passe" in refused { client.read() })
            refused { client.read() }
        }
        Unit
    }

    @Test fun `valeur absente ou compteur a zero`() {
        refused { DeyeClient.parse("<html>Autre appareil</html>") }
        refused { DeyeClient.parse("""var webdata_now_p = "---";""") }
        assertNull(DeyeClient.parse("""var webdata_now_p = "0"; var webdata_total_e = "0.0";""").energyWh)
    }

    private val noon = Instant.parse("2026-06-21T11:00:00Z").toEpochMilli()
    private val midnight = Instant.parse("2026-06-21T23:00:00Z").toEpochMilli()
    private val grid = GridReading(-900.0, emptyList(), true)

    @Test fun `onduleur eteint la nuit, inconnu le jour`() {
        assertEquals(0.0, computeBalance(grid, null, PlugRole.SOLAR, null, midnight, hasDeye = true, deye = null).solarW!!, 0.0)
        assertNull(computeBalance(grid, null, PlugRole.SOLAR, null, noon, hasDeye = true, deye = null).solarW)
    }

    @Test fun `le retard de l'onduleur ne passe pas pour une pince a l'envers`() {
        val b = computeBalance(grid, null, PlugRole.SOLAR, null, noon, hasDeye = true, deye = DeyeReading(300.0, null))
        assertEquals(300.0, b.solarW!!, 0.0)
        var g = GridFree()
        repeat(20) { g = g.next(b, noon + it * 1000L) }
        assertTrue(g.active)
        assertFalse(g.suspect)
    }

    @Test fun `production rattrapee quand seul le reseau etait lisible`() {
        val zone = ZoneId.of("Europe/Paris")
        val date = LocalDate.of(2026, 6, 21)
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        fun at(min: Int, w: Double?, counter: Double?) = Sample(start + min * 60_000L, 100.0, w, counter, null)
        fun day(d: LocalDate, s: List<Sample>) = computeDay(d, zone, start + 3 * 86_400_000L, s, emptyList(), coarseCounter = true)
        // Départ à 10 h, retour à 16 h : entre les deux, le réseau est lu à distance sans l'onduleur.
        val away = listOf(at(590, 600.0, 4900.0), at(600, 600.0, 5000.0)) + (615..945 step 15).map { at(it, null, null) } +
            listOf(at(960, 600.0, 8000.0), at(970, 600.0, 8100.0))
        val d = day(date, away)
        assertEquals(3200.0, d.productionWh!!, 1.0)
        assertTrue(d.estimatedHours)
        assertTrue(d.homeWh!! > 3000)
        // Une nuit normale, où le silence de l'onduleur vaut 0 W, n'est pas une estimation.
        val night = listOf(at(1190, 60.0, 5000.0), at(1200, 0.0, 5000.0)) + (1215..1425 step 15).map { at(it, 0.0, null) } +
            (1440..1800 step 15).map { at(it, 0.0, null) } + listOf(at(1815, 60.0, 5000.0))
        assertFalse(day(date, night).estimatedHours)
        assertEquals(5.0, day(date, night).productionWh!!, 1.0)
        // Absence à cheval sur deux jours : le total se partage sans rien compter deux fois.
        val two = listOf(at(600, 600.0, 5000.0)) + (660..2400 step 15).map { at(it, if (it in 1320..1740) 0.0 else null, null) } + listOf(at(2460, 600.0, 15_000.0))
        assertEquals(10_000.0, day(date, two).productionWh!! + day(date.plusDays(1), two).productionWh!!, 20.0)
        // Un changement d'onduleur ne passe pas pour une production.
        assertNull(day(date, listOf(at(600, null, 5000.0), at(660, null, null), at(720, null, 9_000_000.0))).productionWh)
    }

    @Test fun `compteur arrondi reserve aux absences, saut impossible ignore`() {
        val zone = ZoneId.of("Europe/Paris")
        val date = LocalDate.of(2026, 6, 21)
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        fun at(min: Int, w: Double?, counter: Double?) = Sample(start + min * 60_000L, null, w, counter, null)
        fun production(vararg s: Sample) = computeDay(date, zone, start + 86_400_000, s.toList(), emptyList(), coarseCounter = true)
        // 10 minutes à 600 W : 100 Wh, même si le compteur n'a pas encore bougé.
        assertEquals(100.0, production(at(600, 600.0, 5000.0), at(605, 600.0, 5000.0), at(610, 600.0, 5000.0)).productionWh!!, 0.1)
        // Téléphone absent quatre heures : le compteur donne le total exact.
        assertEquals(1500.0, production(at(600, 600.0, 5000.0), at(840, 600.0, 6500.0)).productionWh!!, 0.1)
        // Changement d'appareil : le saut du compteur n'est pas une production.
        assertNull(production(at(600, null, 5000.0), at(840, null, 3_000_000.0)).productionWh)
    }
}
