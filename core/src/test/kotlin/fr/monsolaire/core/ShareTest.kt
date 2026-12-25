package fr.monsolaire.core

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
                |{"event":"message","message":"$newer"}
                |{"event":"message","message":"message d'un inconnu"}
                |{"event":"message","message":"$body"}
                |""".trimMargin()))
            assertEquals(home.sentMs + 1, client.receive(code, 123)!!.sentMs)
            assertEquals("/${code.topic}/json?poll=1&since=123", server.takeRequest().path)
        }
    }
}
