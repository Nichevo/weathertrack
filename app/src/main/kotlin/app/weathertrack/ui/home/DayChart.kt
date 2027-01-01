package app.weathertrack.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.model.HourPoint
import app.weathertrack.core.today.DayGraph
import app.weathertrack.core.walk.WalkWindow
import app.weathertrack.ui.Format
import java.time.Instant
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private val TempOrange = Color(0xFFE65100)
private val RainBlue = Color(0xFF1E5AA8)
private val HumidityGreen = Color(0xFF00897B)
private val RainLight = Color(0xFF8FB3E6)

private fun Color.argb(): Int = android.graphics.Color.argb((alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/**
 * The next 24 hours in one chart: temperature and feels-like lines over rain-chance bars (dark from
 * 40%, with mm on the wet hours), walk times shaded and a line for now, with humidity in a strip below. Tap or drag to read an hour.
 */
@Composable
fun DayChart(f: Forecast, walks: List<WalkWindow>, zone: ZoneId) {
    val now = System.currentTimeMillis() / 1000
    val hours = remember(f.hourly, now / 600) { DayGraph.window(f.hourly, now) }
    if (hours.size < 4) return
    val summary = remember(hours) { DayGraph.summary(hours) }
    var picked by remember(hours) { mutableStateOf<Int?>(null) }
    val label = MaterialTheme.colorScheme.onSurfaceVariant.argb()
    val shade = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
    val start = hours.first().time
    val end = hours.last().time

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            CardTitle("Next 24 hours")
            val temps = hours.flatMap { listOfNotNull(it.temperature, it.apparentTemperature) }
            val lo = floor((temps.minOrNull() ?: 0.0) / 5) * 5 - 1
            val hi = ceil((temps.maxOrNull() ?: 20.0) / 5) * 5 + 1
            // Tap or drag on either chart reads the same hour.
            val reading = Modifier
                .pointerInput(hours) {
                    val left = 28.dp.toPx(); val right = size.width - 30.dp.toPx()
                    fun index(x: Float) = (((x - left) / (right - left)) * (hours.size - 1)).roundToInt().coerceIn(0, hours.size - 1)
                    detectTapGestures { picked = index(it.x).takeIf { i -> i != picked } }
                }
                .pointerInput(hours) {
                    val left = 28.dp.toPx(); val right = size.width - 30.dp.toPx()
                    fun index(x: Float) = (((x - left) / (right - left)) * (hours.size - 1)).roundToInt().coerceIn(0, hours.size - 1)
                    detectDragGestures { change, _ -> picked = index(change.position.x) }
                }
            Canvas(
                Modifier.fillMaxWidth().height(190.dp).then(reading),
            ) {
                val left = 28.dp.toPx(); val right = size.width - 30.dp.toPx()
                val top = 16.dp.toPx(); val bottom = size.height - 18.dp.toPx()
                val h = bottom - top
                fun x(i: Int) = left + i * (right - left) / (hours.size - 1)
                fun xt(t: Long) = left + ((t - start).toFloat() / (end - start)) * (right - left)
                fun yt(v: Double) = bottom - ((v - lo) / (hi - lo) * h).toFloat()
                fun yc(c: Double) = bottom - (c / 100 * h).toFloat()
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.dp.toPx(); color = label }

                // Walk windows (today's and tomorrow's) behind everything.
                val firstDay = Instant.ofEpochSecond(start).atZone(zone).toLocalDate()
                for (d in 0..1) walks.forEach { w ->
                    val date = firstDay.plusDays(d.toLong())
                    val a = date.atTime(w.start).atZone(zone).toEpochSecond().coerceIn(start, end)
                    val b = date.atTime(w.end).atZone(zone).toEpochSecond().coerceIn(start, end)
                    if (b > a) drawRect(shade, Offset(xt(a), top), Size(xt(b) - xt(a), h))
                }

                // Rain chance bars, with the amount on wet hours.
                val bw = (right - left) / hours.size * 0.7f
                hours.forEachIndexed { i, p ->
                    val c = p.precipitationProbability ?: return@forEachIndexed
                    val col = if (c >= DayGraph.WET_CHANCE) RainBlue.copy(alpha = 0.6f) else RainLight.copy(alpha = 0.55f)
                    drawRect(col, Offset(x(i) - bw / 2, yc(c)), Size(bw, bottom - yc(c)))
                    val mm = p.precipitation ?: 0.0
                    if (mm >= 0.3) {
                        paint.color = RainBlue.argb(); paint.textAlign = android.graphics.Paint.Align.CENTER; paint.textSize = 8.5f.dp.toPx()
                        drawContext.canvas.nativeCanvas.drawText(String.format(java.util.Locale.US, "%.1f", mm), x(i), yc(c) - 3.dp.toPx(), paint)
                    }
                }

                // Temperature (solid) and feels like (dashed).
                fun line(value: (HourPoint) -> Double?, stroke: Stroke) {
                    val path = Path(); var started = false
                    hours.forEachIndexed { i, p ->
                        val v = value(p) ?: return@forEachIndexed
                        if (!started) { path.moveTo(x(i), yt(v)); started = true } else path.lineTo(x(i), yt(v))
                    }
                    drawPath(path, TempOrange, style = stroke)
                }
                line({ it.apparentTemperature }, Stroke(1.3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f))))
                line({ it.temperature }, Stroke(2.5.dp.toPx()))

                // High and low labels.
                paint.color = TempOrange.argb(); paint.textSize = 11.dp.toPx(); paint.isFakeBoldText = true
                paint.textAlign = android.graphics.Paint.Align.CENTER
                hours.withIndex().filter { it.value.temperature != null }.maxByOrNull { it.value.temperature!! }?.let { (i, p) ->
                    drawCircle(TempOrange, 3.5.dp.toPx(), Offset(x(i), yt(p.temperature!!)))
                    drawContext.canvas.nativeCanvas.drawText("${p.temperature!!.roundToInt()}°", x(i), yt(p.temperature!!) - 7.dp.toPx(), paint)
                }
                hours.withIndex().filter { it.value.temperature != null }.minByOrNull { it.value.temperature!! }?.let { (i, p) ->
                    drawContext.canvas.nativeCanvas.drawText("${p.temperature!!.roundToInt()}°", x(i).coerceIn(left + 8.dp.toPx(), right - 8.dp.toPx()),
                        (yt(p.temperature!!) + 14.dp.toPx()).coerceAtMost(bottom - 2.dp.toPx()), paint)
                }
                paint.isFakeBoldText = false

                // Axes: temperature on the left, chance on the right, hours along the bottom.
                paint.textSize = 9.dp.toPx(); paint.textAlign = android.graphics.Paint.Align.RIGHT
                var t = lo + 1
                while (t <= hi) {
                    if (t.roundToInt() % 5 == 0) drawContext.canvas.nativeCanvas.drawText("${t.roundToInt()}°", left - 4.dp.toPx(), yt(t) + 3.dp.toPx(), paint)
                    t += 1
                }
                paint.color = RainBlue.argb(); paint.textAlign = android.graphics.Paint.Align.LEFT
                listOf(50.0, 100.0).forEach { drawContext.canvas.nativeCanvas.drawText("${it.toInt()}%", right + 4.dp.toPx(), yc(it) + 3.dp.toPx(), paint) }
                drawLine(Color.Gray.copy(alpha = 0.6f), Offset(left, bottom), Offset(right, bottom))
                paint.color = label; paint.textAlign = android.graphics.Paint.Align.CENTER; paint.textSize = 10.dp.toPx()
                hours.forEachIndexed { i, p ->
                    if (Instant.ofEpochSecond(p.time).atZone(zone).hour % 3 == 0)
                        drawContext.canvas.nativeCanvas.drawText(Format.hour(p.time, zone).replace(" ", "").lowercase(), x(i), size.height - 2.dp.toPx(), paint)
                }

                // Now, and the hour being read.
                if (now in start..end) {
                    drawLine(RainBlue, Offset(xt(now), top), Offset(xt(now), bottom), strokeWidth = 1.5.dp.toPx())
                    paint.color = RainBlue.argb(); paint.textAlign = android.graphics.Paint.Align.LEFT; paint.textSize = 9.dp.toPx()
                    drawContext.canvas.nativeCanvas.drawText("now", xt(now) + 3.dp.toPx(), top - 4.dp.toPx(), paint)
                }
                picked?.let { i -> drawLine(Color.DarkGray, Offset(x(i), top), Offset(x(i), bottom), strokeWidth = 1.dp.toPx()) }
            }

            if (hours.count { it.humidity != null } >= 2) HumidityStrip(hours, picked, now, label, reading)

            val p = picked?.let { hours.getOrNull(it) }
            if (p != null) {
                Text("${Format.hour(p.time, zone)}: ${Format.temp(p.temperature)}, feels ${Format.temp(p.apparentTemperature)} · " +
                    "rain ${Format.pct(p.precipitationProbability)}, ${Format.mm(p.precipitation)}" +
                    (p.humidity?.let { " · humidity ${Format.pct(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            } else {
                Text("Solid line: temperature. Dashed: feels like. Bars: rain chance (dark from 40%), mm on the wet hours. " +
                    "Green line: humidity. Shaded: your walk times. Tap or drag to read an hour.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val lines = buildList {
                if (summary.rainFrom != null && summary.rainTo != null) {
                    add("🌧 Rain likely ${Format.time(summary.rainFrom!!, zone)} to ${Format.time(summary.rainTo!!, zone)}" +
                        if (summary.rainMm >= 0.5) ", about ${summary.rainMm.roundToInt()} mm" else ", light")
                } else add("🌤 No rain likely")
                summary.warmestAt?.let { add("🌡 Warmest ${Format.time(it, zone)} (${Format.temp(summary.warmest)})") }
            }
            Text(lines.joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Humidity over the same hours, in its own strip so the chart above stays as easy to read. 0 to 100%, lined up with it. */
@Composable
private fun HumidityStrip(hours: List<HourPoint>, picked: Int?, now: Long, label: Int, reading: Modifier) {
    Text("Humidity", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Canvas(Modifier.fillMaxWidth().height(70.dp).then(reading)) {
        val left = 28.dp.toPx(); val right = size.width - 30.dp.toPx()
        val top = 14.dp.toPx(); val bottom = size.height - 4.dp.toPx()
        fun x(i: Int) = left + i * (right - left) / (hours.size - 1)
        fun y(v: Double) = bottom - (v / 100 * (bottom - top)).toFloat()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 9.dp.toPx(); color = label }

        paint.textAlign = android.graphics.Paint.Align.LEFT
        listOf(0.0, 50.0, 100.0).forEach {
            drawLine(Color.Gray.copy(alpha = if (it == 0.0) 0.6f else 0.2f), Offset(left, y(it)), Offset(right, y(it)))
            if (it > 0) drawContext.canvas.nativeCanvas.drawText("${it.toInt()}%", right + 4.dp.toPx(), y(it) + 3.dp.toPx(), paint)
        }
        val path = Path(); var pen = false
        hours.forEachIndexed { i, p ->
            val v = p.humidity
            if (v == null) { pen = false; return@forEachIndexed }
            if (pen) path.lineTo(x(i), y(v)) else path.moveTo(x(i), y(v))
            pen = true
        }
        drawPath(path, HumidityGreen, style = Stroke(2.dp.toPx()))

        // The most and least humid hours, labelled above and below the line.
        paint.color = HumidityGreen.argb(); paint.textSize = 10.dp.toPx(); paint.isFakeBoldText = true
        paint.textAlign = android.graphics.Paint.Align.CENTER
        val known = hours.withIndex().filter { it.value.humidity != null }
        fun mark(i: Int, v: Double, dy: Float) = drawContext.canvas.nativeCanvas.drawText(
            "${v.roundToInt()}%", x(i).coerceIn(left + 12.dp.toPx(), right - 12.dp.toPx()), (y(v) + dy).coerceAtMost(bottom - 2.dp.toPx()), paint,
        )
        val most = known.maxBy { it.value.humidity!! }
        val least = known.minBy { it.value.humidity!! }
        mark(most.index, most.value.humidity!!, -4.dp.toPx())
        if (most.value.humidity!! - least.value.humidity!! >= 5) mark(least.index, least.value.humidity!!, 12.dp.toPx())

        val nowX = left + ((now - hours.first().time).toFloat() / (hours.last().time - hours.first().time)) * (right - left)
        if (nowX in left..right) drawLine(RainBlue, Offset(nowX, top), Offset(nowX, bottom), strokeWidth = 1.5.dp.toPx())
        picked?.let { drawLine(Color.DarkGray, Offset(x(it), top), Offset(x(it), bottom), strokeWidth = 1.dp.toPx()) }
    }
}
