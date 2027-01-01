package fr.monsolaire.app

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import fr.monsolaire.core.CloudConfig
import fr.monsolaire.core.Contract
import fr.monsolaire.core.GridSlot
import fr.monsolaire.core.PlugRole
import fr.monsolaire.core.Sample
import fr.monsolaire.core.ShellyConfig
import fr.monsolaire.core.Tariff
import fr.monsolaire.core.TimeRange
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
    override val shareServer get() = System.getProperty("test.shareServer") ?: "http://127.0.0.1:1"
    override val updateUrl get() = System.getProperty("test.updateUrl") ?: "http://127.0.0.1:1/latest"
}

/** Une classe par parcours : chacune démarre l'application dans un processus neuf (forkEvery). */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestSolarApp::class)
abstract class ScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    protected val app get() = RuntimeEnvironment.getApplication() as SolarApp
    protected val shelly = MockWebServer()
    protected var plugOn = true
    protected var gridW = -250.0
    protected var plugW = -640.0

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
                        else -> """{"em:0":{"a_act_power":-420.0,"a_voltage":233.0,"b_act_power":90.0,"c_act_power":80.0,"total_act_power":$gridW},
                            "switch:0":{"output":$plugOn,"apower":$plugW,"voltage":233.0,"aenergy":{"total":12345.0}}}"""
                    },
                )
            }
        }
        shelly.start()
    }

    @After fun stop() = shelly.shutdown()

    protected fun waitFor(text: String, description: Boolean = false) = try {
        waitForText(text, description)
    } catch (e: Throwable) {
        shot("echec")
        throw AssertionError("« $text » absent, voir build/screens/echec.png", e)
    }

    private fun waitForText(text: String, description: Boolean) {
        rule.waitUntil(15_000) {
            rule.mainClock.advanceTimeBy(100)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            (if (description) rule.onAllNodesWithContentDescription(text, substring = true) else rule.onAllNodesWithText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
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
        waitFor("Tu n'achètes rien au réseau")
        rule.onNodeWithContentDescription("Vers le réseau 250\u00A0W, solaire 640\u00A0W, consommation 390\u00A0W").assertExists()
        rule.mainClock.advanceTimeBy(1_500)
        shot("maison-reelle")
        rule.onNodeWithContentDescription("Prise extérieure").performClick()
        waitFor("Couper la prise des panneaux ?")
        assertTrue(plugOn)
        rule.onNodeWithText("Couper").performClick()
        waitFor("Éteinte")
        assertEquals(false, plugOn)
        // La maison rachète du courant : le message et le fond vert disparaissent.
        gridW = 12.0
        waitFor("Depuis le réseau 12", description = true)
        rule.mainClock.advanceTimeBy(1_500)
        rule.onNodeWithText("Tu n'achètes rien", substring = true).assertDoesNotExist()
        shot("achat")
        // Prise coupée et compteur en injection : impossible, donc signalé et jamais vert.
        plugW = 0.0
        gridW = -400.0
        waitFor("Mesure du réseau à vérifier")
        rule.onNodeWithText("Tu n'achètes rien", substring = true).assertDoesNotExist()
        shot("suspect")
    }
}

class TariffScreenTest : ScreenTest() {
    @Test fun `reglages de la version 1_0 conserves puis passage en heures creuses`() {
        // Fichier de réglages tel que la version 1.0 l'écrivait.
        app.getSharedPreferences("settings", 0).edit()
            .putString("meterHost", "10.0.0.2").putString("meterPassword", "mdp").putString("plugHost", "10.0.0.3")
            .putString("plugRole", "SOLAR").putString("buyPrice", "0.2001").putString("sellPrice", "0.04").commit()
        val old = SettingsStore(app).settings.value
        assertEquals(ShellyConfig("10.0.0.2", "mdp"), old.meter)
        assertEquals("10.0.0.3", old.plug?.host)
        assertEquals(Tariff(base = 0.2001, sell = 0.04), old.tariff)

        waitFor("Connecte ton installation")
        rule.onNodeWithText("Voir une démo").performClick()
        waitFor("Démo : données fictives")
        rule.onNodeWithText("Appareils").performClick()
        waitFor("Prix de l'électricité")
        rule.onNodeWithText("Prix de l'électricité").performClick()
        waitFor("Heures pleines et heures creuses")
        rule.onNodeWithText("Heures pleines et heures creuses").performClick()
        waitFor("Deuxième plage")
        shot("prix")
        rule.onNodeWithText("Enregistrer").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Heures creuses : 02:26 à 07:26 et 11:56 à 14:56")
        assertEquals(Contract.PEAK_OFFPEAK, SettingsStore(app).settings.value.tariff.contract)
        rule.onNodeWithText("Maison").performClick()
        waitFor("En ce moment : heures")
        waitFor("Coût : ")
        shot("maison-hphc")
        rule.onNodeWithText("Rapport").performClick()
        waitFor("dont heures creuses")
        shot("rapport-hphc")
    }
}

class UpdateTest : ScreenTest() {
    @Test fun `bouton de mise a jour`() {
        assertTrue(Updater.isNewer("1.10", "1.9") && Updater.isNewer("2", "1.9") && !Updater.isNewer("1.2", "1.2.0") && !Updater.isNewer("test", "1.0"))
        val apk = ByteArray(300_000) { it.toByte() }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
        var announced = "0".repeat(64)
        val github = MockWebServer()
        github.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.path == "/versions/latest.json") MockResponse().setBody(
                    """{"version":"9.0","file":"versions/mon-solaire-9.0.apk","sha256":"$announced","notes":"Essai"}""",
                ) else if (request.path == "/versions/versions/mon-solaire-9.0.apk") MockResponse().setBody(okio.Buffer().write(apk)) else MockResponse().setResponseCode(404)
        }
        github.start()
        System.setProperty("test.updateUrl", github.url("/versions/latest.json").toString())
        rule.onNodeWithText("Appareils").performClick()
        waitFor("Rechercher une mise à jour")
        rule.onNodeWithText("Rechercher une mise à jour").performClick()
        waitFor("Version 9.0 disponible")
        shot("mise-a-jour")
        // Un fichier qui ne correspond pas à la publication est refusé et effacé.
        rule.onNodeWithText("Télécharger la mise à jour").performClick()
        waitFor("Fichier reçu incomplet")
        assertEquals(0, File(app.cacheDir, "updates").listFiles()!!.size)
        announced = sha
        rule.onNodeWithText("Rechercher une mise à jour").performClick()
        waitFor("Version 9.0 disponible")
        rule.onNodeWithText("Télécharger la mise à jour").performClick()
        waitFor("Version 9.0 prête")
        rule.onNodeWithText("Installer").performClick()
        waitFor("Version 9.0 prête")
        val intent = org.robolectric.Shadows.shadowOf(app).nextStartedActivity
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals(apk.size, app.contentResolver.openInputStream(intent.data!!)!!.use { it.readBytes().size })
        github.shutdown()
    }
}

