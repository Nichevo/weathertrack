package app.weathertrack.ui.settings

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import app.weathertrack.ui.ConfirmDialog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.weathertrack.WeatherApp
import app.weathertrack.notify.Notifier
import app.weathertrack.settings.AppSettings
import app.weathertrack.work.AlertScheduler
import kotlinx.coroutines.launch
import app.weathertrack.core.tides.Linz
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: (() -> Unit)? = null, onOpenPlaces: () -> Unit = {}, onOpenAbout: (Int) -> Unit = {}, onOpenReport: () -> Unit = {},
) {
    val context = LocalContext.current
    val container = (context.applicationContext as WeatherApp).container
    val repo = container.settings
    val s by repo.settings.collectAsState()
    var permissionDenied by remember { mutableStateOf(false) }

    // Apply every change to background work and widgets.
    LaunchedEffect(s) {
        AlertScheduler.apply(context, s)
        container.updateWidgets()
    }

    var pending by remember { mutableStateOf<((AppSettings) -> AppSettings)?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionDenied = !granted
        if (granted) pending?.let { repo.update(it) }
        pending = null
    }

    /** Turning a notification on asks for permission first when needed. */
    fun enableNotification(on: Boolean, change: (AppSettings) -> AppSettings) {
        if (on && Build.VERSION.SDK_INT >= 33 && !Notifier.canNotify(context)) {
            pending = change
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            repo.update(change)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = { onBack?.let { b -> IconButton(onClick = b) { Icon(Icons.Filled.ArrowBack, "Back") } } },
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Section("This app")
            AboutSection(onOpenAbout)
            androidx.compose.material3.OutlinedButton(onClick = onOpenReport, modifier = Modifier.fillMaxWidth()) { Text("Report a problem") }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Places")
            androidx.compose.material3.OutlinedButton(onClick = onOpenPlaces, modifier = Modifier.fillMaxWidth()) { Text("Saved places and your location") }
            val savedPlaces by container.places.places.collectAsState(initial = emptyList())
            Note("Second clock on Today: shows the local time at one of your saved places.")
            val clockOptions = listOf<Pair<Long, String>>(-1L to "Off") + savedPlaces.map { it.id to it.name }
            val clockIdx = clockOptions.indexOfFirst { it.first == s.clockPlaceId }.coerceAtLeast(0)
            Stepper("Second clock", clockOptions[clockIdx].second,
                { repo.update { it.copy(clockPlaceId = clockOptions[(clockIdx - 1 + clockOptions.size) % clockOptions.size].first) } },
                { repo.update { it.copy(clockPlaceId = clockOptions[(clockIdx + 1) % clockOptions.size].first) } })
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("What to take")
            Note("Rain jacket and umbrella follow the rain levels, windbreaker the gusts, warm jacket the feels-like. " +
                "Each is a yes at these levels and a maybe a little below them. Hat and sunblock follow UV and your skin type (Outside).")
            Stepper("Rain chance", "${s.jacketRainChance}%", { repo.update { it.copy(jacketRainChance = (it.jacketRainChance - 5).coerceAtLeast(10)) } },
                { repo.update { it.copy(jacketRainChance = (it.jacketRainChance + 5).coerceAtMost(95)) } })
            Stepper("Rain amount", String.format(Locale.US, "%.1f mm", s.jacketRainMm),
                { repo.update { it.copy(jacketRainMm = (Math.round((it.jacketRainMm - 0.1) * 10) / 10.0).coerceAtLeast(0.1)) } },
                { repo.update { it.copy(jacketRainMm = Math.round((it.jacketRainMm + 0.1) * 10) / 10.0) } })
            Stepper("Gusts", "${s.jacketGustKmh} km/h", { repo.update { it.copy(jacketGustKmh = (it.jacketGustKmh - 5).coerceAtLeast(15)) } },
                { repo.update { it.copy(jacketGustKmh = (it.jacketGustKmh + 5).coerceAtMost(120)) } })
            Stepper("Feels like at or below", "${s.jacketFeelsLike}°", { repo.update { it.copy(jacketFeelsLike = it.jacketFeelsLike - 1) } },
                { repo.update { it.copy(jacketFeelsLike = it.jacketFeelsLike + 1) } })
            Toggle("Learn from my Chilly / Too warm taps", s.learnComfort) { on -> repo.update { it.copy(learnComfort = on) } }
            Note(comfortNote(s))
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Triggers")
            Stepper("Too hot: feels like at or above", "${s.hotFeelsLike}°", { repo.update { it.copy(hotFeelsLike = it.hotFeelsLike - 1) } },
                { repo.update { it.copy(hotFeelsLike = it.hotFeelsLike + 1) } })
            Stepper("Too cold: feels like at or below", "${s.coldFeelsLike}°", { repo.update { it.copy(coldFeelsLike = it.coldFeelsLike - 1) } },
                { repo.update { it.copy(coldFeelsLike = it.coldFeelsLike + 1) } })
            Stepper("Rain soon: within", "${s.rainSoonMinutes} min", { repo.update { it.copy(rainSoonMinutes = (it.rainSoonMinutes - 15).coerceAtLeast(15)) } },
                { repo.update { it.copy(rainSoonMinutes = (it.rainSoonMinutes + 15).coerceAtMost(120)) } })
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Walks")
            Note("Your two regular walks. Today shows how each looks; the widget shows the next one.")
            Stepper("Morning walk from", s.walk1Start.format(timeFmt), { repo.update { it.copy(walk1Start = it.walk1Start.minusMinutes(30)) } },
                { repo.update { it.copy(walk1Start = it.walk1Start.plusMinutes(30)) } })
            Stepper("Morning walk until", s.walk1End.format(timeFmt), { repo.update { it.copy(walk1End = it.walk1End.minusMinutes(30)) } },
                { repo.update { it.copy(walk1End = it.walk1End.plusMinutes(30)) } })
            Stepper("Evening walk from", s.walk2Start.format(timeFmt), { repo.update { it.copy(walk2Start = it.walk2Start.minusMinutes(30)) } },
                { repo.update { it.copy(walk2Start = it.walk2Start.plusMinutes(30)) } })
            Stepper("Evening walk until", s.walk2End.format(timeFmt), { repo.update { it.copy(walk2End = it.walk2End.minusMinutes(30)) } },
                { repo.update { it.copy(walk2End = it.walk2End.plusMinutes(30)) } })
            Stepper("Too hot for the dog: feels like", "${s.petHotFeelsLike}°", { repo.update { it.copy(petHotFeelsLike = it.petHotFeelsLike - 1) } },
                { repo.update { it.copy(petHotFeelsLike = it.petHotFeelsLike + 1) } })
            Toggle("Walk heads-up notification", s.notifyWalks) { on -> enableNotification(on) { it.copy(notifyWalks = on) } }
            Stepper("Heads-up before the walk", "${s.walkLeadMinutes} min", { repo.update { it.copy(walkLeadMinutes = (it.walkLeadMinutes - 15).coerceAtLeast(15)) } },
                { repo.update { it.copy(walkLeadMinutes = (it.walkLeadMinutes + 15).coerceAtMost(120)) } })
            Toggle("Only when the walk isn't good", s.walkNotifyOnlyIfNotGood) { on -> repo.update { it.copy(walkNotifyOnlyIfNotGood = on) } }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Home heating and cooling")
            Note("Days with a mean temperature below the heating base count as heating degree days; above the cooling base, as cooling degree days.")
            Stepper("Heating base", "${s.heatingBase}°", { repo.update { it.copy(heatingBase = (it.heatingBase - 1).coerceAtLeast(10)) } },
                { repo.update { it.copy(heatingBase = (it.heatingBase + 1).coerceAtMost(it.coolingBase)) } })
            Stepper("Cooling base", "${s.coolingBase}°", { repo.update { it.copy(coolingBase = (it.coolingBase - 1).coerceAtLeast(it.heatingBase)) } },
                { repo.update { it.copy(coolingBase = (it.coolingBase + 1).coerceAtMost(30)) } })
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Notifications")
            Toggle("Weather on lock screen", s.lockGlance) { on -> enableNotification(on) { it.copy(lockGlance = on) } }
            Note("A quiet notification with now, what to take, rain and your next walk. It also has a Turn off button, " +
                "and you can add a \"Lock screen weather\" tile to the pull-down shade to switch it with one tap.")
            Note("For your selected place. Rain-soon checks run every 15 minutes while it is on.")
            Toggle("Rain soon", s.notifyRainSoon) { on -> enableNotification(on) { it.copy(notifyRainSoon = on) } }
            Toggle("Too hot", s.notifyHot) { on -> enableNotification(on) { it.copy(notifyHot = on) } }
            Toggle("Too cold", s.notifyCold) { on -> enableNotification(on) { it.copy(notifyCold = on) } }
            Toggle("Morning what to take", s.notifyMorning) { on -> enableNotification(on) { it.copy(notifyMorning = on) } }
            Stepper("Morning time", s.morningTime.format(timeFmt), { repo.update { it.copy(morningTime = it.morningTime.minusMinutes(15)) } },
                { repo.update { it.copy(morningTime = it.morningTime.plusMinutes(15)) } })
            Stepper("Quiet from", s.quietStart.format(timeFmt), { repo.update { it.copy(quietStart = it.quietStart.minusMinutes(30)) } },
                { repo.update { it.copy(quietStart = it.quietStart.plusMinutes(30)) } })
            Stepper("Quiet until", s.quietEnd.format(timeFmt), { repo.update { it.copy(quietEnd = it.quietEnd.minusMinutes(30)) } },
                { repo.update { it.copy(quietEnd = it.quietEnd.plusMinutes(30)) } })
            if (permissionDenied) {
                Text("Notifications are blocked. Allow them for WeatherTrack in Android settings.",
                    color = MaterialTheme.colorScheme.error)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Outside")
            val skinNames = listOf("very fair", "fair", "medium", "olive", "brown", "dark")
            Stepper("Skin type (UV burn time)", "${s.skinType} · ${skinNames[(s.skinType - 1).coerceIn(0, 5)]}",
                { repo.update { it.copy(skinType = (it.skinType - 1).coerceAtLeast(1)) } },
                { repo.update { it.copy(skinType = (it.skinType + 1).coerceAtMost(6)) } })
            Stepper("Umbrella: too windy from gusts of", "${s.umbrellaMaxGust} km/h",
                { repo.update { it.copy(umbrellaMaxGust = (it.umbrellaMaxGust - 5).coerceAtLeast(15)) } },
                { repo.update { it.copy(umbrellaMaxGust = (it.umbrellaMaxGust + 5).coerceAtMost(70)) } })
            val shelters = app.weathertrack.core.outdoor.Shelter.entries
            val shelter = app.weathertrack.core.outdoor.Shelter.of(s.gardenShelter)
            Stepper("Garden", shelter.label,
                { repo.update { it.copy(gardenShelter = shelters[(shelter.ordinal - 1).coerceAtLeast(0)].key) } },
                { repo.update { it.copy(gardenShelter = shelters[(shelter.ordinal + 1).coerceAtMost(shelters.size - 1)].key) } })
            Toggle("Cold night / frost alert (evening)", s.notifyColdNight) { on -> enableNotification(on) { it.copy(notifyColdNight = on) } }
            Stepper("Cold night: low at or below", "${s.coldNightTemp}°", { repo.update { it.copy(coldNightTemp = it.coldNightTemp - 1) } },
                { repo.update { it.copy(coldNightTemp = it.coldNightTemp + 1) } })
            val ports = listOf("") + Linz.PORTS.map { it.name }
            val portIdx = ports.indexOf(s.tidePort).coerceAtLeast(0)
            Stepper("Tide port (NZ)", if (s.tidePort.isEmpty()) "Nearest" else s.tidePort,
                { repo.update { it.copy(tidePort = ports[(portIdx - 1 + ports.size) % ports.size]) } },
                { repo.update { it.copy(tidePort = ports[(portIdx + 1) % ports.size]) } })
            Note("Official LINZ predictions from the nearest standard port within 40 km, or the port you pick for places within 150 km of it. Elsewhere tides come from a global model.")
            Toggle("MetService warnings (NZ)", s.notifyWarnings) { on -> enableNotification(on) { it.copy(notifyWarnings = on) } }
            Note("Red and orange warnings can come through quiet hours.")
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Backup to Dropbox")
            // Bumped when Dropbox is connected or disconnected, so Sync to web below shows the change straight away.
            var dropboxChange by remember { mutableStateOf(0) }
            BackupSection(s.backupWeekly, { on -> repo.update { it.copy(backupWeekly = on) } }, { dropboxChange++ })
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Sync to web")
            androidx.compose.runtime.key(dropboxChange) { WebSyncSection(s.webSync) { on -> repo.update { it.copy(webSync = on) } } }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))

            Section("Background refresh")
            Note("How often every saved place is pulled and stored.")
            PcNote()
            val options = listOf(30 to "30 min", 60 to "1 hour", 180 to "3 hours")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                options.forEachIndexed { i, (minutes, label) ->
                    SegmentedButton(
                        selected = s.refreshMinutes == minutes,
                        onClick = { repo.update { it.copy(refreshMinutes = minutes) } },
                        shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    ) { Text(label) }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Note("Reset keeps your Dropbox backup, Sync to web and learned comfort points as they are.")
            TextButtonReset {
                repo.update {
                    AppSettings(backupWeekly = it.backupWeekly, webSync = it.webSync, learnedChilly = it.learnedChilly, learnedWarm = it.learnedWarm)
                }
            }
        }
    }
}

