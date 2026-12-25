package fr.monsolaire.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Accès à distance par le compte Shelly. Serveur et clé viennent de l'application Shelly. */
data class CloudConfig(val server: String, val key: String, val meterId: String = "", val plugId: String = "")

/**
 * API officielle « Cloud Control » v2 de Shelly.
 * Un seul appel lit les deux appareils, et les appels sont espacés : Shelly en accepte un par seconde.
 */
class ShellyCloud(
    private val root: HttpUrl?,
    private val key: String,
    private val ids: List<String>,
    http: OkHttpClient = ShellyClient.defaultClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(c: CloudConfig) : this(parseServer(c.server), c.key.trim(), listOf(c.meterId, c.plugId).map(::cloudId).filter { it.isNotEmpty() })

    private val http = http.newBuilder().readTimeout(12, TimeUnit.SECONDS).build()
    private val lock = Mutex()
    private var lastCallMs = 0L
    private var statusMs = 0L
    private var statuses: Map<String, JsonObject> = emptyMap()

    suspend fun grid(id: String): GridReading = ShellyClient.parseGrid(status(id))

    suspend fun plug(id: String): PlugReading = ShellyClient.parsePlug(status(id))

    suspend fun setPlug(id: String, on: Boolean) {
        lock.withLock {
            post("set/switch", buildJsonObject { put("id", cloudId(id)); put("channel", 0); put("on", on) })
            statusMs = 0
        }
    }

    private suspend fun status(rawId: String): JsonObject = lock.withLock {
        if (clock() - statusMs > REUSE_MS) {
            val body = post("get", buildJsonObject {
                putJsonArray("ids") { ids.forEach { add(it) } }
                putJsonArray("select") { add("status") }
            })
            val list = runCatching { json.parseToJsonElement(body) as JsonArray }
                .getOrElse { throw UnexpectedReplyException("Réponse illisible du compte Shelly") }
            statuses = list.mapNotNull { d -> d.str("id")?.let { cloudId(it) to d as JsonObject } }.toMap()
            statusMs = clock()
        }
        val device = statuses[cloudId(rawId)] ?: throw UnexpectedReplyException("Appareil absent du compte Shelly")
        if (device.long("online") == 0L || device.bool("online") == false) {
            throw UnexpectedReplyException("Appareil hors ligne d'après le compte Shelly")
        }
        device.obj("status") ?: throw UnexpectedReplyException("Le compte Shelly ne donne pas l'état de l'appareil")
    }

    private suspend fun post(path: String, body: JsonObject): String {
        val url = (root ?: throw BadAddressException()).newBuilder()
            .addPathSegments("v2/devices/api/$path").addQueryParameter("auth_key", key).build()
        delay((lastCallMs + MIN_INTERVAL_MS - clock()).coerceIn(0, MIN_INTERVAL_MS))
        val request = Request.Builder().url(url).post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val (code, text) = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw CloudUnreachableException(e)
        } finally {
            lastCallMs = clock()
        }
        return when {
            code in 200..299 -> text
            code == 401 || code == 403 -> throw CloudAuthException()
            code == 429 -> throw UnexpectedReplyException("Compte Shelly très sollicité, nouvel essai dans un instant")
            else -> {
                val error = runCatching { json.parseToJsonElement(text).str("error") }.getOrNull()
                throw UnexpectedReplyException("Le compte Shelly répond ${error ?: code}")
            }
        }
    }

    companion object {
        private const val REUSE_MS = 4_000L
        private const val MIN_INTERVAL_MS = 1_100L

        /** La clé donne accès à tout le compte : elle ne part jamais en clair. */
        fun parseServer(input: String): HttpUrl? =
            ShellyClient.parseHost(input.trim().removePrefix("https://").removePrefix("http://"))
                ?.let { u -> u.newBuilder().scheme("https").port(if (u.port == 80) 443 else u.port).build() }

        /** « shellypro3em-A1B2C3D4E5F6 » et « a1b2c3d4e5f6 » désignent le même appareil. */
        fun cloudId(id: String): String = id.trim().substringAfterLast('-').lowercase()
    }
}

class CloudAuthException : DeviceException("Clé du compte Shelly refusée")
class CloudUnreachableException(cause: Throwable) : DeviceException("Compte Shelly injoignable", cause)
