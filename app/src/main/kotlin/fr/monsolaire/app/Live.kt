package fr.monsolaire.app

import fr.monsolaire.core.DeviceException
import fr.monsolaire.core.DeyeClient
import fr.monsolaire.core.DeyeReading
import fr.monsolaire.core.GridReading
import fr.monsolaire.core.LiveBalance
import fr.monsolaire.core.PlugReading
import fr.monsolaire.core.PlugRole
import fr.monsolaire.core.Sample
import fr.monsolaire.core.ShellyClient
import fr.monsolaire.core.ShellyCloud
import fr.monsolaire.core.ShellyConfig
import fr.monsolaire.core.SunologyClient
import fr.monsolaire.core.SunologyState
import fr.monsolaire.core.UnreachableException
import fr.monsolaire.core.computeBalance
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/** Dernière lecture d'un appareil. [value] et [error] peuvent coexister le temps d'une brève coupure. */
data class Reading<T>(val value: T? = null, val error: String? = null, val viaCloud: Boolean = false)

data class LiveState(
    val grid: Reading<GridReading>? = null,
    val plug: Reading<PlugReading>? = null,
    val sunology: SunologyState? = null,
    val balance: LiveBalance = LiveBalance(null, null, null, null),
    val timeMs: Long = 0,
    val deye: Reading<DeyeReading>? = null,
)

/** Vrai quand chaque appareil configuré a répondu ou échoué. */
val LiveState.settled: Boolean get() {
    fun done(r: Reading<*>?) = r == null || r.value != null || r.error != null
    val hub = sunology.let { it == null || it.error != null || (it.connected && it.devices.isNotEmpty() && !balance.solarPartial) }
    return done(grid) && done(plug) && done(deye) && hub
}

private const val GRID_POLL_MS = 1_000L
private const val PLUG_POLL_MS = 2_000L
private const val DEYE_POLL_MS = 30_000L
private const val CLOUD_POLL_MS = 6_000L
private const val KEEP_MS = 20_000L
private const val DEYE_KEEP_MS = 5 * 60_000L

/** Lit un Shelly sur le Wi-Fi de la maison et, s'il est injoignable, par le compte Shelly. */
class ShellySource<T>(
    private val local: (suspend () -> T)?,
    private val cloud: (suspend () -> T)?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var skipLocalUntil = 0L

    suspend fun read(): Reading<T> {
        if (local != null && (cloud == null || clock() >= skipLocalUntil)) {
            try {
                return Reading(local.invoke())
            } catch (e: UnreachableException) {
                if (cloud == null) throw e
                // Hors de la maison : inutile d'attendre le Wi-Fi à chaque lecture.
                skipLocalUntil = clock() + 30_000
            }
        }
        return Reading(cloud!!.invoke(), viaCloud = true)
    }
}

private fun <T> poll(source: ShellySource<T>, everyMs: Long, keepMs: Long = KEEP_MS): Flow<Reading<T>> = flow {
    var last = Reading<T>()
    var lastMs = 0L
    emit(last)
    while (true) {
        try {
            last = source.read()
            lastMs = System.currentTimeMillis()
            emit(last)
        } catch (e: DeviceException) {
            // Au-delà de quelques secondes, une ancienne mesure ne doit plus passer pour du direct.
            val keep = System.currentTimeMillis() - lastMs < keepMs
            emit(if (keep) last.copy(error = e.message) else Reading(error = e.message))
        }
        delay(if (last.viaCloud) CLOUD_POLL_MS else everyMs)
    }
}

fun liveStates(s: AppSettings): Flow<LiveState> {
    val cloud = s.cloud?.let { ShellyCloud(it) }
    fun <T> source(config: ShellyConfig?, id: String?, everyMs: Long, local: suspend ShellyClient.() -> T, remote: suspend ShellyCloud.(String) -> T): Flow<Reading<T>?> {
        val client = config?.let { ShellyClient(it) }
        val cloudId = id?.takeIf { it.isNotBlank() }
        if (client == null && cloudId == null) return flowOf(null)
        return poll(ShellySource(client?.let { { it.local() } }, cloudId?.let { { cloud!!.remote(it) } }), everyMs)
    }
    val grid = source(s.meter, s.cloud?.meterId, GRID_POLL_MS, { grid() }, { grid(it) })
    val plug = source(s.plug, s.cloud?.plugId, PLUG_POLL_MS, { plug() }, { plug(it) })
    val sunology = s.sunology?.let { c ->
        flow<SunologyState?> { emit(SunologyState()); SunologyClient(c).states().collect { emit(it) } }
    } ?: flowOf<SunologyState?>(null)
    val deye: Flow<Reading<DeyeReading>?> = s.deye?.let { DeyeClient(it) }
        ?.let { poll(ShellySource(it::read, null), DEYE_POLL_MS, DEYE_KEEP_MS) } ?: flowOf(null)
    // Recalcule aussi sans nouveau message, pour que les mesures vieillissent.
    val tick = flow { while (true) { emit(Unit); delay(30_000) } }
    return combine(grid, plug, sunology, deye, tick) { g, p, u, d, _ ->
        val now = System.currentTimeMillis()
        LiveState(g, p, u, computeBalance(g?.value, p?.value, s.plugRole, u, now, s.deye != null, d?.value), now, d)
    }
}

suspend fun commandPlug(s: AppSettings, on: Boolean) {
    val remoteId = s.cloud?.plugId?.takeIf { it.isNotBlank() }
    try {
        s.plug?.let { ShellyClient(it).setPlug(on); return }
    } catch (e: UnreachableException) {
        if (remoteId == null) throw e
    }
    if (remoteId != null) ShellyCloud(s.cloud).setPlug(remoteId, on)
}

/** Relevé à conserver, ou null si rien n'est mesuré en ce moment. */
fun LiveState.toSample(role: PlugRole): Sample? {
    val b = balance
    val sample = Sample(
        timeMs = timeMs,
        gridW = b.gridW,
        // Une somme incomplète fausserait le bilan de la journée.
        solarW = b.solarW.takeUnless { b.solarPartial },
        solarCounterWh = if (deye != null) deye.value?.energyWh else plug?.value?.energyWh.takeIf { role == PlugRole.SOLAR },
        storageW = b.storageW,
    )
    return sample.takeIf { it.gridW != null || it.solarW != null || it.solarCounterWh != null }
}
