package app.weathertrack.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.weathertrack.core.jacket.Verdict
import app.weathertrack.core.kit.Kit
import app.weathertrack.core.kit.KitCall
import app.weathertrack.core.kit.KitItem
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.outdoor.DryingDay
import app.weathertrack.core.outdoor.GardenOutlook
import app.weathertrack.core.outdoor.GardenStatus
import app.weathertrack.ui.Format
import app.weathertrack.ui.theme.ClearBlueContainer
import app.weathertrack.ui.theme.JacketAmber
import app.weathertrack.ui.theme.JacketAmberContainer
import app.weathertrack.ui.theme.OnClearBlueContainer
import app.weathertrack.ui.theme.OnJacketAmberContainer
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

private val BlockedRed = Color(0xFF8C1D18)

/** The short words on a tile, with times filled in for hat and sunblock. */
private fun tileText(c: KitCall, k: Kit, zone: ZoneId): String {
    val sunTimes = if (k.uvFrom != null && k.uvTo != null) "${Format.time(k.uvFrom!!, zone)}–${Format.time(k.uvTo!!, zone)}" else null
    return when {
        c.item == KitItem.SUNBLOCK && c.level != Verdict.NO && sunTimes != null -> sunTimes
        c.item == KitItem.HAT && c.level != Verdict.NO && c.short != "Warm hat" && k.uvPeakAt != null ->
            "${c.short} at ${Format.time(k.uvPeakAt!!, zone)}"
        else -> c.short
    }
}

private fun headlineIcon(k: Kit): String = k.top?.item?.icon ?: "✓"

/**
 * What to take for the next few hours: a headline for the most important item, then a tile for
 * each of rain jacket, umbrella, windbreaker, warm jacket, hat and sunblock. Tap a tile for why.
 */
