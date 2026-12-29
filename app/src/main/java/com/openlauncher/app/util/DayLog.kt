package com.openlauncher.app.util

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DayStats(
    val day: String = "",            // yyyy-MM-dd the counters belong to
    val distanceMeters: Double = 0.0,
    val driveSeconds: Long = 0L,
    val firstMoveAtMs: Long = 0L     // wall clock of the first movement today
)

/**
 * Today's distance and drive time, counted always (not only while a trip is
 * recording) and reset at midnight. Ticked once a second by [TripService],
 * which keeps running while the TODAY widget is on the home screen.
 */
object DayLog {
    private const val PREFS = "day_log"
    private val _state = MutableStateFlow(DayStats())
    val state: StateFlow<DayStats> = _state
    private var loaded = false

    /** True while the TODAY widget wants the service to keep counting. */
    @Volatile var active = false

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val s = DayStats(
            day            = p.getString("day", "") ?: "",
            distanceMeters = java.lang.Double.longBitsToDouble(p.getLong("dist", 0L)),
            driveSeconds   = p.getLong("drive", 0L),
            firstMoveAtMs  = p.getLong("first", 0L)
        )
        _state.value = if (s.day == today()) s else DayStats(day = today())
    }

    internal fun save(ctx: Context) {
        val s = _state.value
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("day", s.day)
            .putLong("dist", java.lang.Double.doubleToRawLongBits(s.distanceMeters))
            .putLong("drive", s.driveSeconds)
            .putLong("first", s.firstMoveAtMs)
            .apply()
    }

    /** Starts (or keeps) the counting service; call while the widget is shown. */
    fun ensureRunning(ctx: Context) {
        load(ctx)
        active = true
        TripService.start(ctx.applicationContext)
    }

    internal fun tick(speedMps: Float, dtSeconds: Double) {
        var s = _state.value
        val d = today()
        if (s.day != d) s = DayStats(day = d)          // midnight rollover
        if (speedMps > 0.5f) s = s.copy(
            distanceMeters = s.distanceMeters + speedMps * dtSeconds,
            driveSeconds   = s.driveSeconds + 1,
            firstMoveAtMs  = if (s.firstMoveAtMs == 0L) System.currentTimeMillis() else s.firstMoveAtMs
        )
        _state.value = s
    }
}