class CsvTest : ScreenTest() {
    @Test fun `export du rapport`() {
        val day = fr.monsolaire.core.DayEnergy(
            LocalDate.of(2026, 6, 1), 5000.0, 1234.5, 1000.0, 5234.5, 0.764, 0.8, 4000.0, null, null,
            emptyList(), listOf(fr.monsolaire.core.CurvePoint(0, null, null, null)), 0.98, false,
        )
        val empty = day.copy(date = LocalDate.of(2026, 6, 2), productionWh = null, importWh = null, exportWh = null, homeWh = null,
            autonomy = null, selfConsumption = null, selfUsedWh = null, curve = emptyList(), coverage = 0.0)
        val csv = CsvFile.of(listOf(day, empty), hourly = false, Tariff(contract = Contract.BASE), demo = false)
        assertEquals("mon-solaire_2026-06-01_2026-06-02.csv", csv.name)
        val lines = csv.content.trim().split("\r\n")
        assertTrue(csv.content.startsWith("\uFEFFDate;Production solaire (kWh);"))
        assertTrue(lines[1], lines[1].startsWith("2026-06-01;5,000;4,000;1,000;1,235;5,235;") || lines[1].startsWith("2026-06-01;5,000;4,000;1,000;1,234;5,234;"))
        assertTrue(lines[1], lines[1].endsWith(";76,4;80,0;98"))
        // Un jour sans relevé reste vide, jamais à zéro.
        assertEquals("2026-06-02;;;;;;;;;;0", lines[2])
        assertEquals(lines[0].count { it == ';' }, lines[2].count { it == ';' })

        waitFor("Connecte ton installation")
        rule.onNodeWithText("Voir une démo").performClick()
        waitFor("Démo : données fictives")
        rule.onNodeWithText("Rapport").performClick()
        waitFor("Puissance sur 24 h")
        for ((tab, unit) in listOf("Jour" to "Une ligne par heure", "Mois" to "Une ligne par jour")) {
            rule.onNodeWithText(tab).performClick()
            waitFor(unit)
            rule.onNodeWithText("Partager").performSemanticsAction(SemanticsActions.OnClick)
            shot("csv-${tab.lowercase()}")
            waitFor(unit)
            val chooser = org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity
            val send = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
            val shared = app.contentResolver.openInputStream(send.clipData!!.getItemAt(0).uri)!!.use { it.readBytes().decodeToString() }
            val table = shared.trim().split("\r\n").map { it.split(";") }
            assertTrue(shared.take(200), table.size > 1 && table.all { it.size == table[0].size })
            if (tab == "Mois") assertEquals(LocalDate.now().dayOfMonth + 1, table.size)
        }
        rule.onNodeWithText("Enregistrer").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Une ligne par jour")
        assertEquals("android.intent.action.CREATE_DOCUMENT", org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity.action)
    }
}

