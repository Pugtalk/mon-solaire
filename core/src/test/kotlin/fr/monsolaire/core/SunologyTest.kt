package fr.monsolaire.core

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SunologyTest {
    private val hub = """{"event":"productInfo","data":{"id":"H","productName":"STREAM_CONNECT","devices":[
        {"id":"P1","productName":"PLAY2","name":"Jardin"},{"id":"P2","productName":"PLAY_MAX"},{"id":"S","productName":"STOREY"}]}}"""
    private fun solar(id: String, w: Double) = """{"event":"solarEvent","data":{"id":"$id","pvP":${w + 10},"miP":$w,"batPct":34}}"""

    @Test fun `messages du boitier`() {
        val s = SunologyState(connected = true).reduce(hub, 0)
            .reduce(solar("P1", 200.0), 1000).reduce(solar("P2", 100.0), 1000)
            .reduce("""{"event":"batteryEvent","data":{"id":"S","battery":{"batPow":150,"batPct":80}}}""", 1000)
            .reduce("pas du json", 1000).reduce("""{"event":"nouveau","data":{}}""", 1000)
        assertEquals(listOf("Jardin", "PLAY Max"), s.solar.map { it.name })
        val b = computeBalance(GridReading(-50.0, emptyList(), true), null, PlugRole.APPLIANCE, s, 2000)
        assertEquals(300.0, b.solarW!!, 0.01)
        assertEquals(100.0, b.homeW!!, 0.01) // 300 produits, 150 en charge, 50 injectés
        assertEquals(1.0, b.autonomy!!, 0.01)
        // Un champ absent conserve la valeur précédente.
        assertEquals(200.0, s.reduce("""{"event":"solarEvent","data":{"id":"P1","pvP":5}}""", 3000).devices["P1"]!!.outputW!!, 0.01)
    }

    @Test fun `panneaux silencieux la nuit et boitier deconnecte`() {
        fun at(iso: String) = java.time.Instant.parse(iso).toEpochMilli()
        val grid = GridReading(400.0, emptyList(), true)
        val s = SunologyState(connected = true).reduce(hub, 0).reduce(solar("P1", 200.0), at("2026-12-25T15:00:00Z"))
        val night = computeBalance(grid, null, PlugRole.APPLIANCE, s, at("2026-12-25T20:00:00Z"))
        assertEquals(0.0, night.solarW!!, 0.0)
        assertEquals(400.0, night.homeW!!, 0.0)
        // En plein jour, un silence n'est pas une production nulle.
        val day = computeBalance(grid, null, PlugRole.APPLIANCE, s, at("2026-12-26T12:00:00Z"))
        assertNull(day.solarW)
        assertNull(day.homeW)
        assertTrue(day.solarPartial)
        assertNull(computeBalance(null, null, PlugRole.APPLIANCE, s.copy(connected = false), 0).solarW)
    }

    private val noon = java.time.Instant.parse("2026-06-10T12:00:00Z").toEpochMilli()
    private val midnight = java.time.Instant.parse("2026-06-10T23:00:00Z").toEpochMilli()
    private fun follow(now: Long, solar: Double?, grids: List<Double?>): List<GridFree> {
        var g = GridFree()
        return grids.mapIndexed { i, w -> g.next(LiveBalance(w, solar, null, null), now + i * 1_500L).also { g = it } }
    }

    @Test fun `jamais vert pendant un achat, meme faible`() {
        val seen = follow(noon, 600.0, listOf(-300.0, -300.0, -300.0, 5.0, -20.0, 0.0, 0.0, 28.0, null, -5.0)).map { it.active }
        assertEquals(listOf(false, false, true, false, false, false, true, false, false, false), seen)
    }

    @Test fun `une injection superieure a la production est suspecte`() {
        assertEquals(false, follow(midnight, 0.0, List(7) { -400.0 }).last().suspect)
        assertTrue(follow(midnight, 0.0, List(8) { -400.0 }).last().suspect)
        assertTrue(follow(midnight, null, List(5) { -400.0 }).none { it.active })
        assertTrue(follow(noon, 300.0, List(5) { -900.0 }).none { it.active })
        // Un léger écart entre les deux appareils reste normal.
        assertTrue(follow(noon, 500.0, List(3) { -530.0 }).last().run { active && !suspect })
        assertFalse(follow(noon, 300.0, List(9) { -900.0 } + 100.0).last().suspect)
    }

    @Test fun `lever et coucher du soleil`() {
        fun night(iso: String) = isNightInFrance(java.time.Instant.parse(iso).toEpochMilli())
        assertEquals(listOf(true, false, false, true), listOf("06:45", "08:00", "15:45", "16:45").map { night("2026-12-21T$it:00Z") })
        assertEquals(listOf(true, false, false, true), listOf("03:15", "04:30", "19:15", "20:15").map { night("2026-06-21T$it:00Z") })
    }

    @Test fun `la prise declaree solaire est prioritaire`() {
        val plug = PlugReading(true, -350.0, null, null, null, null)
        val grid = GridReading(150.0, emptyList(), true)
        val b = computeBalance(grid, plug, PlugRole.SOLAR, null, 0)
        assertEquals(500.0, b.homeW!!, 0.01)
        assertEquals(0.7, b.autonomy!!, 0.01)
        assertNull(computeBalance(grid, plug, PlugRole.APPLIANCE, null, 0).homeW)
    }

    @Test fun `se reconnecte apres une coupure`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(hub); webSocket.close(1001, "redémarrage") }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        }))
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(solar("P1", 321.0)) }
        }))
        val client = SunologyClient(SunologyConfig(server.hostName, server.port), firstRetryMs = 50)
        var sawDisconnect = false
        val s = withTimeout(10_000) {
            client.states().first { if (!it.connected && it.devices.isNotEmpty()) sawDisconnect = true; it.devices["P1"]?.outputW == 321.0 }
        }
        assertTrue(sawDisconnect && s.connected)
        assertEquals("Jardin", s.devices["P1"]!!.name)
        assertEquals("/ws", server.takeRequest().path)
        server.shutdown()
        assertFalse(withTimeout(10_000) { client.states().first { it.error != null } }.connected)
    }
}
