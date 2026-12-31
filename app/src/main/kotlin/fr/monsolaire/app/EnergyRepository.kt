package fr.monsolaire.app

import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.DeviceException
import fr.monsolaire.core.ShellyClient
import fr.monsolaire.core.computeDay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class EnergyRepository(private val store: HistoryStore, private val settings: SettingsStore) {
    private val syncLock = Mutex()
    private val revision = MutableStateFlow(0)

    /** Change à chaque nouvelle donnée, pour rafraîchir les bilans affichés. */
    val changes: StateFlow<Int> = revision

    private var cacheRevision = -1
    private val cache = HashMap<LocalDate, DayEnergy>()

    suspend fun day(date: LocalDate, demo: Boolean): DayEnergy = withContext(Dispatchers.Default) {
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        if (demo) return@withContext DemoData.day(date, zone, now)
        val rev = revision.value
        synchronized(cache) {
            if (cacheRevision != rev) {
                // Un nouveau relevé ne modifie que les jours récents.
                cache.keys.removeAll { it >= LocalDate.now(zone).minusDays(2) }
                cacheRevision = rev
            }
            cache[date]
        } ?: run {
            val from = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val to = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            computeDay(date, zone, now, store.samples(from, to), store.slots(from, to), settings.settings.value.deye != null)
                .also { synchronized(cache) { cache[date] = it } }
        }
    }

    /** Premier jour qui contient une mesure. */
    suspend fun firstDay(): LocalDate? = withContext(Dispatchers.IO) {
        store.firstTimeMs()?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() }
    }

    suspend fun record(state: LiveState) = withContext(Dispatchers.IO) {
        val s = settings.settings.value
        if (s.demo) return@withContext
        state.toSample(s.plugRole)?.let {
            // Le compteur retrouvé après une longue absence complète aussi les jours précédents.
            val lost = it.solarCounterWh != null && (store.lastCounterMs() ?: it.timeMs) < it.timeMs - 86_400_000
            store.add(it)
            if (lost) synchronized(cache) { cache.clear() }
            revision.value++
        }
    }

    /** Un relevé isolé, en attendant que chaque appareil configuré ait répondu ou échoué. */
    suspend fun recordOnce(): LiveState? {
        val s = settings.settings.value
        if (s.demo || !s.configured) return null
        var last: LiveState? = null
        withTimeoutOrNull(45_000) {
            liveStates(s).first { state ->
                last = state
                state.settled
            }
        }
        last?.let { record(it) }
        return last
    }

    /** Copie dans le téléphone ce que le Pro 3EM a enregistré depuis la dernière fois. */
    suspend fun syncGrid() = withContext(Dispatchers.IO) {
        val s = settings.settings.value
        val meter = s.meter ?: return@withContext
        if (s.demo) return@withContext
        syncLock.withLock {
            try {
                val client = ShellyClient(meter)
                val from = store.lastSlot()?.plus(ShellyClient.SLOT_SEC)
                    ?: client.gridHistoryStart()?.let { it + Math.floorMod(-it, ShellyClient.SLOT_SEC) }
                    ?: return@withLock
                // Deux minutes de marge : le boîtier enregistre chaque minute avec un léger retard.
                val now = System.currentTimeMillis() / 1000 - 120
                val to = now - now % ShellyClient.SLOT_SEC
                if (from >= to) return@withLock
                val slots = client.gridHistory(from, to)
                if (slots.isNotEmpty()) {
                    store.addSlots(slots)
                    val first = Instant.ofEpochSecond(slots.first().startSec).atZone(ZoneId.systemDefault()).toLocalDate()
                    synchronized(cache) { cache.keys.removeAll { it >= first } }
                    revision.value++
                }
            } catch (_: DeviceException) {
                // Hors de la maison, ou profil monophasé sans historique commun : les relevés suffisent.
            }
        }
    }
}
