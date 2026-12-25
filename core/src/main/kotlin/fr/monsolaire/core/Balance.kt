package fr.monsolaire.core

import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

enum class PlugRole { SOLAR, APPLIANCE }

enum class SolarSource { PLUG, SUNOLOGY, DEYE }

/** Bilan instantané. Une valeur inconnue reste null au lieu d'être affichée à zéro. */
data class LiveBalance(
    val gridW: Double?,
    val solarW: Double?,
    val storageW: Double?,
    val solarSource: SolarSource?,
    /** Au moins un panneau Sunology n'a pas donné de mesure récente alors qu'il fait jour. */
    val solarPartial: Boolean = false,
) {
    val homeW: Double? = if (gridW != null && solarW != null) max(0.0, gridW + solarW + (storageW ?: 0.0)) else null
    val importW: Double? = gridW?.let { max(0.0, it) }
    val exportW: Double? = gridW?.let { max(0.0, -it) }

    /** Part de la consommation couverte sans le réseau, de 0 à 1. */
    val autonomy: Double? = if (homeW != null && importW != null && homeW > 0) (1 - importW / homeW).coerceIn(0.0, 1.0) else null
}

fun computeBalance(
    grid: GridReading?,
    plug: PlugReading?,
    plugRole: PlugRole,
    sunology: SunologyState?,
    nowMs: Long,
    hasDeye: Boolean = false,
    deye: DeyeReading? = null,
): LiveBalance {
    val storage = sunology?.takeIf { it.connected }?.batteries
        ?.filter { it.isFresh(nowMs) }?.mapNotNull { it.batteryW }?.takeIf { it.isNotEmpty() }?.sum()

    if (hasDeye) {
        // L'onduleur s'éteint la nuit : son silence vaut alors 0 W, mais reste inconnu le jour.
        val power = deye?.powerW ?: if (isNightInFrance(nowMs)) 0.0 else null
        return LiveBalance(grid?.totalW, power, storage, SolarSource.DEYE)
    }
    if (plugRole == PlugRole.SOLAR && plug != null) {
        // Selon le sens de branchement, une production peut être mesurée négative.
        return LiveBalance(grid?.totalW, abs(plug.powerW), storage, SolarSource.PLUG)
    }
    val panels = sunology?.takeIf { it.connected }?.solar.orEmpty()
    if (panels.isEmpty()) return LiveBalance(grid?.totalW, null, storage, null)
    val fresh = panels.filter { it.isFresh(nowMs) }
    val night = isNightInFrance(nowMs)
    // Les micro-onduleurs s'éteignent la nuit : silence la nuit = 0 W, silence le jour = inconnu.
    val power = if (fresh.isEmpty() && !night) null else fresh.sumOf { max(0.0, it.outputW ?: it.panelW ?: 0.0) }
    return LiveBalance(
        grid?.totalW, power, storage, SolarSource.SUNOLOGY,
        solarPartial = !night && fresh.size < panels.size,
    )
}

/** Soleil sous l'horizon au centre de la France métropolitaine (formule simplifiée, à quelques minutes près). */
fun isNightInFrance(nowMs: Long): Boolean {
    val t = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC)
    val declination = Math.toRadians(-23.44 * cos(2 * PI * (t.dayOfYear + 10) / 365.0))
    val solarHour = t.hour + t.minute / 60.0 + 2.5 / 15
    val latitude = Math.toRadians(46.6)
    val elevation = asin(
        sin(latitude) * sin(declination) + cos(latitude) * cos(declination) * cos(Math.toRadians(15 * (solarHour - 12))),
    )
    return Math.toDegrees(elevation) < -1
}

/** Indique si la maison n'achète rien au réseau, au fil des mesures. */
data class GridFree(
    val active: Boolean = false,
    /** Le compteur annonce durablement plus d'injection que de production : mesure à vérifier. */
    val suspect: Boolean = false,
    private val clearSinceMs: Long? = null,
    private val doubtSinceMs: Long? = null,
) {
    /**
     * Le moindre watt acheté désactive aussitôt. Il faut ensuite trois secondes sans achat pour
     * réactiver, ce qui évite de clignoter autour de zéro. Une mesure absente ou impossible
     * (injecter plus que la production, par exemple avec une pince à l'envers) n'active jamais.
     */
    fun next(b: LiveBalance, nowMs: Long): GridFree {
        val grid = b.gridW ?: return GridFree()
        val solar = when {
            isNightInFrance(nowMs) -> b.solarW ?: 0.0
            // L'onduleur a jusqu'à 5 minutes de retard sur le compteur : les comparer tromperait.
            b.solarSource == SolarSource.DEYE -> null
            else -> b.solarW
        }
        val possible = solar?.let { it + max(0.0, b.storageW ?: 0.0) }
        val impossible = possible != null && -grid > possible * 1.1 + 50
        val clear = if (grid < 0.5 && !impossible) clearSinceMs ?: nowMs else null
        val doubt = if (impossible) doubtSinceMs ?: nowMs else null
        return GridFree(
            active = clear != null && nowMs - clear >= CLEAR_MS,
            suspect = doubt != null && nowMs - doubt >= DOUBT_MS,
            clearSinceMs = clear, doubtSinceMs = doubt,
        )
    }

    private companion object {
        const val CLEAR_MS = 3_000L
        const val DOUBT_MS = 10_000L
    }
}
