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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Dernier relevé reçu de l'autre maison. */
data class FamilyState(val home: SharedHome? = null, val error: String? = null)

/** Échange de relevés chiffrés entre deux maisons, chacune avec son propre code. */
class Family(context: Context, private val settings: SettingsStore, private val client: ShareClient) {
    private val prefs = context.getSharedPreferences("family", Context.MODE_PRIVATE)
    private val sending = Mutex()
    private val receiving = Mutex()
    private val flow = MutableStateFlow(FamilyState(prefs.getString("latest", null)?.let(ShareCode::read)))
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
        } catch (_: DeviceException) {
            // Nouvel essai au prochain relevé.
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
        flow.value = try {
            val new = withContext(Dispatchers.IO) { client.receive(code, old?.let { it.sentMs / 1000 }) }?.takeIf { it.sentMs > (old?.sentMs ?: 0) }
            if (new != null) prefs.edit { putString("latest", ShareCode.write(new)) }
            FamilyState(new ?: old)
        } catch (e: DeviceException) {
            FamilyState(old, e.message)
        }
    }

    suspend fun stopFollowing() = receiving.withLock { forget() }

    private fun forget() {
        prefs.edit { remove("latest"); remove("from") }
        flow.value = FamilyState()
    }

    private companion object {
        const val SEND_EVERY_MS = 5 * 60_000L
    }
}