@Composable
fun KitCard(k: Kit, rainLine: String?, windowHours: Int, zone: ZoneId) {
    val (bg, fg) = when (k.verdict) {
        Verdict.YES -> JacketAmberContainer to OnJacketAmberContainer
        Verdict.MAYBE -> JacketAmberContainer.copy(alpha = 0.55f) to OnJacketAmberContainer
        Verdict.NO -> ClearBlueContainer to OnClearBlueContainer
    }
    var open by remember { mutableStateOf<KitItem?>(null) }
    Card(colors = CardDefaults.cardColors(containerColor = bg, contentColor = fg), shape = RoundedCornerShape(28.dp)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(52.dp).clip(CircleShape).background(if (k.verdict == Verdict.NO) Color(0xFF1E5AA8) else JacketAmber),
                    contentAlignment = Alignment.Center,
                ) { Text(headlineIcon(k), color = Color.White, fontSize = 24.sp) }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(k.headline, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Text("Next $windowHours hours, until ${Format.time(k.end, zone)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            rainLine?.let { Text(it, fontWeight = FontWeight.Medium) }
            k.calls.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { c ->
                        val (tbg, tfg) = when {
                            c.blocked -> Color.White.copy(alpha = 0.6f) to BlockedRed
                            c.level == Verdict.YES -> JacketAmber to OnJacketAmberContainer
                            c.level == Verdict.MAYBE -> Color(0xFFFFF1CC) to OnJacketAmberContainer
                            else -> Color.White.copy(alpha = 0.6f) to Color(0xFF6B6B6B)
                        }
                        Column(
                            Modifier.weight(1f).heightIn(min = 84.dp).clip(RoundedCornerShape(14.dp)).background(tbg)
                                .clickable { open = if (open == c.item) null else c.item }.padding(horizontal = 6.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(c.item.icon, fontSize = 22.sp)
                            Text(c.item.label, color = tfg, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                            Text(tileText(c, k, zone), color = tfg, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            open?.let { item -> Text("${item.label}: ${k.call(item).why}.", style = MaterialTheme.typography.bodyMedium) }
                ?: Text("Tap an item for why.", style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** "Take: 🧥 rain jacket · 🧢 hat" for a walk card; null when nothing is needed. */
fun kitLine(k: Kit?, zone: ZoneId): String? {
    k ?: return null
    val take = k.take
    if (take.isEmpty()) return "Take: nothing extra"
    return "Take: " + take.joinToString(" · ") { c ->
        val name = when {
            c.item == KitItem.HAT && c.short == "Warm hat" -> "warm hat"
            c.item == KitItem.HAT -> "sun hat"
            else -> c.item.label.lowercase()
        }
        val maybe = if (c.level == Verdict.MAYBE) " (maybe)" else ""
        val until = if (c.item == KitItem.HAT && c.short != "Warm hat" || c.item == KitItem.SUNBLOCK)
            k.uvTo?.takeIf { it < k.end }?.let { " until ${Format.time(it, zone)}" } ?: "" else ""
        "${c.item.icon} $name$until$maybe"
    } + if (k.call(KitItem.UMBRELLA).blocked) " · no umbrella, too windy" else ""
}

private fun statusColours(s: GardenStatus): Pair<Color, Color> = when (s) {
    GardenStatus.WET, GardenStatus.FINE -> Color(0xFFCDEBD3) to Color(0xFF0F3D1E)
    GardenStatus.DRYING -> Color(0xFFFFE3A3) to Color(0xFF3D2A00)
    GardenStatus.DRY, GardenStatus.VERY_DRY -> Color(0xFFFFDAD6) to Color(0xFF8C1D18)
}

private fun dayName(d: LocalDate, today: LocalDate): String = when (d) {
    today -> "today"
    today.plusDays(1) -> "tomorrow"
    today.minusDays(1) -> "yesterday"
    else -> d.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
}

/**
 * The garden: how much water is left in the soil after the last weeks of rain and drying, when the
 * next useful rain is due, whether to water, and today's washing-drying call.
 */
@Composable
fun GardenCard(g: GardenOutlook?, f: Forecast, shelterLabel: String, zone: ZoneId) {
    val today = LocalDate.now(zone)
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Garden", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                g?.let {
                    val (bg, fg) = statusColours(it.status)
                    Box(Modifier.clip(RoundedCornerShape(12.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp)) {
                        Text(it.status.label, color = fg, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (g == null) {
                Text("Getting the last few weeks of rain…", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("Soil water about ${(g.fill * 100).roundToInt()}% of what it holds", style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(progress = { g.fill.toFloat() }, modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
                    color = if (g.fill < 0.35) Color(0xFFC0712B) else Color(0xFF2E7D32))
                val lines = buildList {
                    add(when {
                        g.daysSinceRain == null -> "No useful rain in the last ${g.steps.count { !it.forecast }} days"
                        g.daysSinceRain == 0 -> "Useful rain today"
                        else -> "${g.daysSinceRain} days since useful rain (${g.lastRainMm!!.roundToInt()} mm ${dayName(g.lastRainDate!!, today)})"
                    })
                    add("Last ${g.pastDays} days: ${g.pastRainMm.roundToInt()} mm reached the beds, ${g.pastLossMm.roundToInt()} mm dried out")
                    add(if (g.nextRainDate != null) {
                        "Next useful rain: ${dayName(g.nextRainDate!!, today)}, about ${g.nextRainMm!!.roundToInt()} mm" +
                            (g.nextRainChance?.let { " (${it.roundToInt()}%)" } ?: "") + if (g.nextRainEnough) "" else ", not enough on its own"
                    } else "No useful rain in the next week")
                    g.fillIn3Days?.let { add("In 3 days: about ${(it * 100).roundToInt()}% if the forecast is right") }
                    if (g.waterNow) {
                        val hour = java.time.LocalTime.now(zone).hour
                        add("Water it: about 10 mm, best " + if (hour < 17) "this evening" else "early tomorrow morning")
                    }
                }
                lines.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (it.startsWith("Water it")) FontWeight.SemiBold else FontWeight.Normal) }
                RainChart(g)
                Text("Rain bars: dark is past, light is forecast. Your Rain and Heavy reports count on days the model kept dry. " +
                    "Set for a ${shelterLabel.lowercase()} garden (Settings, Outside).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Washing: kept here with the other outdoor jobs.
            DryingDay.of(f.hourly, today, zone)?.let { d ->
                Text("Washing: ${d.label} (${d.score}/10)" +
                    (if (d.bestFrom != null && d.bestTo != null) ", dry ${Format.time(d.bestFrom!!, zone)} to ${Format.time(d.bestTo!!, zone)}" else ""),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun RainChart(g: GardenOutlook) {
    val shown = g.steps.takeLast(21)
    val max = (shown.maxOfOrNull { it.rainMm } ?: 0.0).coerceAtLeast(10.0)
    val past = MaterialTheme.colorScheme.primary
    val future = past.copy(alpha = 0.4f)
    Canvas(Modifier.fillMaxWidth().height(60.dp)) {
        val w = size.width / shown.size
        shown.forEachIndexed { i, s ->
            val h = (s.rainMm / max * size.height).toFloat()
            drawRect(if (s.forecast) future else past, Offset(i * w + w * 0.15f, size.height - h), Size(w * 0.7f, h))
        }
        drawLine(Color.Gray, Offset(0f, size.height), Offset(size.width, size.height))
    }
    Row(Modifier.fillMaxWidth()) {
        val c = MaterialTheme.colorScheme.onSurfaceVariant
        val pastN = shown.count { !it.forecast }.coerceAtLeast(1)
        val nextN = shown.count { it.forecast }.coerceAtLeast(1)
        Text("$pastN days ago", Modifier.weight(pastN.toFloat()), style = MaterialTheme.typography.labelSmall, color = c)
        Row(Modifier.weight(nextN.toFloat())) {
            Text("today", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = c)
            Text("+${nextN - 1} days", style = MaterialTheme.typography.labelSmall, color = c)
        }
    }
}

/** UV index bands as the WHO colours them: low, moderate, high, very high, extreme. */
private val UV_BANDS = listOf(
    0.0 to Color(0xFF4CAF50), 3.0 to Color(0xFFFBC02D), 6.0 to Color(0xFFEF6C00), 8.0 to Color(0xFFD32F2F), 11.0 to Color(0xFF7B1FA2),
)

private fun uvColour(v: Double): Color = UV_BANDS.last { v >= it.first }.second

/**
 * Today's UV through the day: the curve coloured by band, the 3 ("cover up") line, your walk
 * windows shaded, and a marker for now.
 */
@Composable
fun UvCurve(points: List<Pair<Long, Double>>, walks: List<app.weathertrack.core.walk.WalkWindow>, date: LocalDate, zone: ZoneId) {
    if (points.size < 3) return
    val start = points.first().first
    val end = points.last().first
    val top = maxOf(points.maxOf { it.second }, 8.0) + 1
    val now = System.currentTimeMillis() / 1000
    val label = MaterialTheme.colorScheme.onSurfaceVariant.let { android.graphics.Color.argb((it.alpha * 255).toInt(), (it.red * 255).toInt(), (it.green * 255).toInt(), (it.blue * 255).toInt()) }
    val walkShade = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
    val nowColour = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(110.dp).padding(top = 4.dp)) {
        val bottom = size.height - 14.dp.toPx()
        fun x(t: Long) = ((t - start).toFloat() / (end - start)) * size.width
        fun y(v: Double) = bottom - (v / top * bottom).toFloat()
        // Walk windows behind everything.
        walks.forEach { w ->
            val a = date.atTime(w.start).atZone(zone).toEpochSecond().coerceIn(start, end)
            val b = date.atTime(w.end).atZone(zone).toEpochSecond().coerceIn(start, end)
            if (b > a) drawRect(walkShade, Offset(x(a), 0f), Size(x(b) - x(a), bottom))
        }
        // The "cover up" line at UV 3.
        drawLine(Color(0xFFFBC02D), Offset(0f, y(3.0)), Offset(size.width, y(3.0)), strokeWidth = 1.dp.toPx(),
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        // Bars under the curve, each coloured by its band, then the curve on top.
        val step = x(points[1].first) - x(points[0].first)
        points.forEach { (t, v) ->
            if (v > 0.05) drawRect(uvColour(v).copy(alpha = 0.35f), Offset(x(t) - step / 2, y(v)), Size(step, bottom - y(v)))
        }
        points.zipWithNext().forEach { (p, q) ->
            drawLine(uvColour(maxOf(p.second, q.second)), Offset(x(p.first), y(p.second)), Offset(x(q.first), y(q.second)), strokeWidth = 2.5.dp.toPx())
        }
        if (now in start..end) drawLine(nowColour, Offset(x(now), 0f), Offset(x(now), bottom), strokeWidth = 1.5.dp.toPx())
        drawLine(Color.Gray, Offset(0f, bottom), Offset(size.width, bottom))
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = label; textSize = 10.dp.toPx(); textAlign = android.graphics.Paint.Align.CENTER
        }
        // Hour labels every 3 hours, and the peak value.
        points.filter { java.time.Instant.ofEpochSecond(it.first).atZone(zone).hour % 3 == 0 }.forEach { (t, _) ->
            drawContext.canvas.nativeCanvas.drawText(Format.hour(t, zone).replace(" ", "").lowercase(), x(t), size.height - 2.dp.toPx(), paint)
        }
        points.maxByOrNull { it.second }?.let { (t, v) ->
            paint.textAlign = android.graphics.Paint.Align.CENTER
            drawContext.canvas.nativeCanvas.drawText("UV ${v.roundToInt()}", x(t).coerceIn(14.dp.toPx(), size.width - 14.dp.toPx()), (y(v) - 4.dp.toPx()).coerceAtLeast(10.dp.toPx()), paint)
        }
    }
    Text("Dashed line: UV 3, where sun protection starts. Shaded: your walk times. Line: now.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