/** Installed version, a newer build on GitHub if there is one, and links to What's new and Planned. */
/** What the comfort model has learned and whether it's in use. */
private fun comfortNote(s: app.weathertrack.settings.AppSettings): String {
    fun d(v: Double) = if (v % 1.0 == 0.0) "${v.toInt()}°" else String.format(Locale.US, "%.1f°", v)
    val learned = listOfNotNull(
        s.learnedChilly.takeIf { !it.isNaN() }?.let { "chilly at ${d(it)} feels-like" },
        s.learnedWarm.takeIf { !it.isNaN() }?.let { "too warm from ${d(it)}" },
    )
    if (learned.isEmpty()) return "Tap Chilly or Too warm on Today when you feel it. After ${app.weathertrack.core.comfort.Comfort.MIN_TAPS} taps of a kind " +
        "(from the last year) the app uses where you feel it in place of the settings above and the too-hot trigger."
    val what = "Your taps say: ${learned.joinToString(", ")}."
    return if (s.learnComfort) "$what Used for what to take, the too-hot alert and walk ratings in place of the numbers set here."
    else "$what Switched off, so the numbers set here are used."
}

@Composable
private fun AboutSection(onOpenAbout: (Int) -> Unit) {
    val context = LocalContext.current
    val updates = (context.applicationContext as WeatherApp).container.updates
    val current = remember { app.weathertrack.core.about.ReleaseNotes.current(updates.changelog(), updates.versionName) }
    var newer by remember { mutableStateOf<app.weathertrack.core.about.LatestRelease?>(null) }
    var checking by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(Unit) { newer = updates.newer(); checked = true }
    Text("Version ${updates.versionName}" + (current?.title?.substringAfter("· ", "")?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""),
        style = MaterialTheme.typography.bodyMedium)
    val n = newer
    if (n != null) {
        Text("Update available: ${n.name}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary)
        androidx.compose.material3.Button(onClick = { app.weathertrack.ui.about.openLink(context, n.apkUrl ?: n.pageUrl) },
            modifier = Modifier.fillMaxWidth()) { Text("Download the new version") }
        Note("Install it over this one; your stored data is kept.")
    } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (!checked || checking) "Checking for updates…" else "Up to date", Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.TextButton(onClick = {
                checking = true
                scope.launch { newer = updates.newer(force = true); checking = false; checked = true }
            }) { Text("Check now") }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.OutlinedButton(onClick = { onOpenAbout(0) }, modifier = Modifier.weight(1f)) { Text("What's new") }
        androidx.compose.material3.OutlinedButton(onClick = { onOpenAbout(1) }, modifier = Modifier.weight(1f)) { Text("Planned") }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        FilledTonalIconButton(onClick = onMinus) { Text("−", style = MaterialTheme.typography.titleLarge) }
        Text(value, Modifier.width(88.dp), textAlign = TextAlign.Center, fontWeight = FontWeight.Medium)
        FilledTonalIconButton(onClick = onPlus) { Icon(Icons.Filled.Add, "Increase $label") }
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun TextButtonReset(onReset: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    androidx.compose.material3.TextButton(onClick = { asking = true }) { Text("Reset to defaults") }
    if (asking) {
        ConfirmDialog(
            "Reset all settings?",
            "Every setting goes back to how it was when the app was installed: units, thresholds, walk times, alerts and the rest. " +
                "Your places, recorded weather, Dropbox backup, Sync to web and learned comfort points stay as they are.",
            confirm = "Reset settings", onConfirm = onReset, onDismiss = { asking = false },
        )
    }
}
