package fr.monsolaire.core

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

data class ShellyConfig(val host: String, val password: String = "")

data class PhaseReading(
    val name: String,
    val powerW: Double?,
    val voltage: Double?,
    val current: Double?,
)

/** Mesure du compteur. Puissance positive : soutirage du réseau. Négative : injection. */
data class GridReading(
    val totalW: Double,
    val phases: List<PhaseReading>,
    val triphase: Boolean,
)

data class PlugReading(
    val on: Boolean,
    val powerW: Double,
    val voltage: Double?,
    val current: Double?,
    /** Compteur cumulé depuis la mise en service, en Wh. */
    val energyWh: Double?,
    val temperatureC: Double?,
)

data class ShellyInfo(val id: String, val model: String, val app: String, val name: String?, val authRequired: Boolean)

/** Énergie nette sur un créneau, toutes phases additionnées. Positive : soutirée. Négative : injectée. */
data class GridSlot(val startSec: Long, val netWh: Double)

sealed class DeviceException(message: String, cause: Throwable? = null) : IOException(message, cause)
class BadAddressException : DeviceException("Adresse invalide")
class AuthException : DeviceException("Mot de passe Shelly refusé ou manquant")
class UnreachableException(cause: Throwable) : DeviceException("Appareil injoignable sur le Wi-Fi", cause)
class UnexpectedReplyException(detail: String) : DeviceException(detail)

/** Client de l'API RPC locale des Shelly Gen2, Gen3 et Pro. */
class ShellyClient(private val config: ShellyConfig, base: OkHttpClient = defaultClient) {

    private val root: HttpUrl? = parseHost(config.host)
    private val http = base.newBuilder().authenticator(DigestAuthenticator(config.password)).build()

    suspend fun info(): ShellyInfo {
        // Seule méthode toujours accessible sans mot de passe.
        val r = rpc("Shelly.GetDeviceInfo")
        return ShellyInfo(
            id = r.str("id") ?: throw UnexpectedReplyException("Cet appareil n'est pas un Shelly Gen2, Gen3 ou Pro"),
            model = r.str("model").orEmpty(),
            app = r.str("app").orEmpty(),
            name = r.str("name"),
            authRequired = r.bool("auth_en") ?: false,
        )
    }

    suspend fun grid(): GridReading = parseGrid(rpc("Shelly.GetStatus"))

    suspend fun plug(): PlugReading = parsePlug(rpc("Shelly.GetStatus"))

    suspend fun setPlug(on: Boolean) {
        rpc("Switch.Set", mapOf("id" to "0", "on" to on.toString()))
    }

    /**
     * Relit l'historique enregistré dans le Pro 3EM, par créneaux de 5 minutes.
     * La somme des trois phases est faite avant de séparer soutirage et injection,
     * comme le fait un compteur triphasé.
     */
    suspend fun gridHistory(fromSec: Long, toSec: Long): List<GridSlot> = history("EMData", 0, fromSec, toSec)

    /**
     * Même historique pour un Pro 3EM en profil « monophasé », où chaque pince a le sien.
     * Un créneau n'est gardé que si toutes les pinces l'ont enregistré.
     */
    suspend fun clampHistory(clamps: Int, fromSec: Long, toSec: Long): List<GridSlot> =
        (0 until clamps).flatMap { history("EM1Data", it, fromSec, toSec) }
            .groupBy { it.startSec }.filterValues { it.size == clamps }
            .map { (start, parts) -> GridSlot(start, parts.sumOf { it.netWh }) }.sortedBy { it.startSec }

    private suspend fun history(component: String, id: Int, fromSec: Long, toSec: Long): List<GridSlot> {
        val slots = mutableListOf<GridSlot>()
        var from = fromSec - Math.floorMod(fromSec, SLOT_SEC)
        // Le boîtier découpe les longues réponses ; la borne évite une boucle sans fin.
        repeat(MAX_PAGES) {
            if (from >= toSec) return slots
            val page = rpc(
                "$component.GetNetEnergies",
                mapOf("id" to "$id", "ts" to "$from", "end_ts" to "$toSec", "period" to "$SLOT_SEC"),
            )
            slots += parseNetEnergies(page).filter { it.startSec < toSec }
            val next = page.long("next_record_ts") ?: return slots
            if (next <= from) return slots
            from = next - Math.floorMod(next, SLOT_SEC)
        }
        return slots
    }

    /** Date du plus ancien enregistrement encore présent dans le Pro 3EM, ou null s'il est vide. */
    suspend fun gridHistoryStart(triphase: Boolean = true): Long? =
        rpc(if (triphase) "EMData.GetRecords" else "EM1Data.GetRecords", mapOf("id" to "0", "ts" to "0")).arr("data_blocks").orEmpty()
            .mapNotNull { it.long("ts") }.minOrNull()

    private suspend fun rpc(method: String, params: Map<String, String> = emptyMap()): JsonObject {
        val url = (root ?: throw BadAddressException()).newBuilder()
            .addPathSegment("rpc").addPathSegment(method)
            .apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
        val (code, body) = try {
            http.newCall(Request.Builder().url(url).build()).await()
        } catch (e: IOException) {
            throw UnreachableException(e)
        }
        if (code == 401) throw AuthException()
        if (code !in 200..299) throw UnexpectedReplyException("Réponse $code de l'appareil pour $method")
        return runCatching { json.parseToJsonElement(body) as JsonObject }
            .getOrElse { throw UnexpectedReplyException("Réponse illisible : est-ce bien un Shelly ?") }
    }

