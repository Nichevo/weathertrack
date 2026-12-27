package app.weathertrack.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.weathertrack.core.comfort.AirPoint
import app.weathertrack.core.comfort.ComfortMap
import app.weathertrack.core.comfort.ComfortZone
import app.weathertrack.core.comfort.Feeling
import app.weathertrack.core.comfort.Moisture
import app.weathertrack.core.learn.Measure
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.walk.WalkForecast
import app.weathertrack.ui.Format
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

private val Next = Color(0xFFE2560F)
private val Past = Color(0xFF7A8699)
private val ZoneGreen = Color(0xFF0B8A63)
private val ChillyBlue = Color(0xFF2F6FE0)
private val HotRed = Color(0xFFD9482B)

/** The air right now, from the current temperature and this hour's moisture. */
fun airNow(f: Forecast, now: Long): AirPoint? {
    val h = f.hourly.firstOrNull { it.time + 3600 > now } ?: return null
    return AirPoint.of(now, f.current?.temperature ?: h.temperature, Measure.DEW.of(h), h.humidity)
}

/**
 * The comfort map: temperature across, dew point up. Shows the last and next 24 hours as a trail
 * through your comfort zone, your own Chilly and Too warm taps, and where it's too hot for the dog.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComfortMapCard(
    f: Forecast, past: List<AirPoint>, taps: List<Feeling>, zone: ComfortZone, petLimit: Double, walks: List<WalkForecast>, tz: ZoneId,
) {
    val now = System.currentTimeMillis() / 1000
    val here = airNow(f, now) ?: return
    val (head, detail) = ComfortMap.verdict(here, zone)
    val before = past.filter { it.time in (now - 24 * 3600L)..now }.sortedBy { it.time } + here
    val after = listOf(here) + f.hourly.filter { it.time > now && it.time <= now + 24 * 3600L }.mapNotNull { AirPoint.of(it) }
    val chilly = taps.filter { it.kind == Feeling.Kind.CHILLY }.mapNotNull { AirPoint.of(it) }
    val warm = taps.filter { it.kind == Feeling.Kind.WARM }.mapNotNull { AirPoint.of(it) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CardTitle("Comfort map")
            Text(head, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            ComfortChart(before, after, chilly, warm, zone, petLimit, tz)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Key("last 24 hours", Past, ring = false)
                Key("next 24 hours", Next, ring = false)
                if (chilly.isNotEmpty()) Key("you tapped Chilly", ChillyBlue, ring = true)
                if (warm.isNotEmpty()) Key("you tapped Too warm", HotRed, ring = true)
            }
            walks.filter { it.end > now }.take(2).forEach { w ->
                val words = ComfortMap.stretch(w.hours.mapNotNull { AirPoint.of(it.point) }, zone) { Format.time(it, tz) } ?: return@forEach
                val hot = w.hours.firstOrNull { (it.point.apparentTemperature ?: -99.0) >= petLimit }?.point?.time
                Column {
                    Text(walkDayLabel(w, tz, now), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(words.replaceFirstChar(Char::uppercase) + "." + (hot?.let { " Too hot for the pup from ${Format.time(maxOf(it, now), tz)}." } ?: ""),
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text(
                "Across: temperature. Up: dew point, the moisture in the air. Dashed lines are humidity. " +
                    "The red area feels like ${Format.temp(petLimit)} or more in the shade with a light breeze; sun makes it hotter. " + zoneNote(zone),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun zoneNote(z: ComfortZone): String {
    val edges = listOfNotNull(if (z.coolLearned) "cool" else null, if (z.warmLearned) "warm" else null, if (z.muggyLearned) "muggy" else null)
    return if (edges.isEmpty()) "The comfort zone is a standard one for now: it moves to suit you after 3 Chilly or 3 Too warm taps in a year."
    else "Your taps set the ${edges.joinToString(" and ")} edge${if (edges.size > 1) "s" else ""} of your zone."
}

@Composable
private fun Key(text: String, colour: Color, ring: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(Modifier.size(12.dp)) {
            if (ring) drawCircle(colour, size.width * 0.38f, style = Stroke(2.dp.toPx()))
            else drawLine(colour, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), strokeWidth = 3.dp.toPx())
        }
        Text(text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ComfortChart(
    before: List<AirPoint>, after: List<AirPoint>, chilly: List<AirPoint>, warm: List<AirPoint>, zone: ComfortZone, petLimit: Double, tz: ZoneId,
) {
    val label = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val ink = MaterialTheme.colorScheme.onSurface
    val card = MaterialTheme.colorScheme.surfaceContainerHighest
    val all = before + after + chilly + warm
    // Always wide enough to show the zone and the dog's limit.
    val x0 = floor(minOf(all.minOf { it.temperature }, zone.coolest - 4)) - 1
    val x1 = ceil(maxOf(all.maxOf { it.temperature }, zone.warmest + 4, 28.0)) + 1
    val y0 = floor(minOf(all.minOf { it.dewPoint }, zone.driest - 1)) - 1
    val y1 = ceil(maxOf(all.maxOf { it.dewPoint }, zone.muggiest + 4, 20.0)) + 1
    Canvas(Modifier.fillMaxWidth().height(300.dp)) {
        val left = 26.dp.toPx(); val bottom = size.height - 18.dp.toPx(); val right = size.width; val top = 0f
        fun x(t: Double) = left + ((t - x0) / (x1 - x0) * (right - left)).toFloat()
        fun y(d: Double) = bottom - ((d - y0) / (y1 - y0) * (bottom - top)).toFloat()
        val canvas = drawContext.canvas.nativeCanvas
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = label; textSize = 11.dp.toPx(); textAlign = android.graphics.Paint.Align.CENTER }

        clipRect(left, top, right, bottom) {
            // How the moisture feels, in the colours of the dew point scale.
            Measure.DEW.bands.forEachIndexed { i, b ->
                val lo = maxOf(b.from, y0); val hi = minOf(Measure.DEW.bands.getOrNull(i + 1)?.from ?: y1, y1)
                if (hi > lo) drawRect(Color(b.colour).copy(alpha = 0.28f), Offset(left, y(hi)), Size(right - left, y(lo) - y(hi)))
            }
            // Too hot for the dog: muggier air gets there at a lower temperature.
            val steps = (0..20).map { y0 + (y1 - y0) * it / 20 }
            drawPath(Path().apply {
                moveTo(right, y(y0))
                steps.forEach { d -> lineTo(x(ComfortMap.temperatureFeeling(petLimit, d)), y(d)) }
                lineTo(right, y(y1)); close()
            }, HotRed.copy(alpha = 0.16f))
            // Air can't hold more moisture than this line: above it is fog or dew.
            drawPath(Path().apply { moveTo(x(y0), y(y0)); lineTo(x(y1), y(y1)); lineTo(minOf(left, x(y0)), y(y1)); lineTo(minOf(left, x(y0)), y(y0)); close() }, card.copy(alpha = 0.8f))
            drawLine(ink, Offset(x(y0), y(y0)), Offset(x(y1), y(y1)), strokeWidth = 1.2.dp.toPx())
            listOf(80.0, 60.0, 40.0).forEach { rh ->
                val line = Path()
                (0..40).forEach { i ->
                    val t = x0 + (x1 - x0) * i / 40
                    val d = Moisture.dewPoint(t, rh)
                    if (i == 0) line.moveTo(x(t), y(d)) else line.lineTo(x(t), y(d))
                }
                drawPath(line, Past.copy(alpha = 0.8f), style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))))
            }
            // Your comfort zone.
            val zoneAt = Offset(x(zone.coolest), y(zone.muggiest))
            val zoneSize = Size(x(zone.warmest) - x(zone.coolest), y(zone.driest) - y(zone.muggiest))
            drawRoundRect(ZoneGreen.copy(alpha = 0.18f), zoneAt, zoneSize, CornerRadius(10.dp.toPx()))
            drawRoundRect(ZoneGreen, zoneAt, zoneSize, CornerRadius(10.dp.toPx()), style = Stroke(2.dp.toPx()))

            fun ring(p: AirPoint, c: Color) {
                drawCircle(card, 4.dp.toPx(), Offset(x(p.temperature), y(p.dewPoint)))
                drawCircle(c, 4.dp.toPx(), Offset(x(p.temperature), y(p.dewPoint)), style = Stroke(2.dp.toPx()))
            }
            chilly.forEach { ring(it, ChillyBlue) }
            warm.forEach { ring(it, HotRed) }

            fun trail(p: List<AirPoint>, c: Color, dash: PathEffect?) {
                if (p.size < 2) return
                val path = Path()
                p.forEachIndexed { i, a -> if (i == 0) path.moveTo(x(a.temperature), y(a.dewPoint)) else path.lineTo(x(a.temperature), y(a.dewPoint)) }
                drawPath(path, c, style = Stroke(2.5.dp.toPx(), join = StrokeJoin.Round, pathEffect = dash))
            }
            trail(before, Past, null)
            trail(after, Next, PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())))
        }

        // Words last, on top. Each time label is skipped if it would land on one already there.
        paint.isFakeBoldText = true
        paint.color = ZoneGreen.toArgb()
        canvas.drawText(if (zone.learned) "Your zone" else "Comfort zone", (x(zone.coolest) + x(zone.warmest)) / 2, y(zone.driest) - 8.dp.toPx(), paint)
        paint.color = HotRed.toArgb(); paint.textAlign = android.graphics.Paint.Align.RIGHT
        canvas.drawText("Too hot for the pup", right - 4.dp.toPx(), bottom - 6.dp.toPx(), paint)
        paint.isFakeBoldText = false; paint.color = label; paint.textAlign = android.graphics.Paint.Align.LEFT
        canvas.drawText("Fog or dew", left + 8.dp.toPx(), 16.dp.toPx(), paint)
        // Humidity names where each line leaves the chart.
        paint.textAlign = android.graphics.Paint.Align.RIGHT
        listOf(80.0, 60.0, 40.0).forEach { rh ->
            val d = Moisture.dewPoint(x1, rh)
            if (d < y1 - 1) canvas.drawText("${rh.toInt()}%", right - 3.dp.toPx(), y(d) - 5.dp.toPx(), paint)
            else ((x0 * 10).toInt()..(x1 * 10).toInt()).map { it / 10.0 }.firstOrNull { Moisture.dewPoint(it, rh) >= y1 - 1 }?.let { t ->
                canvas.drawText("${rh.toInt()}%", x(t) + 26.dp.toPx(), y(y1 - 1) + 10.dp.toPx(), paint)
            }
        }
        paint.textAlign = android.graphics.Paint.Align.CENTER
        val start = after.first()
        val at = Offset(x(start.temperature), y(start.dewPoint))
        drawCircle(card, 9.dp.toPx(), at)
        drawCircle(Next, 6.5.dp.toPx(), at)
        paint.isFakeBoldText = true; paint.color = ink.toArgb(); paint.textSize = 13.dp.toPx()
        val taken = mutableListOf(Offset(at.x, at.y - 13.dp.toPx()))
        canvas.drawText("Now", taken[0].x.coerceIn(left + 14.dp.toPx(), right - 14.dp.toPx()), taken[0].y.coerceAtLeast(12.dp.toPx()), paint)
        paint.textSize = 11.dp.toPx(); paint.color = Next.toArgb()
        listOf(6, 12, 18, 24).forEach { ahead ->
            val p = after.minByOrNull { kotlin.math.abs(it.time - (start.time + ahead * 3600L)) } ?: return@forEach
            if (p === start) return@forEach
            val c = Offset(x(p.temperature), y(p.dewPoint))
            drawCircle(Next, 3.5.dp.toPx(), c)
            val spot = listOf(Offset(c.x, c.y + 15.dp.toPx()), Offset(c.x, c.y - 8.dp.toPx())).firstOrNull { s ->
                taken.all { hypot((it.x - s.x) / 1.8f, it.y - s.y) > 14.dp.toPx() }
            } ?: return@forEach
            taken += spot
            canvas.drawText(Format.hour(p.time, tz).lowercase(), spot.x.coerceIn(left + 16.dp.toPx(), right - 16.dp.toPx()), spot.y, paint)
        }

        // Axes.
        paint.isFakeBoldText = false; paint.color = label; paint.textSize = 10.dp.toPx()
        for (t in ceil(x0 / 5).toInt() * 5..x1.toInt() step 5) canvas.drawText("$t°", x(t.toDouble()).coerceAtMost(right - 8.dp.toPx()), size.height - 4.dp.toPx(), paint)
        for (d in ceil(y0 / 5).toInt() * 5..y1.toInt() step 5) canvas.drawText("$d°", 11.dp.toPx(), y(d.toDouble()) + 4.dp.toPx(), paint)
    }
}
