package fr.monsolaire.app

import android.content.Context
import androidx.core.content.edit

/** Relevé automatique : son heure, et si au moins un appareil a répondu. */
data class Wake(val timeMs: Long, val ok: Boolean)

/** Relevés automatiques des dernières 24 heures, pour voir si Android laisse travailler l'application. */
class BackgroundLog(context: Context) {
    private val prefs = context.getSharedPreferences("background", Context.MODE_PRIVATE)

    fun add(ok: Boolean, nowMs: Long = System.currentTimeMillis()) {
        val kept = (all() + Wake(nowMs, ok)).filter { nowMs - it.timeMs in 0 until DAY_MS }
        prefs.edit { putString("wakes", kept.joinToString(",") { "${it.timeMs}:${if (it.ok) 1 else 0}" }) }
    }

    /** Du plus ancien au plus récent. Le dernier reste visible même s'il a plus d'un jour. */
    fun all(): List<Wake> = prefs.getString("wakes", null).orEmpty().split(',').mapNotNull { text ->
        val (time, ok) = text.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
        time.toLongOrNull()?.let { Wake(it, ok == "1") }
    }

    companion object {
        const val DAY_MS = 86_400_000L
    }
}
