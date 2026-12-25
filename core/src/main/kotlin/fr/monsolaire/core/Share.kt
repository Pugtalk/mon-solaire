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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Relevé instantané d'une maison, transmis à l'autre. */
data class SharedHome(val name: String, val sentMs: Long, val gridW: Double?, val solarW: Double?, val storageW: Double?)

/**
 * Code secret d'une maison. Il désigne sa boîte de dépôt et chiffre ses relevés : le relais ne voit
 * que des données illisibles, et celui qui a le code peut lire, jamais commander un appareil.
 */
class ShareCode private constructor(val text: String, private val secret: ByteArray) {
    val topic = "ms" + derive("boite").take(16).joinToString("") { "%02x".format(it) }
    private val key = SecretKeySpec(derive("chiffrement"), "AES")

    private fun derive(use: String) = MessageDigest.getInstance("SHA-256").digest(use.toByteArray() + secret)

    fun encrypt(home: SharedHome): String {
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce)) }
        return Base64.getEncoder().encodeToString(nonce + cipher.doFinal(write(home).toByteArray()))
    }

    /** Null si le message n'a pas été écrit avec ce code. */
    fun decrypt(message: String): SharedHome? = try {
        val bytes = Base64.getDecoder().decode(message)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, NONCE)) }
        read(cipher.doFinal(bytes, NONCE, bytes.size - NONCE).decodeToString())
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        private const val PREFIX = "solaire-"
        private const val NONCE = 12
        private val random = SecureRandom()
        private val pattern = Regex("$PREFIX([A-Za-z0-9_-]{32})(?![A-Za-z0-9_-])")

        fun create(): ShareCode = parse(PREFIX + Base64.getUrlEncoder().encodeToString(ByteArray(24).also(random::nextBytes)))!!

        /** Retrouve le code même au milieu du message dans lequel il a été envoyé. */
        fun parse(text: String): ShareCode? =
            pattern.find(text)?.let { ShareCode(it.value, Base64.getUrlDecoder().decode(it.groupValues[1])) }

        fun write(h: SharedHome): String {
            fun w(v: Double?) = v?.let { JsonPrimitive(it.roundToLong()) } ?: JsonNull
            return JsonObject(
                mapOf(
                    "v" to JsonPrimitive(1), "n" to JsonPrimitive(h.name), "t" to JsonPrimitive(h.sentMs),
                    "g" to w(h.gridW), "s" to w(h.solarW), "b" to w(h.storageW),
                ),
            ).toString()
        }

        fun read(text: String): SharedHome? {
            val o = json.parseToJsonElement(text) as? JsonObject ?: return null
            if (o.long("v") != 1L) return null
            return SharedHome(o.str("n").orEmpty().take(40), o.long("t") ?: return null, o.num("g"), o.num("s"), o.num("b"))
        }
    }
}

/** Dépôt et lecture des relevés chiffrés sur un serveur ntfy, qui les garde 12 heures. */
class ShareClient(private val server: () -> String, private val http: OkHttpClient = ShellyClient.defaultClient) {

    suspend fun send(code: ShareCode, home: SharedHome) {
        call(Request.Builder().url(server().toHttpUrl().newBuilder().addPathSegment(code.topic).build()).header("Firebase", "no").post(code.encrypt(home).toRequestBody()).build())
    }

    /** Dernier relevé déposé depuis [sinceSec], ou null s'il n'y en a pas. */
    suspend fun receive(code: ShareCode, sinceSec: Long?): SharedHome? {
        val url = server().toHttpUrl().newBuilder().addPathSegment(code.topic).addPathSegment("json")
            .addQueryParameter("poll", "1").addQueryParameter("since", sinceSec?.toString() ?: "all").build()
        return call(Request.Builder().url(url).build()).lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
            val event = runCatching { json.parseToJsonElement(line) }.getOrNull()
            event?.takeIf { it.str("event") == "message" }?.str("message")?.let(code::decrypt)
        }.maxByOrNull { it.sentMs }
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
