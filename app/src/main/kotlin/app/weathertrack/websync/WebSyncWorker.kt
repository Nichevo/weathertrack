package app.weathertrack.websync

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
import app.weathertrack.WeatherApp
import java.util.concurrent.TimeUnit

/** Once a day on Wi-Fi: now.json, every changed data file, the summaries, the manifest and latest.db.gz. */
class WebSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as WeatherApp).container
        if (!c.settings.current.webSync || !c.backup.status().connected) return Result.success()
        runCatching { c.webSync.pushNow({ NowSnapshot.build(c) }, force = true) }
        val r = c.webSync.syncData()
        // A first sync can be bigger than one run allows; it picks up where it stopped.
        if (r.getOrNull()?.second == false) continueSoon(applicationContext)
        return if (r.isSuccess || runAttemptCount >= 3) Result.success() else Result.retry()
    }

    companion object {
        private const val NAME = "web-sync"
        private const val MORE = "web-sync-more"

        private fun constraints() = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build()

        fun schedule(context: Context, on: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!on) { wm.cancelUniqueWork(NAME); wm.cancelUniqueWork(MORE); return }
            val req = PeriodicWorkRequestBuilder<WebSyncWorker>(24, TimeUnit.HOURS).setConstraints(constraints()).build()
            wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun continueSoon(context: Context) {
            val req = OneTimeWorkRequestBuilder<WebSyncWorker>().setConstraints(constraints())
                .setInitialDelay(1, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniqueWork(MORE, ExistingWorkPolicy.REPLACE, req)
        }
    }
}