class FamilyTest : ScreenTest() {
    @Test fun `deux maisons partagent leurs releves`() {
        val relay = MockWebServer()
        val messages = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
        relay.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val topic = request.requestUrl!!.pathSegments[0]
                if (request.method == "POST") { messages += topic to request.body.readUtf8(); return MockResponse().setBody("{}") }
                return MockResponse().setBody(messages.filter { it.first == topic }.joinToString("\n") { """{"event":"message","message":"${it.second}"}""" })
            }
        }
        relay.start()
        System.setProperty("test.shareServer", relay.url("/").toString())

        rule.onNodeWithText("Famille").performClick()
        waitFor("Voir une autre maison")
        rule.onNodeWithText("Créer mon code").performClick()
        waitFor("Envoyer mon code")
        shot("famille-code")

        // Seul le code part, sans texte autour.
        rule.onNodeWithText("Envoyer mon code").performSemanticsAction(SemanticsActions.OnClick)
        val chooser = org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity
        val sentText = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!.getStringExtra(android.content.Intent.EXTRA_TEXT)
        assertEquals(app.settings.settings.value.shareCode, sentText)

        // Trois journées déjà mesurées dans cette maison.
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val store = HistoryStore(app)
        val midnight = today.minusDays(3).atStartOfDay(zone).toInstant().toEpochMilli()
        for (i in 0 until 3 * 288) store.add(Sample(midnight + i * 300_000L, if (i % 288 in 100..200) -300.0 else 450.0, if (i % 288 in 100..200) 900.0 else 0.0, null, null))

        // Cette maison envoie ses propres relevés, lisibles avec son code seulement.
        val host = "127.0.0.1:${shelly.port}"
        app.settings.update { it.copy(meter = ShellyConfig(host), plug = ShellyConfig(host), shareName = "Ma maison") }
        rule.waitUntil(15_000) { rule.mainClock.advanceTimeBy(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); messages.isNotEmpty() }
        val mine = fr.monsolaire.core.ShareCode.parse(app.settings.settings.value.shareCode!!)!!
        val sent = mine.decrypt(messages.first().second)!!
        assertEquals("Ma maison", sent.name)
        assertEquals(listOf(-420.0, 90.0, 80.0), sent.phasesW)
        assertEquals(today, sent.today!!.energy.date)
        rule.waitUntil(15_000) { rule.mainClock.advanceTimeBy(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); messages.size >= 2 }
        val past = messages.flatMap { mine.decryptDays(it.second) }.filter { it.energy.date < today }
        assertEquals(setOf(today.minusDays(1), today.minusDays(2), today.minusDays(3)), past.map { it.energy.date }.toSet())
        assertEquals(-250.0, sent.gridW!!, 0.0)
        assertEquals(640.0, sent.solarW!!, 0.0)

        waitFor("Dernier envoi à l'instant")

        // L'autre maison a déposé les siens.
        val other = fr.monsolaire.core.ShareCode.create()
        messages += other.topic to other.encrypt(fr.monsolaire.core.SharedHome("Chez Papa", System.currentTimeMillis() - 12 * 60_000, 180.0, 420.0, null, listOf(100.0, 50.0, 30.0), true,
            today = past.first().let { it.copy(energy = it.energy.copy(date = today), heater = fr.monsolaire.core.HeaterResult(2500.0, 2100.0, 300.0, 87, 1, 0.31)) }))
        other.encryptDays(past).forEach { messages += other.topic to it }
        app.settings.update { it.copy(familyCode = other.text) }
        waitFor("Tu suis Chez Papa")
        rule.onNodeWithText("Maison").performClick()
        waitFor("Production : 640")
        shot("maison-deux")
        rule.onNodeWithText("Mon Solaire").performTouchInput { down(center); repeat(8) { moveBy(androidx.compose.ui.geometry.Offset(-width / 3f, 0f)) }; up() }
        waitFor("Chez Papa")
        waitFor("il y a 12 min")
        rule.onNodeWithContentDescription("consommation 600", substring = true).assertExists()
        waitFor("Économies")
        waitFor("Ses trois phases")
        shot("famille-autre")
        assertEquals(4, app.family.state.value.days.size)
        assertEquals(4, FamilyStore(app).load().size)

        // Son rapport se lit de la même façon.
        rule.onNodeWithText("Rapport").performClick()
        waitFor("Rapport : Chez Papa")
        waitFor("Puissance sur 24 h")
        waitFor("Surplus absorbé par le cumulus")
        shot("famille-rapport")
        rule.onNodeWithText("Mois").performClick()
        waitFor("Énergie par jour")
        waitFor("dont heures creuses")
        shot("famille-rapport-mois")
        rule.onNodeWithText("Maison").performClick()
        waitFor("il y a 12 min")
        rule.onNodeWithContentDescription("Afficher Ma maison").performClick()
        waitFor("Production : 640")
        rule.onNodeWithText("Famille").performClick()
        waitFor("Tu suis Chez Papa")
        rule.onNodeWithText("Ne plus suivre cette maison").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Voir une autre maison")
        assertNull(app.family.state.value.home)
        assertTrue(app.family.state.value.days.isEmpty())
        assertTrue(FamilyStore(app).load().isEmpty())
        relay.shutdown()
    }
}

