package app.weathertrack.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.weathertrack.core.health.HealthKind
import app.weathertrack.core.health.HealthProblem

/** Something that runs by itself has been stopped for days: the backup, Sync to web or the PC's recording. */
@Composable
fun HealthCard(problems: List<HealthProblem>, onOpenSettings: () -> Unit, onHide: (HealthKind) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        problems.forEach { p ->
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 2.dp)) {
                    Text(p.title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
                    Text(p.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { onHide(p.kind) }) { Text("Hide") }
                        TextButton(onClick = onOpenSettings) { Text("Open Settings") }
                    }
                }
            }
        }
    }
}
