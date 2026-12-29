package com.openlauncher.app.ui.widget

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlauncher.app.data.WeatherCache
import com.openlauncher.app.model.WeatherState
import com.openlauncher.app.util.DayLog
import com.openlauncher.app.util.LocationData
import com.openlauncher.app.util.SunriseSunset
import kotlinx.coroutines.delay
import java.util.Calendar

/**
 * "Today" card: distance and drive time since midnight (counted in the
 * background by DayLog, so Android Auto on top doesn't stop it), sunrise and
 * sunset for where the car is, and the temperature only when one is known.
 * Needs no internet.
 */
@Composable
fun TodayWidget(
    location: LocationData?,
    weather: WeatherState?,
    isMetric: Boolean,
    accent: Color,
    isDayMode: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { DayLog.ensureRunning(context) }
    val day by DayLog.state.collectAsState()

    // Minute ticker for the "sunset in …" countdown
    var nowMin by remember { mutableIntStateOf(minuteOfDay()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); nowMin = minuteOfDay() } }

    val pos = remember(location?.latitude?.toInt(), location?.longitude?.toInt()) {
        location?.let { it.latitude to it.longitude }
            ?: WeatherCache.load(context)?.let { it.lat to it.lon }
    }
    val sun = remember(pos, nowMin / 60) { pos?.let { SunriseSunset.localMinutes(it.first, it.second) } }

    val contentColor = if (isDayMode) Color(0xFF111111) else MaterialTheme.colorScheme.onBackground
    val subColor     = if (isDayMode) Color(0xFF5A6B80) else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.5f)
    val hiColor      = if (isDayMode) Color(0xFF1B4F8F) else accent

    val dist = if (isMetric) day.distanceMeters / 1000.0 else day.distanceMeters / 1609.344
    val distText = if (dist < 10) "%.1f".format(dist) else "%.0f".format(dist)
    val unit = if (isMetric) "km" else "mi"

    Box(modifier = modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp, top = 22.dp)) {
        // Temperature, only when known (live or cached forecast)
        if (weather != null) {
            Text(
                text = "${weather.conditionIcon} ${weather.temperatureDisplay(isMetric)}",
                color = subColor,
                fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopEnd)
            )
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Bottom
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = distText,
                    color = contentColor,
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Light,
                    lineHeight = 40.sp
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = unit.uppercase(),
                    color = subColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(bottom = 7.dp)
                )
            }
            Text(
                text = "${formatDuration(day.driveSeconds)} DRIVING TODAY",
                color = subColor,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )

            Spacer(Modifier.height(10.dp))

            if (sun != null) {
                val (rise, set) = sun
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SunTime("↑", rise, contentColor, subColor)
                    Spacer(Modifier.width(14.dp))
                    SunTime("↓", set, contentColor, subColor)
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = sunCountdown(nowMin, rise, set),
                    color = hiColor,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
            }
        }
    }
}

@Composable
private fun SunTime(arrow: String, minutes: Int, color: Color, sub: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("☀$arrow", color = sub, fontSize = 11.sp)
        Spacer(Modifier.width(4.dp))
        Text(
            text = "%02d:%02d".format(minutes / 60, minutes % 60),
            color = color,
            fontSize = 15.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

private fun minuteOfDay(): Int = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }

private fun formatDuration(sec: Long): String {
    val h = sec / 3600
    val m = (sec % 3600) / 60
    return if (h > 0) "${h}H ${m}M" else "${m} MIN"
}

private fun sunCountdown(now: Int, rise: Int, set: Int): String {
    fun span(min: Int) = if (min >= 60) "${min / 60}H ${min % 60}M" else "${min} MIN"
    return when {
        now < rise -> "SUNRISE IN ${span(rise - now)}"
        now < set  -> "DARK IN ${span(set - now)}"
        else       -> "SUNRISE IN ${span(rise + 1440 - now)}"
    }
}