class DeyeScreenTest : ScreenTest() {
    @Test fun `production lue sur l'onduleur`() {
        val inverter = MockWebServer()
        inverter.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setBody("""var webdata_now_p = "380"; var webdata_today_e = "1.2"; var webdata_total_e = "845.3";""")
        }
        inverter.start()
        gridW = 120.0
        app.settings.update { it.copy(meter = ShellyConfig("127.0.0.1:${shelly.port}"), deye = fr.monsolaire.core.DeyeConfig("127.0.0.1:${inverter.port}")) }
        waitFor("consommation 500", description = true)
        rule.onNodeWithText("Appareils").performClick()
        waitFor("Micro-onduleur Deye")
        shot("appareils-deye")
        inverter.shutdown()
    }
}

class NewsTest : ScreenTest() {
    private fun at(text: String) = java.time.ZonedDateTime.parse("$text[Europe/Paris]")
    private val shown get() = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).allNotifications

    @Test fun `bilan du dimanche midi`() {
        // Horaires, y compris autour du changement d'heure du 28 mars 2027.
        assertEquals(at("2027-01-03T12:00+01:00"), WeeklyNews.nextSunday(at("2026-12-29T10:47+01:00")))
        assertEquals(at("2027-01-10T12:00+01:00"), WeeklyNews.nextSunday(at("2027-01-03T12:00+01:00")))
        assertEquals(at("2027-03-28T12:00+02:00"), WeeklyNews.nextSunday(at("2027-03-27T12:00+01:00")))
        assertNull(WeeklyNews.dueSunday(at("2027-01-03T11:59+01:00")))
        assertEquals(LocalDate.of(2027, 1, 3), WeeklyNews.dueSunday(at("2027-01-03T12:00+01:00")))
        assertEquals(LocalDate.of(2027, 1, 3), WeeklyNews.dueSunday(at("2027-01-04T11:00+01:00")))
        assertNull(WeeklyNews.dueSunday(at("2027-01-04T12:00+01:00")))

        // Six jours identiques : 1 kWh solaire utilisé sur place et 2 kWh achetés, au tarif fixe.
        val zone = ZoneId.systemDefault()
        val sunday = LocalDate.now(zone).with(java.time.temporal.TemporalAdjusters.previous(java.time.DayOfWeek.SUNDAY))
        val noon = sunday.atTime(12, 0).atZone(zone)
        val store = HistoryStore(app)
        for (back in 1L..6L) {
            val start = sunday.minusDays(back).atTime(10, 0).atZone(zone).toEpochSecond()
            for (i in 0..12) store.add(Sample((start + i * 300) * 1000, null, 1000.0, i * 1000.0 / 12, null))
            store.addSlots((0..11).map { GridSlot(start + it * 300, 2000.0 / 12) })
        }
        app.settings.update { it.copy(tariff = Tariff(Contract.BASE)) }
        runBlocking { app.news.showIfDue(noon.minusMinutes(1)) }
        assertEquals("sans autorisation ou trop tôt", 0, shown.size)
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        runBlocking { app.news.showIfDue(noon) }
        val extras = shown.single().extras
        assertEquals("1,20\u00A0€ économisés cette semaine", extras.getString("android.title"))
        val text = extras.getCharSequence("android.text").toString()
        assertTrue(text, "6,00\u00A0kWh produits, dont 6,00\u00A0kWh utilisés sur place" in text && "12,00\u00A0kWh, soit 2,39\u00A0€" in text && "6 jours mesurés sur 7" in text)

        // Une seule fois par dimanche, et jamais si le réglage est coupé.
        app.getSystemService(android.app.NotificationManager::class.java).cancelAll()
        runBlocking { app.news.showIfDue(noon.plusHours(3)) }
        assertEquals(0, shown.size)
        app.settings.update { it.copy(weeklyNews = false) }
        runBlocking { app.news.showIfDue(noon.plusWeeks(1)) }
        assertEquals(0, shown.size)

        app.settings.update { it.copy(weeklyNews = true, demo = true) }
        rule.onNodeWithText("Appareils").performClick()
        waitFor("Bilan du dimanche")
        rule.onNodeWithText("Essayer maintenant").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(15_000) { rule.mainClock.advanceTimeBy(100); org.robolectric.shadows.ShadowLooper.idleMainLooper(); shown.isNotEmpty() }
        assertTrue("économisés" in shown.single().extras.getString("android.title")!!)
        shot("bilan")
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
        app.settings.update { it.copy(meter = ShellyConfig("10.0.0.2", "mdp"), cloud = cloud, tariff = Tariff(Contract.PEAK_OFFPEAK, 0.21, 0.25, 0.17, listOf(TimeRange(1350, 390), TimeRange(750, 870)), 0.04), plugRole = PlugRole.APPLIANCE) }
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

        // Deux jours sans l'onduleur : la lecture suivante du compteur complète le premier.
        val away = LocalDate.now(zone).minusDays(12)
        val from = away.atStartOfDay(zone).toInstant().toEpochMilli()
        store.add(Sample(from + 10 * hour, 80.0, 500.0, 10_000.0, null))
        for (h in 11..50) store.add(Sample(from + h * hour, 80.0, null, null, null))
        store.add(Sample(from + 58 * hour, 80.0, 500.0, 16_000.0, null))
        val found = (0L..2L).sumOf { EnergyRepository(store, app.settings).day(away.plusDays(it), demo = false).productionWh ?: 0.0 }
        assertEquals(6000.0, found, 5.0)

        val log = BackgroundLog(app)
        val now = 1_800_000_000_000L
        log.add(true, now - 25 * hour); log.add(true, now - 2 * hour); log.add(false, now - 5 * 60_000)
        assertEquals(listOf(Wake(now - 2 * hour, true), Wake(now - 5 * 60_000, false)), BackgroundLog(app).all())
        val said = fr.monsolaire.app.ui.describe(log.all(), now)
        assertTrue(said, said.contains("il y a 5 min, mais aucun appareil") && said.contains("24 h : 1,"))
        assertEquals(10.0, d.importWh!!, 0.01)
        assertEquals(4.0, d.exportWh!!, 0.01)
    }
}

