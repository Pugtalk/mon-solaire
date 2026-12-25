package fr.monsolaire.app

import android.content.Context
import androidx.core.content.edit
import fr.monsolaire.core.DeviceException
import fr.monsolaire.core.ShareClient
import fr.monsolaire.core.ShareCode
import fr.monsolaire.core.SharedHome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Dernier relevé reçu de l'autre maison, et dernier envoi de celle-ci. */
data class FamilyState(val home: SharedHome? = null, val error: String? = null, val sentMs: Long = 0, val sendError: String? = null)

/** Échange de relevés chiffrés entre deux maisons, chacune avec son propre code. */
class Family(context: Context, private val settings: SettingsStore, private val client: ShareClient) {
    private val prefs = context.getSharedPreferences("family", Context.MODE_PRIVATE)
    private val sending = Mutex()
    private val receiving = Mutex()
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
                client.send(code, SharedHome(s.shareName.ifBlank { "L'autre maison" }, nowMs, b.gridW, b.solarW, b.storageW))
            }
            prefs.edit { putLong("sentMs", nowMs) }
            flow.update { it.copy(sentMs = nowMs, sendError = null) }
        } catch (e: DeviceException) {
            // Nouvel essai au prochain relevé.
            flow.update { it.copy(sendError = e.message) }
        } finally {
            sending.unlock()
        }
    }

    suspend fun receive() = receiving.withLock {
        val code = settings.settings.value.familyCode?.let(ShareCode::parse) ?: return@withLock
        // Un autre code désigne une autre maison.
        if (prefs.getString("from", null) != code.topic) {
            forget()
            prefs.edit { putString("from", code.topic) }
        }
        val old = flow.value.home
        try {
            val new = withContext(Dispatchers.IO) { client.receive(code, old?.let { it.sentMs / 1000 }) }?.takeIf { it.sentMs > (old?.sentMs ?: 0) }
            if (new != null) prefs.edit { putString("latest", ShareCode.write(new)) }
            flow.update { it.copy(home = new ?: old, error = null) }
        } catch (e: DeviceException) {
            flow.update { it.copy(error = e.message) }
        }
    }

    suspend fun stopFollowing() = receiving.withLock { forget() }

    private fun forget() {
        prefs.edit { remove("latest"); remove("from") }
        flow.update { it.copy(home = null, error = null) }
    }

    private companion object {
        const val SEND_EVERY_MS = 5 * 60_000L
    }
}
