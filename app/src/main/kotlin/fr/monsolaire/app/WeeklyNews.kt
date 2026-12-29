package fr.monsolaire.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import fr.monsolaire.app.ui.energy
import fr.monsolaire.app.ui.euros
import fr.monsolaire.app.ui.flat
import fr.monsolaire.app.ui.percent
import fr.monsolaire.app.ui.totals
import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.Tariff
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

data class News(val title: String, val text: String)

/** Bilan des économies, notifié le dimanche à midi pour les sept derniers jours complets. */
class WeeklyNews(private val context: Context, private val settings: SettingsStore, private val repository: EnergyRepository) {
    private val prefs = context.getSharedPreferences("news", Context.MODE_PRIVATE)
    private val manager = NotificationManagerCompat.from(context)

    val allowed get() = manager.areNotificationsEnabled()

    /** À appeler aussi souvent que voulu : une seule notification par dimanche. */
    suspend fun showIfDue(now: ZonedDateTime = ZonedDateTime.now()) {
        val s = settings.settings.value
        val sunday = dueSunday(now)?.toString() ?: return
        if (!s.weeklyNews || s.demo || !allowed || prefs.getString("last", null) == sunday) return
        val news = compose(now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)), demo = false) ?: return
        prefs.edit { putString("last", sunday) }
        show(news)
    }

    /** Essai demandé par la personne, sur les sept jours qui précèdent aujourd'hui. */
    suspend fun preview() = show(
        compose(LocalDate.now(), settings.settings.value.demo)
            ?: News("Pas encore de bilan", "Les économies s'afficheront après quelques jours de relevés."),
    )

    private suspend fun compose(end: LocalDate, demo: Boolean) =
        describe((7L downTo 1L).map { repository.day(end.minusDays(it), demo) }, settings.settings.value.tariff)

    private fun show(news: News) {
        if (!allowed) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Bilan de la semaine", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_home)
            .setContentTitle(news.title).setContentText(news.text).setStyle(NotificationCompat.BigTextStyle().bigText(news.text))
            .setContentIntent(open).setAutoCancel(true).build()
        try {
            manager.notify(1, notification)
        } catch (_: SecurityException) {
            // Autorisation retirée entre-temps.
        }
    }

    companion object {
        private const val CHANNEL = "week"
        private val noon = LocalTime.NOON

        fun nextSunday(now: ZonedDateTime): ZonedDateTime {
            val sunday = now.toLocalDate().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).atTime(noon).atZone(now.zone)
            return if (sunday > now) sunday else sunday.plusWeeks(1)
        }

        /** Dimanche à annoncer, ou null. Un téléphone éteint à midi rattrape jusqu'au lundi midi. */
        fun dueSunday(now: ZonedDateTime): LocalDate? = nextSunday(now).minusWeeks(1).takeIf { now < it.plusDays(1) }?.toLocalDate()

        fun describe(days: List<DayEnergy>, tariff: Tariff): News? {
            val t = totals(days, tariff)
            val savings = t.savings ?: return null
            val format = DateTimeFormatter.ofPattern("d MMM", Locale.FRANCE)
            val measured = days.count { it.selfUsedWh != null }
            val text = buildString {
                append("Du ${days.first().date.format(format)} au ${days.last().date.format(format)} : ")
                append("${energy(t.production).flat()} produits, dont ${energy(t.selfUsed).flat()} utilisés sur place.")
                if (t.imported != null) append(" Acheté au réseau : ${energy(t.imported).flat()}, soit ${euros(t.bought).flat()}.")
                if (t.autonomy != null) append(" Autonomie : ${percent(t.autonomy).flat()}.")
                if (measured < days.size) append(" $measured jours mesurés sur ${days.size}.")
            }
            return News("${euros(savings).flat()} économisés cette semaine", text)
        }
    }
}

/** Réveil du dimanche midi. Android peut le décaler un peu pour économiser la batterie. */
class NewsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        (applicationContext as SolarApp).news.showIfDue()
        return Result.success()
    }
}
