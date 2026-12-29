package com.openlauncher.app.ui.widget

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlauncher.app.R
import com.openlauncher.app.util.LocationData
import com.openlauncher.app.util.TripRecorder

/**
 * "My car" widget: side-profile artwork of the Auris (separate day and night
 * images) with live GPS speed and the background trip distance on the open
 * space to the right of the car.
 */
@Composable
fun CarWidget(
    location: LocationData?,
    isMetric: Boolean,
    vehicleName: String,
    accent: Color,
    isDayMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { TripRecorder.load(context) }
    val trip by TripRecorder.state.collectAsState()

    val speed     = (location?.speedMps ?: 0f).coerceAtLeast(0f) * if (isMetric) 3.6f else 2.237f
    val unitLabel = if (isMetric) "KM/H" else "MPH"
    val distUnit  = if (isMetric) "km" else "mi"
    val tripDist  = trip.tripDistanceMeters / if (isMetric) 1000.0 else 1609.344

    val mainColor = if (isDayMode) Color(0xFF0E1A2B) else Color.White
    val subColor  = if (isDayMode) Color(0xFF5A6B80) else Color.White.copy(alpha = 0.6f)
    val nameColor = if (isDayMode) Color(0xFF1B4F8F) else accent
    // Keeps the numbers legible over the headlight beam in the night artwork
    val glow = if (isDayMode) null else Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 12f)

    Box(modifier = modifier) {
        CarArtwork(speedMps = (location?.speedMps ?: 0f).coerceAtLeast(0f), isDayMode = isDayMode)
        // Soft fade behind the readout so it never fights with the artwork
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.42f)
                .align(Alignment.CenterEnd)
                .let {
                    val edge = if (isDayMode) Color(0xFFF2F7FC) else Color(0xFF02060D)
                    it.then(Modifier.background(Brush.horizontalGradient(listOf(Color.Transparent, edge.copy(alpha = 0.55f)))))
                }
        )

        Text(
            text = vehicleName.ifBlank { "MY CAR" }.uppercase(),
            color = nameColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
            maxLines = 1,
            modifier = Modifier.align(Alignment.TopStart).padding(start = 14.dp, top = 10.dp)
        )

        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 20.dp)
        ) {
            Text(
                text = "%.0f".format(speed),
                style = TextStyle(shadow = glow),
                color = mainColor,
                fontSize = 56.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-1.5).sp,
                lineHeight = 56.sp
            )
            Text(
                text = unitLabel,
                style = TextStyle(shadow = glow),
                color = subColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp
            )
            if (trip.tripDistanceMeters > 50 || trip.isRunning) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "TRIP %.1f %s".format(tripDist, distUnit),
                    style = TextStyle(shadow = glow),
                    color = nameColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
            }
        }
    }
}

// Wheel hubs in the 1344x448 artwork (same spot in the day and night images)
private const val ART_W = 1344f
private const val ART_H = 448f
private val WHEELS = listOf(172f to 324f, 554f to 325f)
private const val RIM_HALF = 37f

/**
 * Draws the car artwork cropped like ContentScale.Crop + CenterStart, with the two
 * rims overlaid as separate sprites that spin with the GPS speed. The frame loop only
 * runs while moving, and the spin rate is capped so the spokes never strobe at 60 Hz.
 */
@Composable
private fun CarArtwork(speedMps: Float, isDayMode: Boolean) {
    val body  = ImageBitmap.imageResource(if (isDayMode) R.drawable.car_auris_light else R.drawable.car_auris_dark)
    val rear  = ImageBitmap.imageResource(if (isDayMode) R.drawable.wheel_light_rear else R.drawable.wheel_dark_rear)
    val front = ImageBitmap.imageResource(if (isDayMode) R.drawable.wheel_light_front else R.drawable.wheel_dark_front)

    var angle by remember { mutableFloatStateOf(0f) }
    val speed by rememberUpdatedState(speedMps)
    val moving = speedMps > 0.8f
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { t ->
                if (last != 0L) {
                    val degPerSec = (speed * 3.6f * 6f).coerceAtMost(540f)
                    angle = (angle + degPerSec * (t - last) / 1_000_000_000f) % 360f
                }
                last = t
            }
        }
    }

    Canvas(Modifier.fillMaxSize()) {
        val scale = maxOf(size.width / ART_W, size.height / ART_H)
        val oy = (size.height - ART_H * scale) / 2f
        drawImage(
            image = body,
            dstOffset = IntOffset(0, oy.roundToInt()),
            dstSize = IntSize((ART_W * scale).roundToInt(), (ART_H * scale).roundToInt())
        )
        val r = RIM_HALF * scale
        listOf(rear, front).zip(WHEELS).forEach { (img, c) ->
            val cx = c.first * scale
            val cy = oy + c.second * scale
            rotate(angle, pivot = Offset(cx, cy)) {
                drawImage(
                    image = img,
                    dstOffset = IntOffset((cx - r).roundToInt(), (cy - r).roundToInt()),
                    dstSize = IntSize((2 * r).roundToInt(), (2 * r).roundToInt())
                )
            }
        }
    }
}