    companion object {
        const val SLOT_SEC = 300L
        private const val MAX_PAGES = 60

        val defaultClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()

        /** Accepte « 192.168.1.20 », « 192.168.1.20:80 » ou « http://192.168.1.20/ ». */
        fun parseHost(input: String): HttpUrl? {
            val text = input.trim().trimEnd('/')
            if (text.isEmpty() || text.any { it.isWhitespace() }) return null
            val full = if (text.contains("://")) text else "http://$text"
            return full.toHttpUrlOrNull()?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)?.build()
        }

        internal fun parseGrid(s: JsonElement): GridReading {
            s.obj("em:0")?.let { em ->
                val phases = listOf("a", "b", "c").mapIndexed { i, p ->
                    PhaseReading("Phase ${i + 1}", em.num("${p}_act_power"), em.num("${p}_voltage"), em.num("${p}_current"))
                }
                val total = em.num("total_act_power") ?: sumOrNull(phases.map { it.powerW })
                    ?: throw UnexpectedReplyException("Le compteur ne renvoie pas de puissance")
                return GridReading(total, phases, triphase = true)
            }
            // Profil « monophase » : trois canaux indépendants.
            val channels = (0..2).mapNotNull { i ->
                s.obj("em1:$i")?.let { PhaseReading("Pince ${i + 1}", it.num("act_power"), it.num("voltage"), it.num("current")) }
            }
            val total = sumOrNull(channels.map { it.powerW })
                ?: throw UnexpectedReplyException("Cet appareil n'est pas un compteur Shelly 3EM")
            return GridReading(total, channels, triphase = false)
        }

        internal fun parsePlug(s: JsonElement): PlugReading {
            val sw = s.obj("switch:0") ?: throw UnexpectedReplyException("Cet appareil n'est pas une prise Shelly")
            return PlugReading(
                on = sw.bool("output") ?: false,
                powerW = sw.num("apower") ?: 0.0,
                voltage = sw.num("voltage"),
                current = sw.num("current"),
                // Selon le sens de branchement, la production est comptée dans l'un ou l'autre compteur.
                energyWh = listOfNotNull(sw.obj("aenergy").num("total"), sw.obj("ret_aenergy").num("total")).maxOrNull(),
                temperatureC = sw.obj("temperature").num("tC"),
            )
        }

        internal fun parseNetEnergies(page: JsonElement): List<GridSlot> =
            page.arr("data").orEmpty().flatMap { block ->
                val ts = block.long("ts") ?: return@flatMap emptyList()
                val period = block.long("period") ?: SLOT_SEC
                block.arr("values").orEmpty().mapIndexedNotNull { i, row ->
                    val phases = (row as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }.orEmpty()
                    sumOrNull(phases)?.let { GridSlot(ts + i * period, it) }
                }
            }

        private fun sumOrNull(values: List<Double?>): Double? =
            values.filterNotNull().takeIf { it.isNotEmpty() }?.sum()
    }
}

/** Authentification Digest SHA-256 des Shelly (l'utilisateur est toujours « admin »). */
internal class DigestAuthenticator(private val password: String) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        if (password.isEmpty()) return null
        val challenge = response.headers("WWW-Authenticate").firstOrNull { it.startsWith("Digest", true) } ?: return null
        val fields = FIELD.findAll(challenge.substring(6))
            .associate { it.groupValues[1].lowercase() to (it.groupValues[2].ifEmpty { it.groupValues[3] }) }
        // Déjà essayé avec ce mot de passe : inutile d'insister, sauf si le jeton a seulement expiré.
        if (response.request.header("Authorization") != null &&
            (fields["stale"]?.lowercase() != "true" || response.priorResponse?.priorResponse != null)
        ) return null

        val realm = fields["realm"] ?: return null
        val nonce = fields["nonce"] ?: return null
        val request = response.request
        val uri = request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: "")
        val cnonce = ByteArray(8).also(random::nextBytes).hex()
        val ha1 = sha256("admin:$realm:$password")
        val ha2 = sha256("${request.method}:$uri")
        val digest = sha256("$ha1:$nonce:$NC:$cnonce:auth:$ha2")
        return request.newBuilder().header(
            "Authorization",
            "Digest username=\"admin\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", " +
                "algorithm=SHA-256, qop=auth, nc=$NC, cnonce=\"$cnonce\", response=\"$digest\"",
        ).build()
    }

    companion object {
        private const val NC = "00000001"
        private val FIELD = Regex("(\\w+)\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))")
        private val random = SecureRandom()
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
        internal fun sha256(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).hex()
    }
}

internal suspend fun Call.await(): Pair<Int, String> = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
        override fun onResponse(call: Call, response: Response) {
            try {
                cont.resume(response.use { it.code to it.body!!.string() })
            } catch (e: IOException) {
                cont.resumeWithException(e)
            }
        }
    })
}
