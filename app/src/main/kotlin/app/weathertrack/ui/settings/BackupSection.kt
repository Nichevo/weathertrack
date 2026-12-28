package app.weathertrack.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import app.weathertrack.backup.BackupFile
import app.weathertrack.backup.Restore
import app.weathertrack.ui.ConfirmDialog
import app.weathertrack.ui.Format
import kotlinx.coroutines.launch

/**
 * Dropbox backup with the user's own Dropbox app: paste its app key, approve in the browser,
 * paste the code Dropbox shows. Nothing about the account is kept in the app's code.
 */
@Composable
fun BackupSection(weekly: Boolean, onWeekly: (Boolean) -> Unit, onConnectionChange: () -> Unit = {}) {
    val context = LocalContext.current
    val backup = (context.applicationContext as WeatherApp).container.backup
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(backup.status()) }
    var key by remember { mutableStateOf(status.appKey) }
    var code by remember { mutableStateOf("") }
    // Kept with the sign-in, so the code box is still here if Android closed the app while the browser was open.
    var waitingForCode by remember { mutableStateOf(status.waitingForCode) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var choices by remember { mutableStateOf<List<BackupFile>?>(null) }
    var undoing by remember { mutableStateOf(false) }
    val restored = remember { Restore.note(context) }

    choices?.let { files ->
        RestoreDialog(files, onDismiss = { choices = null }) { file ->
            choices = null
            busy = true
            message = "Downloading ${file.name} and checking it…"
            scope.launch {
                val r = backup.stageRestore(file)
                if (r.isSuccess) {
                    message = "Checked. Closing the app to put it in place…"
                    Restore.restart(context)
                } else {
                    busy = false
                    message = "Not restored, nothing has changed: ${r.exceptionOrNull()?.message}"
                }
            }
        }
    }
    if (undoing) {
        ConfirmDialog(
            "Undo the restore?",
            "This puts back what was on this phone before the restore. The app closes and opens again.",
            confirm = "Put it back", onDismiss = { undoing = false },
            onConfirm = { if (Restore.stageUndo(context)) Restore.restart(context) else message = "That copy is no longer kept." },
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!status.connected) {
            if (status.signInEnded) {
                Text(
                    "Dropbox has ended this phone's sign-in, so backups and Sync to web have stopped. " +
                        "Tap Connect Dropbox to sign in again; your settings and what's already in Dropbox are kept.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                "Make a Dropbox app at dropbox.com/developers/apps: Scoped access, App folder, then tick " +
                    "files.content.write and files.content.read under Permissions. Paste its App key here.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Dropbox app key") }, singleLine = true)
            Button(enabled = key.length >= 8, onClick = {
                val url = backup.authUrl(key)
                waitingForCode = true
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    .onFailure { message = "Couldn't open the browser" }
            }) { Text("Connect Dropbox") }
            if (waitingForCode) {
                OutlinedTextField(code, { code = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Code from Dropbox") }, singleLine = true)
                Button(enabled = code.isNotEmpty() && !busy, onClick = {
                    busy = true
                    scope.launch {
                        val r = backup.finish(code)
                        busy = false
                        message = r.fold({ "Connected" }, { "Didn't connect: ${it.message}" })
                        if (r.isSuccess) { waitingForCode = false; code = "" }
                        status = backup.status()
                        if (r.isSuccess) onConnectionChange()
                    }
                }) { Text("Finish connecting") }
            }
        } else {
            Text("Connected. Backups go to Apps › your app's folder in Dropbox; the newest 8 are kept.",
                style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Back up every week (on Wi-Fi)", Modifier.weight(1f))
                Switch(checked = weekly, onCheckedChange = onWeekly)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    busy = true
                    message = "Backing up…"
                    scope.launch {
                        val r = backup.backupNow()
                        busy = false
                        message = r.getOrElse { "Backup failed: ${it.message}" }
                        if (!backup.status().connected) onConnectionChange()
                        status = backup.status()
                    }
                }) { Text("Back up now") }
                OutlinedButton(onClick = { backup.disconnect(); status = backup.status(); onWeekly(false); onConnectionChange() }) { Text("Disconnect") }
            }
            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                busy = true
                message = "Downloading the newest backup to check it…"
                scope.launch {
                    val r = backup.testLatest()
                    busy = false
                    message = r.getOrElse { "Restore test failed: ${it.message}" }
                }
            }) { Text("Test the newest backup restores") }
            Text("Downloads the newest backup, opens it and checks it's complete. Nothing on the phone changes. " +
                "Every backup is also checked before it's uploaded.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                busy = true
                message = "Looking for backups in Dropbox…"
                scope.launch {
                    val r = backup.listBackups()
                    busy = false
                    val files = r.getOrNull()
                    message = when {
                        files == null -> "Couldn't list the backups: ${r.exceptionOrNull()?.message}"
                        files.isEmpty() -> "No backups in Dropbox yet"
                        else -> null
                    }
                    choices = files?.takeIf { it.isNotEmpty() }
                    if (!backup.status().connected) { status = backup.status(); onConnectionChange() }
                }
            }) { Text("Restore from a backup…") }
            Text("Replaces what's on this phone with a backup, for a new phone or after something went wrong. " +
                "It asks first, and what was here is kept for ${Restore.UNDO_DAYS} days.", style = MaterialTheme.typography.bodySmall)
            backup.lastTest()?.let { Text("Last test: $it", style = MaterialTheme.typography.bodySmall) }
            if (status.lastAtMs > 0) Text("Last backup ${Format.ago(status.lastAtMs)}", style = MaterialTheme.typography.bodySmall)
            status.lastResult?.takeIf { it.startsWith("Failed") }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        restored?.let { r ->
            if (r.ok) {
                Text(
                    if (r.what == Restore.BEFORE) "Put back ${r.what}, ${Format.ago(r.atMs)}." else "Restored ${r.what} ${Format.ago(r.atMs)}.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (r.canUndo) {
                    val left = ((r.undoUntilMs - System.currentTimeMillis()) / 86_400_000L + 1).coerceIn(1, Restore.UNDO_DAYS)
                    TextButton(enabled = !busy, onClick = { undoing = true }) {
                        Text(if (r.what == Restore.BEFORE) "Go back to the backup ($left days left)" else "Undo the restore ($left days left)")
                    }
                }
            } else {
                Text("The restore of ${r.what} ${Format.ago(r.atMs)} didn't work. ${r.message}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** Pick a backup, then one more tap to replace what is on the phone. */
@Composable
private fun RestoreDialog(files: List<BackupFile>, onDismiss: () -> Unit, onRestore: (BackupFile) -> Unit) {
    var picked by remember { mutableStateOf<BackupFile?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore from a backup") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                files.forEach { f ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = picked == f, onClick = { picked = f }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = picked == f, onClick = { picked = f })
                        Column {
                            Text(if (f.modifiedMs > 0) Format.ago(f.modifiedMs).replaceFirstChar { it.uppercase() } else f.name)
                            Text(
                                (if (f.daily) "Daily copy from Sync to web" else f.name) + ", ${Format.bytes(f.bytes)}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Text(
                    "Everything recorded on this phone is replaced by what the backup holds. Weather recorded since the backup " +
                        "is lost, apart from what the app can fetch again. Settings and the Dropbox connection stay as they are. " +
                        "The app closes and opens again; open it yourself if it doesn't come back.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = picked != null, onClick = { picked?.let(onRestore) }) {
                Text("Replace this phone's data", color = if (picked != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
