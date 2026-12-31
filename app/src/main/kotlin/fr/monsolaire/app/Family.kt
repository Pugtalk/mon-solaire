package fr.monsolaire.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.edit
import fr.monsolaire.core.DeviceException
import fr.monsolaire.core.ShareClient
import fr.monsolaire.core.ShareCode
import fr.monsolaire.core.SharedDay
import fr.monsolaire.core.SharedDays
import fr.monsolaire.core.SharedHome
import fr.monsolaire.core.cost
import fr.monsolaire.core.simulate
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Dernier relevé reçu de l'autre maison, et dernier envoi de celle-ci. */
data class FamilyState(val home: SharedHome? = null, val days: Map<LocalDate, SharedDay> = emptyMap(), val error: String? = null, val sentMs: Long = 0, val sendError: String? = null)

/** Journées reçues de l'autre maison, gardées pour rester lisibles sans connexion. */
class FamilyStore(context: Context) : SQLiteOpenHelper(context, "family.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) = db.execSQL("CREATE TABLE day(date INTEGER PRIMARY KEY, data BLOB NOT NULL)")
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun load(): List<SharedDay> = readableDatabase.rawQuery("SELECT data FROM day ORDER BY date", null)
        .use { c -> buildList { while (c.moveToNext()) addAll(SharedDays.read(c.getBlob(0))) } }

    fun save(days: Collection<SharedDay>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            days.forEach {
                db.insertWithOnConflict("day", null, ContentValues().apply {
                    put("date", it.energy.date.toEpochDay())
                    put("data", SharedDays.write(listOf(it)))
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clear() { writableDatabase.delete("day", null, null) }
}

/** Échange de relevés chiffrés entre deux maisons, chacune avec son propre code. */
class Family(
    context: Context,
    private val settings: SettingsStore,
    private val repository: EnergyRepository,
    private val store: FamilyStore,
    private val client: ShareClient,
) {
    private val prefs = context.getSharedPreferences("family", Context.MODE_PRIVATE)
    private val sending = Mutex()
    private val receiving = Mutex()
    private var loaded = false
    private val flow = MutableStateFlow(FamilyState(prefs.getString("latest", null)?.let(ShareCode::read), sentMs = prefs.getLong("sentMs", 0)))
    val state: StateFlow<FamilyState> = flow

    /** Envoie un relevé complet, au plus toutes les 5 minutes pour rester dans la limite gratuite du relais. */
    suspend fun send(live: LiveState?, nowMs: Long = System.currentTimeMillis()) {
        val s = settings.settings.value
        val code = s.shareCode?.let(ShareCode::parse) ?: return
        val b = live?.takeIf { it.settled }?.balance ?: return
        if (s.demo || (b.gridW == null && b.solarW == null) || !sending.tryLock()) return
        try {
            if (nowMs - prefs.getLong("triedMs", 0) in 0 until SEND_EVERY_MS) return
            prefs.edit { putLong("triedMs", nowMs) }
            withContext(Dispatchers.IO) {
                val grid = live?.grid?.value
                client.send(code, SharedHome(
                    s.shareName.ifBlank { "L'autre maison" }, nowMs, b.gridW, b.solarW, b.storageW,
                    grid?.phases?.map { it.powerW }.orEmpty(), grid?.triphase ?: false,
                    shared(LocalDate.now()),
                ))
            }
            prefs.edit { putLong("sentMs", nowMs) }
            flow.update { it.copy(sentMs = nowMs, sendError = null) }
            sendHistory(code, nowMs)
        } catch (e: DeviceException) {
            // Nouvel essai au prochain relevé.
            flow.update { it.copy(sendError = e.message) }
        } finally {
            sending.unlock()
        }
    }

    /**
     * Renvoie toutes les journées passées de temps en temps : le relais les oublie après 12 heures,
     * et l'autre téléphone peut rester éteint plusieurs jours. Les plus récentes partent avec leur courbe.
     */
    private suspend fun sendHistory(code: ShareCode, nowMs: Long) {
        val fresh = prefs.getString("historyTo", null) == code.topic && nowMs - prefs.getLong("historyMs", 0) in 0 until HISTORY_EVERY_MS
        if (fresh) return
        val today = LocalDate.now()
        val first = repository.firstDay() ?: return
        val days = generateSequence(today.minusDays(1)) { it.minusDays(1) }.takeWhile { it >= first }.take(MAX_DAYS).toList()
            .map { date -> shared(date).let { if (date < today.minusDays(CURVE_DAYS)) it.withoutCurve() else it } }
            .filter { it.energy.productionWh != null || it.energy.importWh != null }
        val doneMs = try {
            withContext(Dispatchers.IO) { client.sendDays(code, days) }
            nowMs
        } catch (_: DeviceException) {
            // Nouvel essai dans une heure, pour ne pas épuiser la limite gratuite.
            nowMs - HISTORY_EVERY_MS + RETRY_MS
        }
        prefs.edit { putString("historyTo", code.topic); putLong("historyMs", doneMs) }
    }

    private suspend fun shared(date: LocalDate): SharedDay {
        val tariff = settings.settings.value.tariff
        val day = repository.day(date, false)
        return SharedDay(day, day.cost(tariff), tariff.contract, settings.settings.value.heater?.let { day.simulate(it, tariff) })
    }

    suspend fun receive() = receiving.withLock {
        val code = settings.settings.value.familyCode?.let(ShareCode::parse) ?: return@withLock
        // Un autre code désigne une autre maison.
        if (prefs.getString("from", null) != code.topic) {
            forget()
            prefs.edit { putString("from", code.topic) }
        }
        if (!loaded) {
            loaded = true
            // Les vieilles courbes restent sur le disque : en mémoire, les totaux suffisent.
            val recent = LocalDate.now().minusDays(CURVES_IN_MEMORY)
            keep(withContext(Dispatchers.IO) { store.load() }.map { if (it.energy.date < recent) it.withoutCurve() else it })
        }
        val old = flow.value.home
        try {
            val received = withContext(Dispatchers.IO) { client.receive(code, prefs.getLong("lastSec", 0).takeIf { it > 0 }) }
            val new = received.home?.takeIf { it.sentMs > (old?.sentMs ?: 0) }?.copy(today = null)
            val changed = keep(received.days)
            withContext(Dispatchers.IO) { store.save(changed) }
            prefs.edit {
                if (new != null) putString("latest", ShareCode.write(new))
                received.lastSec?.let { putLong("lastSec", it) }
            }
            flow.update { it.copy(home = new ?: old, error = null) }
        } catch (e: DeviceException) {
            flow.update { it.copy(error = e.message) }
        }
    }

    suspend fun stopFollowing() = receiving.withLock { forget() }

    /** Ajoute les journées à l'affichage et renvoie celles qui apportent du nouveau. */
    private fun keep(days: List<SharedDay>): Collection<SharedDay> {
        val known = flow.value.days
        val changed = days.associateBy { it.energy.date }.mapValues { (date, day) ->
            // Un bilan identique reçu sans sa courbe ne doit pas effacer celle déjà gardée.
            val old = known[date]
            if (day.energy.curve.isEmpty() && old != null && old.withoutCurve().energy == day.energy) day.copy(energy = old.energy) else day
        }.filter { (date, day) -> day != known[date] }
        if (changed.isNotEmpty()) flow.update { it.copy(days = known + changed) }
        return changed.values
    }

    private suspend fun forget() {
        withContext(Dispatchers.IO) { store.clear() }
        prefs.edit { remove("latest"); remove("from"); remove("lastSec") }
        flow.update { it.copy(home = null, days = emptyMap(), error = null) }
    }

    private companion object {
        const val SEND_EVERY_MS = 5 * 60_000L
        const val HISTORY_EVERY_MS = 5 * 3_600_000L
        const val RETRY_MS = 3_600_000L
        const val CURVE_DAYS = 7L
        const val CURVES_IN_MEMORY = 60L
        const val MAX_DAYS = 800
    }
}
