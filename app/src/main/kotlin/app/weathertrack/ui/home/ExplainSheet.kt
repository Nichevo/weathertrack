package app.weathertrack.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.weathertrack.core.comfort.Moisture
import app.weathertrack.core.learn.Explain
import app.weathertrack.core.learn.HistoryCompare
import app.weathertrack.core.learn.Measure
import app.weathertrack.core.learn.You
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.today.DayGraph
import app.weathertrack.core.walk.WalkForecast
import app.weathertrack.ui.Format
import java.time.ZoneId

/** Opens a value's explainer from anywhere on Today. */
val LocalExplain = compositionLocalOf<(Measure) -> Unit> { {} }

/** How today compares with the stored history, for the measures that have one. [what] is e.g. "Today's high of 23°". */
data class HistoryNote(val what: String, val value: Double, val compare: HistoryCompare)

/** What a value means, where it sits on its scale, what it means for you, and how it compares with your history. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExplainSheet(
    first: Measure, f: Forecast, walks: List<WalkForecast>, you: You, history: Map<Measure, HistoryNote>, zone: ZoneId, onClose: () -> Unit,
) {
    var measure by remember(first) { mutableStateOf(first) }
    var full by remember(first) { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val now = System.currentTimeMillis() / 1000
            if (full) FullScale(measure, f, now, onPick = { measure = it }, onBack = { full = false })
            else {
                Explainer(measure, f, walks, you, history[measure], now, zone)
                FilledTonalButton(onClick = { full = true }, modifier = Modifier.fillMaxWidth()) { Text("See the full scale") }
            }
        }
    }
}

@Composable
private fun Explainer(m: Measure, f: Forecast, walks: List<WalkForecast>, you: You, history: HistoryNote?, now: Long, zone: ZoneId) {
    val v = valueNow(m, f, now)
    Column {
        Text("${m.title} · now", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (v != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(m.format(v), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
            Box(Modifier.size(12.dp).clip(CircleShape).background(Color(m.band(v).colour)))
            Text(m.band(v).name, style = MaterialTheme.typography.titleMedium)
        }
    }
    Text(m.what, style = MaterialTheme.typography.bodyLarge)
    if (v != null) ScaleBar(m, v)
    val lines = remember(m, f, walks, you, now / 600) { Explain.forYou(m, f.hourly, walks, you, now, zone) { Format.time(it, zone) } }
    if (lines.isNotEmpty()) Panel("For you") {
        lines.forEach { l ->
            Column {
                Text(l.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(l.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    history?.let { h ->
        Panel("At this place") {
            Text("${h.what}: ${h.compare.text.replaceFirstChar(Char::lowercase)}", style = MaterialTheme.typography.bodyMedium)
            Histogram(m, h)
            Text("From ${h.compare.days} days within 10 days of this date.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background, shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

/** The scale as equal coloured steps with a marker, and the value where each step starts. */
@Composable
private fun ScaleBar(m: Measure, v: Double) {
    val marker = MaterialTheme.colorScheme.onSurface
    val label = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val on = m.bandIndex(v)
    Canvas(Modifier.fillMaxWidth().height(40.dp)) {
        val n = m.bands.size
        val gap = 3.dp.toPx()
        val w = (size.width + gap) / n
        val top = 11.dp.toPx()
        val h = 12.dp.toPx()
        m.bands.forEachIndexed { i, b ->
            drawRoundRect(Color(b.colour).copy(alpha = if (i == on) 1f else 0.45f), Offset(i * w, top), Size(w - gap, h), CornerRadius(4.dp.toPx()))
        }
        val x = (m.position(v) * size.width).toFloat()
        val s = 6.dp.toPx()
        drawPath(Path().apply { moveTo(x - s, 1f); lineTo(x + s, 1f); lineTo(x, 1f + s * 1.2f); close() }, marker)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = label; textSize = 11.dp.toPx(); textAlign = android.graphics.Paint.Align.CENTER
        }
        for (i in 1 until n) {
            val from = m.bands[i].from
            val text = (if (from % 1.0 == 0.0) from.toInt().toString() else from.toString()) + if (m.unit == "°" || m.unit == "%") m.unit else ""
            drawContext.canvas.nativeCanvas.drawText(text, i * w - gap / 2, size.height - 3.dp.toPx(), paint)
        }
    }
}

