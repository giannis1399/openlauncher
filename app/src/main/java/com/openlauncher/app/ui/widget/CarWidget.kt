package com.openlauncher.app.ui.widget

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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
        Image(
            painter = painterResource(if (isDayMode) R.drawable.car_auris_light else R.drawable.car_auris_dark),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.CenterStart,
            modifier = Modifier.fillMaxSize()
        )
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
