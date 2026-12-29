package com.openlauncher.app.ui.widget

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlauncher.app.util.LocationData
import com.openlauncher.app.util.TripRecorder

/**
 * "My car" widget: side profile of a Toyota Auris (E180 hatchback) drawn as vector
 * paths, with live GPS speed and the background trip distance. Wheels spin and road
 * markings scroll while moving; the animation loop only runs above walking speed so
 * a parked car costs no frames.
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

    val speedMps   = (location?.speedMps ?: 0f).coerceAtLeast(0f)
    val speed      = speedMps * if (isMetric) 3.6f else 2.237f
    val unitLabel  = if (isMetric) "KM/H" else "MPH"
    val distUnit   = if (isMetric) "km" else "mi"
    val tripDist   = trip.tripDistanceMeters / if (isMetric) 1000.0 else 1609.344

    val contentColor = if (isDayMode) Color(0xFF0E1A2B) else MaterialTheme.colorScheme.onBackground
    val subColor     = if (isDayMode) Color(0xFF5A6B80) else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.45f)
    val nameColor    = if (isDayMode) Color(0xFF1B4F8F) else accent

    // Distance-driven animation phase (metres travelled, visually scaled)
    var phase by remember { mutableFloatStateOf(0f) }
    val currentSpeed by rememberUpdatedState(speedMps)
    val moving = speedMps > 0.8f
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { t ->
                if (last != 0L) phase += currentSpeed * ((t - last) / 1_000_000_000f)
                last = t
            }
        }
    }

    Box(modifier = modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().align(Alignment.TopStart),
            verticalAlignment = Alignment.Top
        ) {
            Column(Modifier.weight(1f).padding(top = 2.dp)) {
                Text(
                    text = vehicleName.ifBlank { "MY CAR" }.uppercase(),
                    color = nameColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                    maxLines = 1
                )
                if (trip.tripDistanceMeters > 50 || trip.isRunning) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "TRIP %.1f %s".format(tripDist, distUnit),
                        color = subColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "%.0f".format(speed),
                    color = contentColor,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-1).sp,
                    lineHeight = 34.sp
                )
                Text(
                    text = unitLabel,
                    color = subColor,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.62f)
                .align(Alignment.BottomCenter)
        ) {
            drawAuris(phase, accent, isDayMode, moving)
        }
    }
}

// Car geometry in normalized units: x 0..1 = bumper to bumper (front faces right),
// y 0..GROUND with GROUND at the tyre contact patch. Proportions follow the E180
// hatchback: 4.33 m long, 1.46 m high, 2.60 m wheelbase.
private const val GROUND = 0.345f
private const val WHEEL_R = 0.073f
private const val REAR_WX = 0.195f
private const val FRONT_WX = 0.795f
private const val WHEEL_CY = GROUND - WHEEL_R

private fun DrawScope.drawAuris(phase: Float, accent: Color, day: Boolean, moving: Boolean) {
    // Fit the car (aspect 1 : GROUND) into the canvas, leaving room for the road
    val roadH = 6.dp.toPx()
    val scale = minOf(size.width * 0.96f, (size.height - roadH) / GROUND)
    val ox = (size.width - scale) / 2f
    val oy = size.height - roadH - GROUND * scale
    fun p(x: Float, y: Float) = Offset(ox + x * scale, oy + y * scale)

    val bodyStroke = if (day) Color(0xFF1B3B6F) else accent
    val bodyTop    = if (day) Color(0xFFFFFFFF) else accent.copy(alpha = 0.38f)
    val bodyBottom = if (day) Color(0xFFC9D8EC) else accent.copy(alpha = 0.06f)
    val glass      = if (day) Color(0xFF2B3E5A) else Color(0xFF000814)
    val tyre       = if (day) Color(0xFF1E2228) else Color(0xFF05080F)
    val rim        = if (day) Color(0xFF9AA8B8) else accent.copy(alpha = 0.85f)
    val roadColor  = if (day) Color(0xFF1B3B6F).copy(alpha = 0.25f) else accent.copy(alpha = 0.22f)

    // ── Road with scrolling dashes ─────────────────────────────────────────────
    val roadY = oy + GROUND * scale + 2.dp.toPx()
    drawLine(roadColor, Offset(0f, roadY), Offset(size.width, roadY), 1.dp.toPx())
    val dash = 18.dp.toPx(); val gap = 14.dp.toPx(); val period = dash + gap
    val shift = (phase * 6.dp.toPx()) % period
    var x = -shift
    while (x < size.width) {
        drawLine(
            roadColor.copy(alpha = roadColor.alpha * 1.6f),
            Offset(x, roadY + 3.dp.toPx()), Offset(x + dash, roadY + 3.dp.toPx()),
            2.dp.toPx(), cap = StrokeCap.Round
        )
        x += period
    }

    // Soft shadow under the car
    drawOval(
        color = Color.Black.copy(alpha = if (day) 0.18f else 0.55f),
        topLeft = p(0.03f, GROUND - 0.018f),
        size = androidx.compose.ui.geometry.Size(0.94f * scale, 0.03f * scale)
    )

    // ── Body ───────────────────────────────────────────────────────────────────
    val archR = WHEEL_R + 0.014f
    val body = Path().apply {
        moveTo(p(0.030f, 0.272f))
        // rear bumper and hatch
        cubicTo(p(0.008f, 0.262f), p(0.004f, 0.215f), p(0.008f, 0.185f))
        lineTo(p(0.014f, 0.125f))
        cubicTo(p(0.018f, 0.095f), p(0.030f, 0.070f), p(0.048f, 0.052f))
        // roof spoiler then roof line
        cubicTo(p(0.080f, 0.030f), p(0.140f, 0.020f), p(0.250f, 0.015f))
        cubicTo(p(0.360f, 0.010f), p(0.440f, 0.012f), p(0.500f, 0.024f))
        // windscreen
        cubicTo(p(0.560f, 0.040f), p(0.640f, 0.100f), p(0.690f, 0.128f))
        // bonnet
        cubicTo(p(0.780f, 0.150f), p(0.880f, 0.158f), p(0.950f, 0.172f))
        // nose and front bumper
        cubicTo(p(0.985f, 0.180f), p(0.995f, 0.205f), p(0.993f, 0.235f))
        cubicTo(p(0.992f, 0.262f), p(0.975f, 0.274f), p(0.950f, 0.276f))
        lineTo(p(FRONT_WX + archR, 0.276f))
        // front wheel arch
        arcTo(
            Rect(p(FRONT_WX - archR, WHEEL_CY - archR), p(FRONT_WX + archR, WHEEL_CY + archR)),
            0f, -180f, false
        )
        // sill
        lineTo(p(REAR_WX + archR, 0.278f))
        // rear wheel arch
        arcTo(
            Rect(p(REAR_WX - archR, WHEEL_CY - archR), p(REAR_WX + archR, WHEEL_CY + archR)),
            0f, -180f, false
        )
        close()
    }
    drawPath(body, Brush.verticalGradient(listOf(bodyTop, bodyBottom), startY = oy, endY = oy + GROUND * scale))
    if (!day) {
        // Neon glow: wide faint stroke under the crisp one
        drawPath(body, accent.copy(alpha = 0.18f), style = Stroke(6.dp.toPx(), join = StrokeJoin.Round))
    }
    drawPath(body, bodyStroke, style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round))

    // ── Glasshouse ─────────────────────────────────────────────────────────────
    val windows = Path().apply {
        moveTo(p(0.062f, 0.112f))
        cubicTo(p(0.070f, 0.080f), p(0.090f, 0.050f), p(0.130f, 0.040f))
        cubicTo(p(0.250f, 0.030f), p(0.400f, 0.028f), p(0.470f, 0.036f))
        cubicTo(p(0.520f, 0.044f), p(0.590f, 0.090f), p(0.640f, 0.122f))
        lineTo(p(0.075f, 0.124f))
        close()
    }
    drawPath(windows, glass.copy(alpha = if (day) 0.85f else 0.75f))
    drawPath(windows, bodyStroke.copy(alpha = 0.7f), style = Stroke(1.dp.toPx(), join = StrokeJoin.Round))
    // B and C pillars
    drawLine(bodyStroke, p(0.375f, 0.030f), p(0.385f, 0.124f), 3.dp.toPx())
    drawLine(bodyStroke, p(0.155f, 0.040f), p(0.175f, 0.124f), 4.dp.toPx())
    // Glass reflection
    drawLine(
        Color.White.copy(alpha = if (day) 0.35f else 0.18f),
        p(0.43f, 0.045f), p(0.52f, 0.110f), 2.dp.toPx(), cap = StrokeCap.Round
    )

    // ── Details: shoulder line, door seams, handles, mirror, lights ───────────
    val detail = bodyStroke.copy(alpha = 0.55f)
    drawLine(detail, p(0.040f, 0.150f), p(0.930f, 0.178f), 1.dp.toPx())
    drawLine(detail, p(0.385f, 0.124f), p(0.395f, 0.270f), 1.dp.toPx())
    drawLine(detail, p(0.640f, 0.128f), p(0.660f, 0.200f), 1.dp.toPx())
    drawLine(detail, p(0.310f, 0.165f), p(0.340f, 0.166f), 2.dp.toPx(), cap = StrokeCap.Round)
    drawLine(detail, p(0.560f, 0.170f), p(0.590f, 0.171f), 2.dp.toPx(), cap = StrokeCap.Round)
    drawPath(Path().apply {
        moveTo(p(0.610f, 0.110f)); lineTo(p(0.650f, 0.112f)); lineTo(p(0.640f, 0.132f)); lineTo(p(0.612f, 0.128f)); close()
    }, bodyStroke)
    // Headlight (accent glow) and tail light (red)
    val head = Path().apply {
        moveTo(p(0.905f, 0.168f)); lineTo(p(0.975f, 0.182f)); lineTo(p(0.965f, 0.200f)); lineTo(p(0.915f, 0.190f)); close()
    }
    if (!day) drawCircle(accent.copy(alpha = 0.25f), 0.03f * scale, p(0.96f, 0.188f))
    drawPath(head, if (day) Color(0xFFE8F1FF) else Color.White.copy(alpha = 0.9f))
    drawPath(head, bodyStroke, style = Stroke(1.dp.toPx()))
    val tail = Path().apply {
        moveTo(p(0.012f, 0.128f)); lineTo(p(0.060f, 0.135f)); lineTo(p(0.055f, 0.160f)); lineTo(p(0.010f, 0.158f)); close()
    }
    drawPath(tail, Color(0xFFE53935).copy(alpha = if (day) 0.9f else 0.85f))

    // ── Wheels ─────────────────────────────────────────────────────────────────
    val spin = phase * 55f
    for (wx in floatArrayOf(REAR_WX, FRONT_WX)) {
        val c = p(wx, WHEEL_CY)
        drawCircle(tyre, WHEEL_R * scale, c)
        drawCircle(rim.copy(alpha = 0.35f), WHEEL_R * 0.70f * scale, c)
        drawCircle(rim, WHEEL_R * 0.70f * scale, c, style = Stroke(1.4.dp.toPx()))
        rotate(spin, c) {
            for (i in 0 until 5) {
                rotate(i * 72f, c) {
                    drawLine(
                        rim, c, Offset(c.x, c.y - WHEEL_R * 0.66f * scale),
                        2.dp.toPx(), cap = StrokeCap.Round
                    )
                }
            }
        }
        drawCircle(rim, WHEEL_R * 0.14f * scale, c)
        if (moving && !day) drawCircle(accent.copy(alpha = 0.25f), WHEEL_R * scale, c, style = Stroke(1.dp.toPx()))
    }
}

private fun Path.moveTo(o: Offset) = moveTo(o.x, o.y)
private fun Path.lineTo(o: Offset) = lineTo(o.x, o.y)
private fun Path.cubicTo(a: Offset, b: Offset, c: Offset) = cubicTo(a.x, a.y, b.x, b.y, c.x, c.y)
