package fr.monsolaire.core

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ShellyCloudTest {
    private val server = MockWebServer()
    private fun cloud() = ShellyCloud(server.url("/"), "CLE", listOf("aaa111", "bbb222"))

    @After fun stop() = server.shutdown()

    @Test fun `un seul appel pour les deux appareils`() = runBlocking {
        server.enqueue(MockResponse().setBody("""[
            {"id":"aaa111","gen":"G2","online":1,"status":{"em:0":{"total_act_power":-120.5}}},
            {"id":"bbb222","gen":"G3","online":1,"status":{"switch:0":{"output":true,"apower":640,"aenergy":{"total":5000}}}}]"""))
        val c = cloud()
        val g = async { c.grid("shellypro3em-AAA111") }
        val p = async { c.plug("bbb222") }
        assertEquals(-120.5, g.await().totalW, 0.01)
        assertEquals(640.0, p.await().powerW, 0.01)
        assertEquals(1, server.requestCount)
        val r = server.takeRequest()
        assertEquals("/v2/devices/api/get?auth_key=CLE", r.path)
        assertEquals("""{"ids":["aaa111","bbb222"],"select":["status"]}""", r.body.readUtf8())
        server.enqueue(MockResponse())
        c.setPlug("bbb222", false)
        assertEquals("""{"id":"bbb222","channel":0,"on":false}""", server.takeRequest().body.readUtf8())
    }

    @Test fun `hors ligne, cle refusee, appareil inconnu`() {
        server.enqueue(MockResponse().setBody("""[{"id":"aaa111","online":0,"status":{"em:0":{"total_act_power":1}}}]"""))
        val c = cloud()
        assertThrows(UnexpectedReplyException::class.java) { runBlocking { c.grid("aaa111") } }
        assertThrows(UnexpectedReplyException::class.java) { runBlocking { c.plug("bbb222") } }
        server.enqueue(MockResponse().setResponseCode(401))
        assertThrows(CloudAuthException::class.java) { runBlocking { cloud().grid("aaa111") } }
    }

    @Test fun `le serveur est toujours en https`() {
        for (s in listOf("https://shelly-103-eu.shelly.cloud", "shelly-103-eu.shelly.cloud", "http://shelly-103-eu.shelly.cloud/")) {
            assertEquals("https://shelly-103-eu.shelly.cloud/", ShellyCloud.parseServer(s).toString())
        }
    }
}
