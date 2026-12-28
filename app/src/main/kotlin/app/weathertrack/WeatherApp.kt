package app.weathertrack

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import androidx.glance.appwidget.updateAll
import app.weathertrack.backup.DropboxBackup
import app.weathertrack.backup.Restore
import app.weathertrack.health.Health
import app.weathertrack.data.UpdateChecker
import app.weathertrack.data.Diagnostics
import app.weathertrack.data.StorageMaintenance
import app.weathertrack.data.ClimateRepository
import app.weathertrack.data.ExtrasRepository
import app.weathertrack.data.ForecastCheckRepository
import app.weathertrack.data.HistoryRepository
import app.weathertrack.widget.DetailWidget
import app.weathertrack.widget.RainWidgetFrames
import app.weathertrack.widget.RainWidgetWorker
import app.weathertrack.map.RainMapRepository
import app.weathertrack.map.TimeZoneMap
import app.weathertrack.map.RadarSpotChecker
import app.weathertrack.map.TileStore
import app.weathertrack.data.PlaceRepository
import app.weathertrack.data.SourceRepository
import app.weathertrack.data.WeatherRepository
import app.weathertrack.data.net.ArchiveClient
import app.weathertrack.data.net.HttpFetcher
import app.weathertrack.export.DataExporter
import app.weathertrack.notify.LockGlance
import app.weathertrack.notify.Notifier
import app.weathertrack.pc.PcSync
import app.weathertrack.websync.NowSnapshot
import app.weathertrack.websync.WebSync
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.weathertrack.settings.SettingsRepository
import app.weathertrack.work.AlertScheduler

/** Simple manual dependency container. */
class AppContainer(app: Application) {
    /** A restore from a backup that is waiting is put in place first (see [Restore]). */
    val database = Restore.open(app)
    val http = HttpFetcher()
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** Redraws home-screen widgets from stored data. Called after each stored forecast. */
    val updateWidgets: suspend () -> Unit = {
        runCatching { DetailWidget().updateAll(app) }
            .onFailure { Log.w("WeatherApp", "Widget update failed", it) }
        // The rain map widget needs network to draw, so WorkManager does it (it throttles itself to every 10 minutes).
        runCatching { RainWidgetWorker.enqueue(app, force = false) }
            .onFailure { Log.w("WeatherApp", "Rain map widget update failed", it) }
        runCatching { LockGlance.update(app) }
            .onFailure { Log.w("WeatherApp", "Lock screen weather update failed", it) }
        runCatching { pushWebSoon() }
    }
    val weather = WeatherRepository(database, http, onForecastStored = updateWidgets)
    val places = PlaceRepository(app, database.placeDao())
    /** Shared so History and Home downloads queue up instead of tripping Open-Meteo's rate limit together. */
    val archive = ArchiveClient(http)
    val history = HistoryRepository(app, database, archive)
    val climate = ClimateRepository(app, database, archive)
    val forecastCheck = ForecastCheckRepository(app, database, archive)
    val exporter = DataExporter(app, database)
    val backup: DropboxBackup = DropboxBackup(
        app, exporter,
        onSignInEnded = {
            Notifier.show(app, 600, Notifier.CHANNEL_ALERTS, "Dropbox sign-in has ended",
                "Backups and Sync to web have stopped. Open Settings › Backup to Dropbox and connect again to restart them.")
        },
        onConnected = { forgetWebState() },
    )
    val tiles = TileStore(app)
    val rainMap = RainMapRepository(http, database.rawPullDao())
    val timeZones = TimeZoneMap(app)
    val extras = ExtrasRepository(http, database.rawPullDao())
    val sources = SourceRepository(http, database.rawPullDao(), database.sourceHourDao(), database.sourceDayDao())
    val radarSpot = RadarSpotChecker(rainMap, tiles)
    val settings = SettingsRepository(app)
    val updates = UpdateChecker(app, http)
    val storage = StorageMaintenance(app, database)
    val diagnostics = Diagnostics(app, database, storage)
    val webSync: WebSync = WebSync(app, database, backup, exporter)
    /** What the Windows app records for the places that aren't selected here. */
    val pc: PcSync = PcSync(app, database, backup, unmetered = { webSync.unmetered() })
    /** Notices when the backup, Sync to web or the PC's recording has been stopped for days. */
    val health = Health(app, backup, webSync, pc, settings)
    private fun forgetWebState() {
        webSync.forgetState()
        pc.forget()
    }
    private var webPushJob: kotlinx.coroutines.Job? = null

    init {
        // A restored database no longer matches what was sent to Dropbox or brought in from the PC.
        if (Restore.takeForgetWeb(app)) forgetWebState()
    }

    /**
     * Sends now.json for the web page a minute after the last stored forecast (a background refresh
     * stores one per place in quick succession), when Sync to web is on and the phone is on Wi-Fi.
     */
    fun pushWebSoon() {
        if (!settings.current.webSync || !backup.status().connected || !webSync.unmetered()) return
        webPushJob?.cancel()
        webPushJob = appScope.launch {
            kotlinx.coroutines.delay(60_000)
            webSync.pushNow({ NowSnapshot.build(this@AppContainer) }, minGapMs = 0)
                .onFailure { Log.w("WeatherApp", "Web now.json failed", it) }
        }
    }
}

class WeatherApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        Diagnostics.installCrashLog(this)
        container = AppContainer(this)
        Notifier.createChannels(this)
        LockGlance.createChannel(this)
        // Show or clear the lock screen weather whenever its switch changes (Settings, tile or its own button).
        container.appScope.launch {
            container.settings.settings.map { it.lockGlance }.distinctUntilChanged().collect {
                runCatching { LockGlance.update(this@WeatherApp) }
                LockGlance.refreshTile(this@WeatherApp)
            }
        }
        AlertScheduler.apply(this, container.settings.current)
    }
}