/** How many of the compared days fell in each step, with today's picked out. */
@Composable
private fun Histogram(m: Measure, h: HistoryNote) {
    val other = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
    val mine = Color(0xFFE2560F)
    val label = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val c = h.compare
    Canvas(Modifier.fillMaxWidth().height(74.dp)) {
        val bottom = size.height - 16.dp.toPx()
        val w = size.width / c.bins.size
        val max = (c.bins.maxOrNull() ?: 1).coerceAtLeast(1)
        c.bins.forEachIndexed { i, n ->
            // Today's own step always shows, even if no past day fell there.
            val bar = maxOf(n.toFloat() / max * bottom, if (i == c.bin) 4.dp.toPx() else if (n > 0) 2.dp.toPx() else 0f)
            drawRoundRect(if (i == c.bin) mine else other, Offset(i * w + w * 0.1f, bottom - bar), Size(w * 0.8f, bar), CornerRadius(3.dp.toPx()))
        }
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = label; textSize = 11.dp.toPx() }
        val y = size.height - 2.dp.toPx()
        val x = (c.bin + 0.5f) * w
        val canvas = drawContext.canvas.nativeCanvas
        // The ends are left out where today's label would sit on them.
        if (x > 60.dp.toPx()) { paint.textAlign = android.graphics.Paint.Align.LEFT; canvas.drawText(m.format(c.low), 0f, y, paint) }
        if (x < size.width - 60.dp.toPx()) { paint.textAlign = android.graphics.Paint.Align.RIGHT; canvas.drawText(m.format(c.high), size.width, y, paint) }
        paint.color = mine.toArgb(); paint.isFakeBoldText = true; paint.textAlign = android.graphics.Paint.Align.CENTER
        canvas.drawText(m.format(h.value), x.coerceIn(14.dp.toPx(), size.width - 14.dp.toPx()), y, paint)
    }
}

/** Every step of a scale with what it's like, "now" marked, and a chip for each other scale. */
@Composable
private fun FullScale(m: Measure, f: Forecast, now: Long, onPick: (Measure) -> Unit, onBack: () -> Unit) {
    val v = valueNow(m, f, now)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack) { Text("‹ Back") }
        Text("${m.title} scale", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Measure.entries.forEach { x -> FilterChip(selected = x == m, onClick = { onPick(x) }, label = { Text(x.chip) }) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        m.bands.forEachIndexed { i, b ->
            val here = v != null && m.bandIndex(v) == i
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background, shape = RoundedCornerShape(16.dp),
                border = if (here) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.width(10.dp).height(38.dp).clip(RoundedCornerShape(5.dp)).background(Color(b.colour)))
                    Column(Modifier.weight(1f)) {
                        Text(b.name, fontWeight = FontWeight.SemiBold)
                        Text(b.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(m.rangeText(i), style = MaterialTheme.typography.bodyMedium)
                        if (here) Text("Now, ${m.format(v!!)}", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
    if (m == Measure.DEW && v != null) SameAir(f, v, now)
}

/** The same moisture read as humidity at three temperatures, to show why dew point is the steadier number. */
@Composable
private fun SameAir(f: Forecast, dew: Double, now: Long) {
    val s = DayGraph.summary(DayGraph.window(f.hourly, now))
    val at = listOfNotNull(f.current?.temperature?.let { "now" to it }, s.coolest?.let { "coolest" to it }, s.warmest?.let { "warmest" to it })
    if (at.size < 3) return
    Panel("Why not just humidity %?") {
        Text("Humidity % changes with the temperature even when the moisture doesn't. In the next 24 hours this same air would read:", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            at.forEach { (word, t) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(Format.pct(Moisture.humidity(t, dew)), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("$word, ${Format.temp(t)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
