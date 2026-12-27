package app.weathertrack.ui.home

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Which sections of Today are open. Remembered on the phone, so Today looks the way you left it. */
class TodayFolds(context: Context) {
    private val prefs = context.getSharedPreferences("today_folds", Context.MODE_PRIVATE)
    private var open by mutableStateOf(prefs.getStringSet("open", null)?.toSet() ?: DEFAULT_OPEN)

    fun isOpen(id: String) = id in open

    fun toggle(id: String) {
        open = if (id in open) open - id else open + id
        prefs.edit().putStringSet("open", open).apply()
    }

    companion object {
        val DEFAULT_OPEN = setOf("chart", "take", "report")
    }
}

@Composable
fun rememberTodayFolds(): TodayFolds {
    val context = LocalContext.current.applicationContext
    return remember { TodayFolds(context) }
}

/** Folds the section a card is in; null when the card isn't in one. */
val LocalFold = compositionLocalOf<(() -> Unit)?> { null }

/** A card's title. Inside a [Fold] it also has the arrow that folds the card away. */
@Composable
fun CardTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    val fold = LocalFold.current
    Row(
        modifier.fillMaxWidth().then(if (fold != null) Modifier.clickable(onClickLabel = "Fold $text", onClick = fold) else Modifier),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        trailing()
        if (fold != null) Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A section of Today: one line with a live preview when folded, [content] when open. */
@Composable
fun Fold(folds: TodayFolds, id: String, title: String, preview: String, content: @Composable () -> Unit) {
    if (folds.isOpen(id)) {
        CompositionLocalProvider(LocalFold provides { folds.toggle(id) }) { content() }
    } else {
        Card(onClick = { folds.toggle(id) }, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(preview, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Open", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
