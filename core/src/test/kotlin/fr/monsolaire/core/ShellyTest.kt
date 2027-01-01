package fr.monsolaire.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellyTest {
    private val server = MockWebServer()
    private fun client(password: String = "") = ShellyClient(ShellyConfig("${server.hostName}:${server.port}", password))

    @After fun stop() = server.shutdown()

    private val em = """{"em:0":{"id":0,"a_current":4.03,"a_voltage":236.1,"a_act_power":951.2,"b_voltage":236.2,
        "b_act_power":-951.1,"c_voltage":236.4,"c_act_power":715.4,"n_current":null,"total_act_power":715.5}}"""

    @Test fun `lit le compteur triphase avec une phase en injection`() = runBlocking {
        server.enqueue(MockResponse().setBody(em))
        val g = client().grid()
        assertEquals(715.5, g.totalW, 0.01)
        assertEquals(listOf(951.2, -951.1, 715.4), g.phases.map { it.powerW })
        assertNull(g.phases[1].current)
        assertEquals("/rpc/Shelly.GetStatus", server.takeRequest().path)
    }

    @Test fun `lit le compteur en profil monophase`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"em1:0":{"act_power":100},"em1:1":{"act_power":-300.5},"em1:2":{"act_power":50}}"""))
        val g = client().grid()
        assertEquals(-150.5, g.totalW, 0.01)
        assertEquals(false, g.triphase)
    }

    @Test fun `lit et commande la prise`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"switch:0":{"output":true,"apower":-312.4,"voltage":233.1,
            "aenergy":{"total":10.5},"ret_aenergy":{"total":48211.2},"temperature":{"tC":21.4}}}"""))
        val p = client().plug()
        assertEquals(-312.4, p.powerW, 0.01)
        assertEquals(48211.2, p.energyWh!!, 0.01)
        server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"was_on":true}"""))
        client().setPlug(false)
        assertEquals("/rpc/Switch.Set?id=0&on=false", server.takeRequest().path)
    }

    @Test fun `authentification digest verifiee cote serveur`() {
        val realm = "shellypro3em-abc"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val refused = MockResponse().setResponseCode(401)
                    .setHeader("WWW-Authenticate", """Digest qop="auth", realm="$realm", nonce="bm9uY2U=", algorithm=SHA-256""")
                val auth = request.getHeader("Authorization") ?: return refused
                val f = Regex("(\\w+)=(?:\"([^\"]*)\"|([^, ]+))").findAll(auth)
                    .associate { it.groupValues[1] to it.groupValues[2].ifEmpty { it.groupValues[3] } }
                val h = DigestAuthenticator.Companion::sha256
                val expected = h("${h("admin:$realm:secret")}:${f["nonce"]}:${f["nc"]}:${f["cnonce"]}:auth:${h("GET:${request.path}")}")
                return if (f["response"] == expected && f["uri"] == request.path) MockResponse().setBody(em) else refused
            }
        }
        runBlocking { assertEquals(715.5, client("secret").grid().totalW, 0.01) }
        assertThrows(AuthException::class.java) { runBlocking { client("faux").grid() } }
        assertThrows(AuthException::class.java) { runBlocking { client().grid() } }
        assertEquals(5, server.requestCount)
    }

    @Test fun `erreurs claires`() {
        server.enqueue(MockResponse().setBody("<html>box</html>"))
        assertThrows(UnexpectedReplyException::class.java) { runBlocking { client().grid() } }
        server.enqueue(MockResponse().setBody(em))
        assertThrows(UnexpectedReplyException::class.java) { runBlocking { client().plug() } }
        assertThrows(BadAddressException::class.java) { runBlocking { ShellyClient(ShellyConfig("192.168 .1")).grid() } }
        val port = server.port
        server.shutdown()
        assertThrows(UnreachableException::class.java) { runBlocking { ShellyClient(ShellyConfig("127.0.0.1:$port")).grid() } }
    }

    @Test fun `historique pagine et phases additionnees`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"data":[{"ts":600,"period":300,"values":[[10,-4,2],[-5,-5,1]]}],"next_record_ts":1200}"""))
        server.enqueue(MockResponse().setBody("""{"data":[{"ts":1200,"period":300,"values":[[1,1,1]]}]}"""))
        val slots = client().gridHistory(650, 3000)
        assertEquals(listOf(GridSlot(600, 8.0), GridSlot(900, -9.0), GridSlot(1200, 3.0)), slots)
        assertTrue(server.takeRequest().path!!.contains("ts=600&end_ts=3000&period=300"))
        assertTrue(server.takeRequest().path!!.contains("ts=1200"))
    }

    @Test fun `historique en profil monophase, somme des trois pinces`() = runBlocking {
        fun page(vararg v: String) = MockResponse().setBody("""{"keys":["net_act_energy"],"data":[{"ts":600,"period":300,"values":[${v.joinToString(",") { "[$it]" }}]}]}""")
        server.enqueue(page("10", "20", "30"))
        server.enqueue(page("-4", "-25"))
        server.enqueue(page("1", "1", "1"))
        // Le dernier créneau manque sur une pince : il n'est pas gardé.
        assertEquals(listOf(GridSlot(600, 7.0), GridSlot(900, -4.0)), client().clampHistory(3, 600, 3000))
        assertEquals(listOf("id=0", "id=1", "id=2"), (0..2).map { server.takeRequest().path!! }.map {
            assertTrue(it.startsWith("/rpc/EM1Data.GetNetEnergies"))
            it.substringAfter("?").substringBefore("&")
        })
    }

    @Test fun `adresses saisies`() {
        assertEquals("http://192.168.1.20/", ShellyClient.parseHost(" 192.168.1.20 ").toString())
        assertEquals("http://192.168.1.20/", ShellyClient.parseHost("http://192.168.1.20/#/home").toString())
        assertNull(ShellyClient.parseHost(""))
    }
}
