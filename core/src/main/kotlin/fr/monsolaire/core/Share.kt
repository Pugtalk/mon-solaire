package fr.monsolaire.core

import java.io.IOException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Relevé instantané d'une maison, transmis à l'autre. */
data class SharedHome(
    val name: String, val sentMs: Long, val gridW: Double?, val solarW: Double?, val storageW: Double?,
    val phasesW: List<Double?> = emptyList(), val triphase: Boolean = false,
    /** Journée en cours. Elle voyage avec le relevé pour ne pas demander d'envoi de plus. */
    val today: SharedDay? = null,
)

/** Ce que le relais a gardé : le dernier relevé, les journées et l'heure du dernier message, en secondes. */
data class Received(val home: SharedHome?, val days: List<SharedDay>, val lastSec: Long?)

/**
 * Code secret d'une maison. Il désigne sa boîte de dépôt et chiffre ses relevés : le relais ne voit
 * que des données illisibles, et celui qui a le code peut lire, jamais commander un appareil.
 */
class ShareCode private constructor(val text: String, private val secret: ByteArray) {
    val topic = "ms" + derive("boite").take(16).joinToString("") { "%02x".format(it) }
    private val key = SecretKeySpec(derive("chiffrement"), "AES")

    private fun derive(use: String) = MessageDigest.getInstance("SHA-256").digest(use.toByteArray() + secret)

    fun encrypt(home: SharedHome): String {
        val full = write(home).toByteArray()
        return seal(if (full.size <= MAX_BYTES) full else write(home.copy(today = null)).toByteArray())
    }

    /** Un message par paquet de journées. Les versions 1.6 et antérieures les ignorent. */
    fun encryptDays(days: List<SharedDay>): List<String> = SharedDays.pack(days, MAX_BYTES - 1).map { seal(byteArrayOf(DAYS) + it) }

    private fun seal(content: ByteArray): String {
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce)) }
        return Base64.getEncoder().encodeToString(nonce + cipher.doFinal(content))
    }

    /** Null si le message n'a pas été écrit avec ce code. */
    fun decrypt(message: String): SharedHome? = open(message)?.takeIf { it.firstOrNull() != DAYS }?.let { read(it.decodeToString()) }

    fun decryptDays(message: String): List<SharedDay> = open(message)?.let(::daysIn).orEmpty()

    internal fun daysIn(content: ByteArray): List<SharedDay> =
        if (content.firstOrNull() == DAYS) SharedDays.read(content.copyOfRange(1, content.size))
        else listOfNotNull(read(content.decodeToString())?.today)

    internal fun open(message: String): ByteArray? = try {
        val bytes = Base64.getDecoder().decode(message)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, NONCE)) }
        cipher.doFinal(bytes, NONCE, bytes.size - NONCE)
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        private const val PREFIX = "solaire-"
        private const val NONCE = 12
        private const val DAYS: Byte = 2

        /** 4 096 octets par message sur ntfy, une fois le chiffrement et l'écriture en base 64 ajoutés. */
        private const val MAX_BYTES = 3_000
        private val random = SecureRandom()
        private val pattern = Regex("$PREFIX([A-Za-z0-9_-]{32})(?![A-Za-z0-9_-])")

        fun create(): ShareCode = parse(PREFIX + Base64.getUrlEncoder().encodeToString(ByteArray(24).also(random::nextBytes)))!!

        /** Retrouve le code même au milieu du message dans lequel il a été envoyé. */
        fun parse(text: String): ShareCode? =
            pattern.find(text)?.let { ShareCode(it.value, Base64.getUrlDecoder().decode(it.groupValues[1])) }

        fun write(h: SharedHome): String {
            fun w(v: Double?) = v?.let { JsonPrimitive(it.roundToLong()) } ?: JsonNull
            return JsonObject(
                buildMap {
                    putAll(mapOf(
                    "v" to JsonPrimitive(1), "n" to JsonPrimitive(h.name), "t" to JsonPrimitive(h.sentMs),
                    "g" to w(h.gridW), "s" to w(h.solarW), "b" to w(h.storageW),
                    ))
                    if (h.phasesW.isNotEmpty()) {
                        put("p", JsonArray(h.phasesW.map(::w)))
                        put("tri", JsonPrimitive(h.triphase))
                    }
                    h.today?.let { put("j", JsonPrimitive(Base64.getEncoder().encodeToString(SharedDays.write(listOf(it))))) }
                },
            ).toString()
        }

        fun read(text: String): SharedHome? {
            val o = json.parseToJsonElement(text) as? JsonObject ?: return null
            if (o.long("v") != 1L) return null
            return SharedHome(o.str("n").orEmpty().take(40), o.long("t") ?: return null, o.num("g"), o.num("s"), o.num("b"),
                o.arr("p").orEmpty().map { (it as? JsonPrimitive)?.doubleOrNull }, o.bool("tri") ?: false,
                o.str("j")?.let { SharedDays.read(Base64.getDecoder().decode(it)).firstOrNull() },
            )
        }
    }
}

/** Dépôt et lecture des relevés chiffrés sur un serveur ntfy, qui les garde 12 heures. */
class ShareClient(private val server: () -> String, private val http: OkHttpClient = ShellyClient.defaultClient) {

    suspend fun send(code: ShareCode, home: SharedHome) = post(code, code.encrypt(home))

    suspend fun sendDays(code: ShareCode, days: List<SharedDay>) = code.encryptDays(days).forEach { post(code, it) }

    private suspend fun post(code: ShareCode, message: String) {
        call(Request.Builder().url(server().toHttpUrl().newBuilder().addPathSegment(code.topic).build()).header("Firebase", "no").post(message.toRequestBody()).build())
    }

    /** Tout ce qui a été déposé depuis [sinceSec]. Pour une même journée, la dernière reçue est la plus à jour. */
    suspend fun receive(code: ShareCode, sinceSec: Long?): Received {
        val url = server().toHttpUrl().newBuilder().addPathSegment(code.topic).addPathSegment("json")
            .addQueryParameter("poll", "1").addQueryParameter("since", sinceSec?.toString() ?: "all").build()
        val events = call(Request.Builder().url(url).build()).lineSequence().filter { it.isNotBlank() }
            .mapNotNull { line -> runCatching { json.parseToJsonElement(line) }.getOrNull()?.takeIf { it.str("event") == "message" } }.toList()
        val contents = events.mapNotNull { it.str("message")?.let(code::open) }
        return Received(
            events.mapNotNull { it.str("message")?.let(code::decrypt) }.maxByOrNull { it.sentMs },
            contents.flatMap(code::daysIn), events.mapNotNull { it.long("time") }.maxOrNull(),
        )
    }

    private suspend fun call(request: Request): String {
        val (status, body) = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw UnexpectedReplyException("Partage injoignable : vérifie la connexion Internet")
        }
        if (status == 429) throw UnexpectedReplyException("Le service de partage a trop de demandes depuis ce réseau, nouvel essai plus tard")
        if (status !in 200..299) throw UnexpectedReplyException("Le service de partage répond $status")
        return body
    }
}
