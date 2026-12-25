package fr.monsolaire.app

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import fr.monsolaire.core.ShellyClient
import okhttp3.OkHttpClient
import okhttp3.Request

data class Release(val version: String, val url: String, val sha256: String?, val notes: String)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val percent: Int) : UpdateState
    data class Ready(val release: Release, val file: File) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Mises à jour depuis les publications GitHub du projet. Rien ne s'installe seul : Android demande
 * toujours confirmation, et refuse un fichier qui n'a pas la signature de l'application installée.
 */
class Updater(
    private val folder: File,
    private val current: String,
    private val latestUrl: () -> String,
    base: OkHttpClient = ShellyClient.defaultClient,
) {
    private val http = base.newBuilder().callTimeout(10, TimeUnit.MINUTES).readTimeout(30, TimeUnit.SECONDS).build()
    private val flow = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = flow

    /** [quiet] : vérification automatique, sans message si elle échoue. */
    suspend fun check(quiet: Boolean = false) {
        if (flow.value is UpdateState.Downloading || flow.value is UpdateState.Checking) return
        flow.value = UpdateState.Checking
        flow.value = guarded(quiet) {
            http.newCall(Request.Builder().url(latestUrl()).header("Accept", "application/vnd.github+json").build()).execute().use { r ->
                if (r.code == 404) return@guarded if (quiet) UpdateState.Idle else UpdateState.Failed("Aucune version publiée pour l'instant")
                if (!r.isSuccessful) throw IOException("GitHub répond ${r.code}")
                val release = parse(r.body!!.string())
                if (release != null && isNewer(release.version, current)) UpdateState.Available(release) else UpdateState.UpToDate
            }
        }
    }

    suspend fun download(release: Release) {
        if (flow.value is UpdateState.Downloading) return
        flow.value = UpdateState.Downloading(release, 0)
        flow.value = guarded(quiet = false) {
            folder.deleteRecursively()
            folder.mkdirs()
            val file = File(folder, "mon-solaire-${release.version}.apk")
            val digest = MessageDigest.getInstance("SHA-256")
            http.newCall(Request.Builder().url(release.url).build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("GitHub répond ${r.code}")
                val body = r.body!!
                val total = body.contentLength()
                var done = 0L
                file.outputStream().use { out ->
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        coroutineContext.ensureActive()
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        if (total > 0) flow.value = UpdateState.Downloading(release, (done * 100 / total).toInt())
                    }
                }
            }
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (release.sha256 != null && release.sha256 != actual) {
                file.delete()
                return@guarded UpdateState.Failed("Fichier reçu incomplet ou modifié. Réessaie.")
            }
            UpdateState.Ready(release, file)
        }
    }

    private suspend fun guarded(quiet: Boolean, work: suspend kotlinx.coroutines.CoroutineScope.() -> UpdateState): UpdateState = try {
        withContext(Dispatchers.IO, work)
    } catch (e: CancellationException) {
        flow.value = UpdateState.Idle
        throw e
    } catch (e: Exception) {
        // Réponse illisible, réseau coupé ou stockage plein : l'application continue sans mise à jour.
        if (quiet) UpdateState.Idle else UpdateState.Failed("Mise à jour impossible pour le moment. Vérifie la connexion Internet.")
    }

    companion object {
        fun latestUrl(repo: String) = "https://api.github.com/repos/$repo/releases/latest"

        internal fun parse(body: String): Release? {
            val root = Json.parseToJsonElement(body).jsonObject
            fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull
            val apk = (root["assets"] as? JsonArray).orEmpty().map { it.jsonObject }
                .firstOrNull { it.text("name")?.endsWith(".apk") == true } ?: return null
            return Release(
                version = root.text("tag_name")?.removePrefix("v") ?: return null,
                url = apk.text("browser_download_url") ?: return null,
                sha256 = apk.text("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
                notes = root.text("body").orEmpty().trim(),
            )
        }

        internal fun isNewer(candidate: String, current: String): Boolean {
            fun parts(v: String): List<Int>? = v.split('.').map { it.toIntOrNull() ?: return null }
            val a = parts(candidate) ?: return false
            val b = parts(current) ?: return false
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = (a.getOrNull(i) ?: 0) - (b.getOrNull(i) ?: 0)
                if (d != 0) return d > 0
            }
            return false
        }

        fun install(context: Context, file: File) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
            context.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
