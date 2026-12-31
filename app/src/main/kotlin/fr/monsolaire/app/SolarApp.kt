package fr.monsolaire.app

import android.app.Application
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import fr.monsolaire.core.ShareClient
import java.io.File
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

open class SolarApp : Application() {
    val settings by lazy { SettingsStore(this) }
    val repository by lazy { EnergyRepository(HistoryStore(this), settings) }

    val background by lazy { BackgroundLog(this) }
    val news by lazy { WeeklyNews(this, settings, repository) }
    val family by lazy { Family(this, settings, repository, FamilyStore(this), ShareClient({ shareServer })) }
    protected open val shareServer get() = "https://ntfy.sh"

    val updater by lazy { Updater(File(cacheDir, "updates"), BuildConfig.VERSION_NAME, { updateUrl }) }
    protected open val updateUrl get() = Updater.latestUrl(BuildConfig.UPDATE_REPO)

    override fun onCreate() {
        super.onCreate()
        scheduleRecording()
    }

    protected open fun scheduleRecording() {
        val work = PeriodicWorkRequestBuilder<RecordWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("record", ExistingPeriodicWorkPolicy.KEEP, work)
        scheduleNews(this)
    }
}

/** Programme le prochain dimanche midi, s'il ne l'est pas déjà. */
private fun scheduleNews(context: Context) {
    val now = ZonedDateTime.now()
    val work = OneTimeWorkRequestBuilder<NewsWorker>()
        .setInitialDelay(Duration.between(now, WeeklyNews.nextSunday(now)).toMillis(), TimeUnit.MILLISECONDS).build()
    WorkManager.getInstance(context).enqueueUniqueWork("news", ExistingWorkPolicy.KEEP, work)
}

/** Relevé en arrière-plan, environ toutes les 15 minutes quand le téléphone est connecté. */
class RecordWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SolarApp
        val live = app.repository.recordOnce()
        if (app.settings.settings.value.configured) app.background.add(live?.toSample(app.settings.settings.value.plugRole) != null)
        app.repository.syncGrid()
        app.family.send(live)
        // Rattrape un dimanche manqué, puis prépare le suivant.
        app.news.showIfDue()
        scheduleNews(app)
        return Result.success()
    }
}
