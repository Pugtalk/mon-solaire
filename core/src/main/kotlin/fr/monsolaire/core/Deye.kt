package fr.monsolaire.core

import java.io.IOException
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

data class DeyeConfig(val host: String, val user: String = "admin", val password: String = "admin")

data class DeyeReading(
    val powerW: Double,
    /** Production cumulée depuis la mise en service, en Wh. Le boîtier l'arrondit à 100 Wh. */
    val energyWh: Double?,
)

/**
 * Page d'état locale d'un micro-onduleur Deye (« status.html »).
 * L'onduleur ne la rafraîchit que toutes les 5 minutes environ, et s'éteint la nuit.
 */
class DeyeClient(private val config: DeyeConfig, private val http: OkHttpClient = ShellyClient.defaultClient) {
    private val url: HttpUrl? = ShellyClient.parseHost(config.host)?.newBuilder()?.addPathSegment("status.html")?.build()

    suspend fun read(): DeyeReading {
        val request = Request.Builder().url(url ?: throw BadAddressException())
            .header("Authorization", Credentials.basic(config.user, config.password, Charsets.UTF_8)).build()
        val (code, body) = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw UnreachableException(e)
        }
        if (code == 401) throw UnexpectedReplyException("Identifiant ou mot de passe de l'onduleur refusé")
        if (code !in 200..299) throw UnexpectedReplyException("Cet onduleur n'a pas de page de production locale (réponse $code)")
        return parse(body)
    }

    companion object {
        internal fun parse(page: String): DeyeReading {
            fun value(name: String) =
                Regex("$name\\s*=\\s*\"([^\"]*)\"").find(page)?.groupValues?.get(1)?.trim()
            val power = value("webdata_now_p")
                ?: throw UnexpectedReplyException("Cette adresse ne donne pas la production d'un onduleur Deye")
            return DeyeReading(
                powerW = power.toDoubleOrNull() ?: throw UnexpectedReplyException("L'onduleur ne donne pas encore sa production"),
                energyWh = value("webdata_total_e")?.toDoubleOrNull()?.takeIf { it > 0 }?.times(1000),
            )
        }
    }
}
