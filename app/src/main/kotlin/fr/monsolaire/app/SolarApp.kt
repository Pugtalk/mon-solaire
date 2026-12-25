package fr.monsolaire.app

import android.app.Application
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import fr.monsolaire.core.ShareClient
import java.io.File
import java.util.concurrent.TimeUnit

open class SolarApp : Application() {
    val settings by lazy { SettingsStore(this) }
    val repository by lazy { EnergyRepository(HistoryStore(this), settings) }

    val family by lazy { Family(this, settings, ShareClient({ shareServer })) }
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
    }
}

/** Relevé en arrière-plan, environ toutes les 15 minutes quand le téléphone est connecté. */
class RecordWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SolarApp
        val live = app.repository.recordOnce()
        app.repository.syncGrid()
        app.family.send(live)
        return Result.success()
    }
}
