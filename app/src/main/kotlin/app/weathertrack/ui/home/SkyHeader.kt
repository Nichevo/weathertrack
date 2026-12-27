package app.weathertrack.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.weathertrack.core.learn.Measure
import app.weathertrack.core.model.Forecast
import app.weathertrack.core.model.WeatherCodes
import app.weathertrack.core.wind.Wind
import app.weathertrack.ui.Format
import app.weathertrack.ui.drawable
import app.weathertrack.ui.skyNow
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/** The value of [m] right now: the current reading where there is one, otherwise this hour's forecast. */
fun valueNow(m: Measure, f: Forecast, now: Long): Double? {
    val hour = f.hourly.firstOrNull { it.time + 3600 > now }
    return when (m) {
        Measure.FEELS -> f.current?.apparentTemperature
        Measure.WIND -> f.current?.windSpeed
        else -> null
    } ?: hour?.let { m.of(it) }
}

/**
 * The top of Today: the sky as it is now (the same pictures as the 4x2 widget), the temperature, and
 * the main values. Values with a dotted line open their explainer.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SkyHeader(
    f: Forecast?, zone: ZoneId, line: String?, clock: String?, placePicker: @Composable () -> Unit,
    onRefresh: () -> Unit, onExplain: (Measure) -> Unit, extra: @Composable () -> Unit = {},
) {
    val now = System.currentTimeMillis() / 1000
    val page = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth()) {
        Image(painterResource(skyNow(f, now, zone).drawable()), contentDescription = null, modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        // Darker behind the words, then fading into the page.
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color(0x59061432), 0.8f to Color(0x4D061432), 0.86f to Color(0x33061432), 1f to page,
        )))
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(bottom = 44.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.padding(start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { placePicker() }
                IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Color.White) }
            }
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val c = f?.current
                if (f == null || c == null) {
                    Text("Getting the forecast…", color = Color.White, style = MaterialTheme.typography.titleMedium)
                } else {
                    Text(Format.temp(c.temperature), color = Color.White, fontSize = 84.sp, lineHeight = 88.sp, fontWeight = FontWeight.Light)
                    val day = f.daily.firstOrNull { it.date == LocalDate.now(zone).toString() }
                    Text(
                        WeatherCodes.describe(c.weatherCode) + (day?.let { " · ${Format.temp(it.temperatureMin)} to ${Format.temp(it.temperatureMax)}" } ?: ""),
                        color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        val dir = c.windDirection ?: f.hourly.firstOrNull { it.time + 3600 > now }?.windDirection
                        valueNow(Measure.FEELS, f, now)?.let { TapValue("Feels", Format.temp(it)) { onExplain(Measure.FEELS) } }
                        c.windSpeed?.let { w ->
                            val gust = c.windGusts?.let { ", gusts ${it.roundToInt()}" } ?: ""
                            TapValue("Wind", (Wind.compass8(dir)?.let { "$it " } ?: "") + "${w.roundToInt()}$gust") { onExplain(Measure.WIND) }
                        }
                        valueNow(Measure.DEW, f, now)?.let { TapValue("Dew point", Format.temp(it)) { onExplain(Measure.DEW) } }
                        valueNow(Measure.HUMIDITY, f, now)?.let { TapValue("Humidity", Format.pct(it)) { onExplain(Measure.HUMIDITY) } }
                        valueNow(Measure.UV, f, now)?.let { TapValue("UV", Format.uv(it)) { onExplain(Measure.UV) } }
                        valueNow(Measure.PRESSURE, f, now)?.let { TapValue("Pressure", "${it.roundToInt()}") { onExplain(Measure.PRESSURE) } }
                    }
                    line?.let {
                        Text(it, Modifier.padding(top = 4.dp).clip(RoundedCornerShape(18.dp)).background(Color(0x99081840))
                            .clickable(onClickLabel = "Explain") { onExplain(Measure.RAIN_CHANCE) }.padding(horizontal = 14.dp, vertical = 8.dp),
                            color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    }
                    extra()
                    clock?.let { Text(it, Modifier.padding(top = 4.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }
}

/** A label and value on the sky, with a dotted line to show that a tap explains it. */
@Composable
private fun TapValue(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.heightIn(min = 40.dp).clickable(onClickLabel = "Explain", onClick = onClick), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        Text(value, Modifier.dotted(Color.White), color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

/** A dotted line under a value that can be tapped for its explainer. */
fun Modifier.dotted(colour: Color): Modifier = drawBehind {
    val y = size.height + 1.dp.toPx()
    drawLine(colour, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.5.dp.toPx(),
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.5.dp.toPx())))
}

/** The slim bar that stays at the top once the sky has scrolled away. Tap it to go back up. */
@Composable
fun MiniBar(place: String, f: Forecast?, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background, shadowElevation = 3.dp) {
        Row(Modifier.clickable(onClickLabel = "Back to the top", onClick = onClick).statusBarsPadding().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(place, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            f?.current?.let {
                Text(WeatherCodes.describe(it.weatherCode), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(Format.temp(it.temperature), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