class HeaterScreenTest : ScreenTest() {
    @Test fun `simulation du cumulus`() {
        waitFor("Connecte ton installation")
        rule.onNodeWithText("Voir une démo").performClick()
        waitFor("Démo : données fictives")
        rule.onNodeWithText("Appareils").performClick()
        waitFor("Simulation du cumulus")
        rule.onNodeWithText("Simulation du cumulus").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Eau chaude par jour")
        shot("cumulus-reglages")
        rule.onNodeWithText("Enregistrer").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Résultat dans l'onglet Rapport")
        assertEquals(fr.monsolaire.core.WaterHeater(), SettingsStore(app).settings.value.heater)
        rule.onNodeWithText("Rapport").performClick()
        waitFor("Puissance sur 24 h")
        rule.onNodeWithContentDescription("Période précédente").performClick()
        waitFor("Surplus absorbé par le cumulus")
        shot("cumulus-rapport")
        rule.onNodeWithText("Mois").performClick()
        waitFor("Énergie par jour")
        waitFor("Surplus absorbé par le cumulus")
        app.settings.update { it.copy(heater = null) }
        assertNull(SettingsStore(app).settings.value.heater)
    }
}

/** Pro 3EM réglé en monophasé, téléphone resté endormi toute la nuit. */
class ClampHistoryTest : ScreenTest() {
    @Test fun `totaux du jour relus pince par pince`() {
        val zone = ZoneId.systemDefault()
        val midnight = LocalDate.now(zone).atStartOfDay(zone).toEpochSecond()
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        shelly.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val method = url.pathSegments.last()
                calls += method
                return when {
                    method == "EM1Data.GetRecords" -> MockResponse().setBody("""{"data_blocks":[{"ts":${midnight - 86_400 * 5},"period":60,"records":7200}]}""")
                    method == "EM1Data.GetNetEnergies" -> {
                        val from = url.queryParameter("ts")!!.toLong()
                        val count = (url.queryParameter("end_ts")!!.toLong() - from) / 300
                        val wh = if (url.queryParameter("id") == "0") 20 else 1
                        MockResponse().setBody("""{"data":[{"ts":$from,"period":300,"values":[${List(count.toInt()) { "[$wh]" }.joinToString(",")}]}]}""")
                    }
                    method.startsWith("EMData") -> MockResponse().setResponseCode(404).setBody("""{"code":404,"message":"No handler for $method"}""")
                    else -> MockResponse().setBody("""{"em1:0":{"act_power":600.0},"em1:1":{"act_power":30.0},"em1:2":{"act_power":21.0}}""")
                }
            }
        }
        waitFor("Connecte ton installation")
        app.settings.update { it.copy(meter = ShellyConfig("127.0.0.1:${shelly.port}")) }
        waitFor("Tes trois pinces")
        // Le bouton est sur l'écran Maison, demande la bonne autorisation, puis disparaît.
        rule.onNodeWithText("Autoriser en arrière-plan").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivity.action)
        shot("maison-autoriser")
        rule.onNodeWithText("Rapport").performClick()
        waitFor("Période précédente", description = true)
        rule.onNodeWithContentDescription("Période précédente").performClick()
        // 288 créneaux de 22 Wh.
        waitFor("6,34")
        assertTrue(calls.none { it.startsWith("EMData") })
        rule.onNodeWithText("Appareils").performClick()
        waitFor("Historique du Pro 3EM")
        waitFor("Relu jusqu'au")
        waitFor("Pas encore autorisé")
        shot("historique")
        val power = app.getSystemService(android.os.PowerManager::class.java)
        org.robolectric.Shadows.shadowOf(power).setIgnoringBatteryOptimizations(app.packageName, true)
        rule.onNodeWithText("Maison").performClick()
        waitFor("Tes trois pinces")
        rule.onNodeWithText("Autoriser en arrière-plan").assertDoesNotExist()
        rule.onNodeWithText("Appareils").performClick()
        waitFor("✓ Autorisé en arrière-plan")
    }
}
