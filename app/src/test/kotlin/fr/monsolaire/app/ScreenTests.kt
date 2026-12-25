package fr.monsolaire.app

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import fr.monsolaire.core.CloudConfig
import fr.monsolaire.core.GridSlot
import fr.monsolaire.core.PlugRole
import fr.monsolaire.core.Sample
import fr.monsolaire.core.ShellyConfig
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** WorkManager n'est pas utile à l'écran : l'application de test ne planifie rien. */
class TestSolarApp : SolarApp() {
    override fun scheduleRecording() = Unit
}

/** Une classe par parcours : chacune démarre l'application dans un processus neuf (forkEvery). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestSolarApp::class)
abstract class ScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    protected val app get() = RuntimeEnvironment.getApplication() as SolarApp
    protected val shelly = MockWebServer()
    protected var plugOn = true

    @Before fun devices() {
        // La maison est animée en continu : le test avance l'horloge lui-même.
        rule.mainClock.autoAdvance = false
        shelly.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                return MockResponse().setBody(
                    when {
                        path.contains("Switch.Set") -> { plugOn = path.contains("on=true"); """{"was_on":true}""" }
                        path.contains("GetRecords") -> """{"data_blocks":[]}"""
                        else -> """{"em:0":{"a_act_power":-420.0,"a_voltage":233.0,"b_act_power":90.0,"c_act_power":80.0,"total_act_power":-250.0},
                            "switch:0":{"output":$plugOn,"apower":-640.0,"voltage":233.0,"aenergy":{"total":12345.0}}}"""
                    },
                )
            }
        }
        shelly.start()
    }

    @After fun stop() = shelly.shutdown()

    protected fun waitFor(text: String) = try {
        waitForText(text)
    } catch (e: Throwable) {
        shot("echec")
        throw AssertionError("« $text » absent, voir build/screens/echec.png", e)
    }

    private fun waitForText(text: String) {
        rule.waitUntil(15_000) {
            rule.mainClock.advanceTimeBy(100)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.mainClock.advanceTimeBy(500)
    }

    protected fun shot(name: String) {
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(image))
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

class DemoTest : ScreenTest() {
    @Test fun `ecrans de demonstration`() {
        waitFor("Connecte ton installation")
        shot("accueil-vide")
        rule.onNodeWithText("Voir une démo").performClick()
        waitFor("Démo : données fictives")
        waitFor("Phase 3")
        waitFor("Stockage batterie")
        shot("maison")
        rule.onNodeWithText("Rapport").performClick()
        waitFor("Puissance sur 24 h")
        shot("rapport-jour")
        rule.onNodeWithContentDescription("Période précédente").performClick()
        waitFor("Totaux")
        rule.onNodeWithContentDescription("Courbe de puissance", substring = true).performTouchInput { click(androidx.compose.ui.geometry.Offset(width * 0.6f, height * 0.5f)) }
        waitFor("À ")
        shot("rapport-hier-touche")
        for ((tab, title) in listOf("Semaine" to "Énergie par jour", "Mois" to "Énergie par jour", "Année" to "Énergie par mois")) {
            rule.onNodeWithText(tab).performClick()
            waitFor(title)
            shot("rapport-${tab.lowercase()}")
        }
        rule.onNodeWithText("Appareils").performClick()
        waitFor("Mode démo")
        shot("appareils")
    }
}

class RealDevicesTest : ScreenTest() {
    @Test fun `vraies requetes vers le compteur et la prise`() {
        val host = "127.0.0.1:${shelly.port}"
        app.settings.update { it.copy(meter = ShellyConfig(host), plug = ShellyConfig(host)) }
        waitFor("Production : 640")
        rule.onNodeWithContentDescription("Vers le réseau 250\u00A0W, solaire 640\u00A0W, consommation 390\u00A0W").assertExists()
        shot("maison-reelle")
        rule.onNodeWithContentDescription("Prise extérieure").performClick()
        waitFor("Couper la prise des panneaux ?")
        assertTrue(plugOn)
        rule.onNodeWithText("Couper").performClick()
        waitFor("Éteinte")
        assertEquals(false, plugOn)
    }
}

class OfflineTest : ScreenTest() {
    @Test fun `coupure signalee sans valeur inventee`() {
        val port = shelly.port
        shelly.shutdown()
        app.settings.update { it.copy(meter = ShellyConfig("127.0.0.1:$port"), plug = ShellyConfig("127.0.0.1:$port")) }
        waitFor("Compteur : Appareil injoignable")
        rule.onNodeWithContentDescription("Depuis le réseau –\u00A0W, solaire –\u00A0W, consommation –\u00A0W").assertExists()
        shot("hors-ligne")
        rule.onNodeWithText("Appareils").performClick()
        waitFor("Que mesure la prise ?")
        assertTrue(rule.onAllNodesWithText("injoignable", substring = true).fetchSemanticsNodes().size >= 2)
    }
}

class StorageTest : ScreenTest() {
    @Test fun `reglages et historique conserves`() = runBlocking {
        val cloud = CloudConfig("shelly-1-eu.shelly.cloud", "k", "aaa", "bbb")
        app.settings.update { it.copy(meter = ShellyConfig("10.0.0.2", "mdp"), cloud = cloud, buyPrice = 0.21, plugRole = PlugRole.APPLIANCE) }
        assertEquals(app.settings.settings.value, SettingsStore(app).settings.value)

        val store = HistoryStore(app)
        val zone = ZoneId.systemDefault()
        val day = LocalDate.now(zone).minusDays(3)
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        assertNull(store.lastSlot())
        val hour = 3_600_000L
        store.add(Sample(start - hour, null, null, 100.0, null))
        store.add(Sample(start + 12 * hour, 50.0, 600.0, 1100.0, null))
        store.add(Sample(start + 25 * hour, null, null, 1600.0, null))
        store.add(Sample(start + 40 * hour, null, null, 1700.0, null))
        assertEquals(3, store.samples(start, start + 24 * hour).size)
        store.addSlots(listOf(GridSlot(start / 1000, 10.0), GridSlot(start / 1000 + 300, -4.0)))
        assertEquals(start / 1000 + 300, store.lastSlot())
        val d = EnergyRepository(store, app.settings).day(day, demo = false)
        assertEquals(1500.0, d.productionWh!!, 1.0)
        assertEquals(10.0, d.importWh!!, 0.01)
        assertEquals(4.0, d.exportWh!!, 0.01)
    }
}
