package app.weathertrack.widget

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.weathertrack.WeatherApp

/**
 * Pulls a fresh forecast for the selected place when the 4x2 widget redraws from one older than
 * [STALE_MS]. Only that one place, so it is quick; the full hourly run still does everything else.
 * Storing the forecast redraws the widgets.
 */
class WidgetCatchUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as WeatherApp).container
        container.places.ensureDefaults()
        val place = container.places.selected() ?: return Result.success()
        val cached = container.weather.cachedForecast(place)
        if (cached != null && System.currentTimeMillis() - cached.fetchedAtMs < STALE_MS) return Result.success()
        return runCatching { container.weather.refreshForecast(place, trigger = "widget") }
            .fold({ Result.success() }, {
                Log.w("WidgetCatchUp", "Refresh failed", it)
                if (runAttemptCount < 2) Result.retry() else Result.success()
            })
    }

    companion object {
        /** Older than this, a widget redraw asks for a new forecast. */
        const val STALE_MS = 45 * 60_000L

        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<WidgetCatchUpWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("widget-catch-up", ExistingWorkPolicy.KEEP, req)
        }
    }
}
