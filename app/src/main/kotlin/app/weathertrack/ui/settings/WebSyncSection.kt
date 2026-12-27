package app.weathertrack.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.weathertrack.WeatherApp
import app.weathertrack.ui.Format
import app.weathertrack.websync.NowSnapshot
import app.weathertrack.websync.WebSyncWorker
import kotlinx.coroutines.launch

/**
 * Sync to web: copies data into the Dropbox app folder (under /web) for the web page on a PC or iPad.
 * Needs Dropbox connected above. The page signs in to the same Dropbox app in the browser.
 */
@Composable
fun WebSyncSection(on: Boolean, onChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as WeatherApp).container
    val web = container.webSync
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(web.status()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val dropbox = container.backup.status()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            "Puts your forecasts, history and checks in Dropbox (Apps › your app › web) for the WeatherTrack web page " +
                "on a PC or iPad. Today's summary goes up after each refresh on Wi-Fi; the full data once a day.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!dropbox.connected) {
            Text(if (dropbox.signInEnded) "Paused: Dropbox has ended this phone's sign-in. Connect it again above." else "Connect Dropbox above first.",
                style = MaterialTheme.typography.bodySmall,
                color = if (dropbox.signInEnded) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Sync to web (on Wi-Fi)", Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = { v ->
                onChange(v)
                if (v) WebSyncWorker.continueSoon(context)
            })
        }
        if (on) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    busy = true
                    message = "Sending today's summary…"
                    scope.launch {
                        val n = web.pushNow({ NowSnapshot.build(container) }, force = true)
                        message = if (n.isFailure) "Couldn't send: ${n.exceptionOrNull()?.message}" else "Sending data files…"
                        val r = web.syncData(includeDb = false) { step -> message = "Sending $step…" }
                        if (r.getOrNull()?.second == false) WebSyncWorker.continueSoon(context)
                        busy = false
                        message = r.fold({ it.first }, { "Sync failed: ${it.message}" })
                        status = web.status()
                    }
                }) { Text("Sync now") }
            }
            if (status.lastNowAtMs > 0) Text("Today's summary sent ${Format.ago(status.lastNowAtMs)}", style = MaterialTheme.typography.bodySmall)
            if (status.lastDataAtMs > 0) {
                Text("Data files sent ${Format.ago(status.lastDataAtMs)}: ${status.files} files, " +
                    "${status.uploadedBytes / (1024 * 1024)} MB in Dropbox", style = MaterialTheme.typography.bodySmall)
            }
            status.lastResult?.let {
                Text(it, style = MaterialTheme.typography.bodySmall,
                    color = if (it.startsWith("Failed")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

/** What a PC is recording for this phone, if one ever has (see [app.weathertrack.pc.PcSync]). */
@Composable
fun PcNote() {
    val container = (LocalContext.current.applicationContext as WeatherApp).container
    val status = remember { container.pc.status() } ?: return
    var places by remember { mutableStateOf<List<String>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val selected = container.places.selected()?.id
        places = container.places.all().filter { it.id != selected && container.pc.covers(it) }.map { it.name }
    }
    val last = if (status.lastAt > 0) Format.ago(status.lastAt) else "never"
    Text(
        when {
            places.isNotEmpty() -> "Your PC records ${places.joinToString(", ")}, so this phone fetches ${if (places.size == 1) "it" else "them"} every 6 hours. Last known: $last."
            !status.active -> "Recording on your PC is off, so this phone fetches every place."
            else -> "Your PC last recorded $last, so this phone fetches every place itself."
        },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
