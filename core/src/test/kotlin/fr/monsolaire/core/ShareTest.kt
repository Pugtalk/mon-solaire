package fr.monsolaire.core

import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareTest {
    private val home = SharedHome("Chez Papa", 1_780_000_000_000, -250.0, 640.0, null)

    @Test fun `seul le bon code relit le releve`() {
        val code = ShareCode.create()
        val message = code.encrypt(home)
        assertEquals(home, ShareCode.parse("Voici mon code : ${code.text}\nÀ coller dans l'appli")!!.decrypt(message))
        assertNull(ShareCode.create().decrypt(message))
        assertNull(code.decrypt(message.replaceRange(40, 41, if (message[40] == 'A') "B" else "A")))
        assertNull(code.decrypt("bonjour"))
        assertNotEquals(message, code.encrypt(home))
        assertNull(ShareCode.parse("solaire-tropcourt"))
        assertNull(ShareCode.parse(code.text + "x"))
        assertFalse(code.text.contains(code.topic))
    }

    /** Journée agitée, plus lourde à compresser qu'une vraie. */
    private fun noisy(date: LocalDate): SharedDay {
        val r = java.util.Random(date.toEpochDay())
        val zone = java.time.ZoneId.systemDefault()
        val midnight = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val samples = (0..288).map { i ->
            Sample(midnight + i * 300_000L, r.nextDouble() * 4000 - 2000, if (i in 90..220) r.nextDouble() * 2000 else 0.0, null, null)
        }
        val day = computeDay(date, zone, midnight + 86_400_000L, samples, emptyList())
        return SharedDay(day, day.cost(Tariff()), Contract.PEAK_OFFPEAK)
    }

    @Test fun `une journee garde sa courbe et ses montants`() {
        val day = noisy(LocalDate.of(2026, 6, 10))
        val back = SharedDays.read(SharedDays.write(listOf(day))).single()
        assertEquals(day.energy.date, back.energy.date)
        assertEquals(day.contract, back.contract)
        for ((a, b) in listOf(
            day.energy.productionWh to back.energy.productionWh, day.energy.importWh to back.energy.importWh,
            day.energy.homeWh to back.energy.homeWh, day.energy.selfUsedWh to back.energy.selfUsedWh,
            day.cost.peakImportWh to back.cost.peakImportWh, day.cost.offPeakImportWh to back.cost.offPeakImportWh,
        )) assertEquals(a!!, b!!, 0.5)
        assertEquals(day.cost.savings!!, back.cost.savings!!, 0.0001)
        assertEquals(day.energy.autonomy!!, back.energy.autonomy!!, 0.001)
        assertNull(back.energy.chargedWh)
        assertEquals(day.energy.curve.size, back.energy.curve.size)
        day.energy.curve.zip(back.energy.curve).forEach { (a, b) ->
            assertEquals(a.minuteOfDay, b.minuteOfDay)
            assertEquals(a.clockMinute, b.clockMinute)
            assertEquals(a.homeW!!, b.homeW!!, 0.51)
            assertEquals(a.gridW!!, b.gridW!!, 0.51)
        }
        day.energy.hours.zip(back.energy.hours).forEach { (a, b) -> assertEquals(a.selfUsedWh, b.selfUsedWh, 1.0) }
        // Relu puis réécrit, le bilan ne bouge plus : c'est ce qui permet de reconnaître un doublon.
        assertEquals(back, SharedDays.read(SharedDays.write(listOf(back))).single())
        assertEquals(emptyDay(day.energy.date), SharedDays.read(SharedDays.write(listOf(SharedDay(emptyDay(day.energy.date), DayCost(null, null, null, null), Contract.BASE)))).single().energy)
        assertEquals(emptyList<SharedDay>(), SharedDays.read(byteArrayOf(9, 9, 9)))
    }

    @Test fun `la simulation du cumulus voyage sans gener les anciennes versions`() {
        val heater = HeaterResult(5200.0, 3100.0, 400.0, 130, 2, -0.1234)
        val a = SharedDays.read(SharedDays.write(listOf(noisy(LocalDate.of(2026, 6, 10))))).single()
        val b = a.withoutCurve()
        assertNull(a.heater)
        val sent = listOf(a.copy(heater = heater), b)
        assertEquals(sent, SharedDays.read(SharedDays.write(sent)))
    }

    @Test fun `un an d'historique tient dans la limite du relais`() {
        val code = ShareCode.create()
        val last = LocalDate.of(2026, 12, 29)
        val days = (0L..364L).map { i -> noisy(last.minusDays(i)).let { if (i < 7) it else it.withoutCurve() } }
        val messages = code.encryptDays(days)
        assertTrue(messages.all { it.length <= 4096 })
        assertTrue("${messages.size} messages", messages.size <= 24)
        assertEquals(days.map { it.energy.date }, messages.flatMap(code::decryptDays).map { it.energy.date })
        assertEquals(7, messages.flatMap(code::decryptDays).count { it.energy.curve.isNotEmpty() })
        // La version 1.6 ne reconnaît pas ces messages et garde son dernier relevé.
        assertNull(code.decrypt(messages.first()))
    }

    @Test fun `la journee en cours voyage avec le releve`() {
        val code = ShareCode.create()
        val message = code.encrypt(home.copy(phasesW = listOf(-420.0, null, 80.0), triphase = true, today = noisy(LocalDate.of(2026, 6, 10))))
        assertTrue("${message.length}", message.length <= 4096)
        val back = code.decrypt(message)!!
        assertEquals(listOf(-420.0, null, 80.0), back.phasesW)
        assertTrue(back.triphase)
        assertEquals(288, back.today!!.energy.curve.size)
    }

    @Test fun `depot et lecture sur le relais`() = runBlocking {
        MockWebServer().use { server ->
            val code = ShareCode.create()
            val client = ShareClient({ server.url("/").toString() })
            server.enqueue(MockResponse().setBody("{}"))
            client.send(code, home)
            val sent = server.takeRequest()
            assertEquals("/${code.topic}", sent.path)
            val body = sent.body.readUtf8()
            assertFalse(body.contains("Papa"))

            val newer = code.encrypt(home.copy(sentMs = home.sentMs + 1))
            server.enqueue(MockResponse().setBody("""{"event":"open"}
                |{"event":"message","time":130,"message":"$newer"}
                |{"event":"message","message":"message d'un inconnu"}
                |{"event":"message","message":"$body"}
                |""".trimMargin()))
            assertEquals(home.sentMs + 1, client.receive(code, 123).also { assertEquals(130L, it.lastSec) }.home!!.sentMs)
            assertEquals("/${code.topic}/json?poll=1&since=123", server.takeRequest().path)
        }
    }
}
