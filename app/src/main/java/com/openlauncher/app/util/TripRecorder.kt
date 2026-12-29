package com.openlauncher.app.util

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class TripState(
    val isRunning: Boolean = false,
    val driveTimeSeconds: Long = 0L,
    val idleTimeSeconds: Long = 0L,
    val totalSpeedSum: Double = 0.0,
    val movingSecondsCount: Long = 0L,
    val tripDistanceMeters: Double = 0.0
)

/**
 * Trip state that lives outside the home screen, so a trip keeps counting while
 * Android Auto or navigation covers the launcher. Recording runs in [TripService]
 * (a foreground service, which Android requires for steady GPS in the background)
 * and the state is saved to SharedPreferences so it survives a launcher restart.
 */
object TripRecorder {
    private const val PREFS = "trip_recorder"
    private val _state = MutableStateFlow(TripState())
    val state: StateFlow<TripState> = _state
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _state.value = TripState(
            isRunning          = p.getBoolean("running", false),
            driveTimeSeconds   = p.getLong("drive", 0L),
            idleTimeSeconds    = p.getLong("idle", 0L),
            totalSpeedSum      = java.lang.Double.longBitsToDouble(p.getLong("speedSum", 0L)),
            movingSecondsCount = p.getLong("moving", 0L),
            tripDistanceMeters = java.lang.Double.longBitsToDouble(p.getLong("dist", 0L))
        )
        // A trip that was running when the process died continues.
        if (_state.value.isRunning) TripService.start(ctx)
    }

    internal fun save(ctx: Context) {
        val s = _state.value
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("running", s.isRunning)
            .putLong("drive", s.driveTimeSeconds)
            .putLong("idle", s.idleTimeSeconds)
            .putLong("speedSum", java.lang.Double.doubleToRawLongBits(s.totalSpeedSum))
            .putLong("moving", s.movingSecondsCount)
            .putLong("dist", java.lang.Double.doubleToRawLongBits(s.tripDistanceMeters))
            .apply()
    }

    fun toggle(ctx: Context) {
        val app = ctx.applicationContext
        val running = !_state.value.isRunning
        _state.value = _state.value.copy(isRunning = running)
        save(app)
        // The service also feeds DayLog; keep it while the TODAY widget needs it
        if (running) TripService.start(app) else if (!DayLog.active) TripService.stop(app)
    }

    fun reset(ctx: Context) {
        if (_state.value.isRunning) return
        _state.value = TripState()
        save(ctx.applicationContext)
    }

    /** One tick of [dtSeconds] at [speedMps]; mirrors the original widget's accounting. */
    internal fun tick(speedMps: Float, dtSeconds: Double) {
        val s = _state.value
        if (!s.isRunning) return
        _state.value = if (speedMps > 0.5f) s.copy(
            driveTimeSeconds   = s.driveTimeSeconds + 1,
            totalSpeedSum      = s.totalSpeedSum + speedMps,
            movingSecondsCount = s.movingSecondsCount + 1,
            tripDistanceMeters = s.tripDistanceMeters + speedMps * dtSeconds
        ) else s.copy(idleTimeSeconds = s.idleTimeSeconds + 1)
    }
}

class TripService : Service() {
    companion object {
        private const val CHANNEL = "trip"
        private const val NOTIF_ID = 4711
        private const val FIX_MAX_AGE_MS = 5_000L

        fun start(ctx: Context) {
            val i = Intent(ctx, TripService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, TripService::class.java)) }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lm: LocationManager? = null
    private var lastSpeed = 0f
    private var lastFixAt = 0L
    private var lastTickAt = 0L
    private var ticksSinceSave = 0

    private val listener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            lastSpeed = if (loc.hasSpeed()) loc.speed else 0f
            lastFixAt = SystemClock.elapsedRealtime()
        }
        // Required on API < 30 (they are abstract there): see the 0.0.4 crash.
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val dt = ((now - lastTickAt) / 1000.0).coerceIn(0.0, 5.0)
            lastTickAt = now
            // A stale fix (GPS lost, tunnel) counts as stopped instead of
            // repeating the last speed forever.
            val speed = if (now - lastFixAt <= FIX_MAX_AGE_MS) lastSpeed else 0f
            TripRecorder.tick(speed, dt)
            DayLog.tick(speed, dt)
            if (++ticksSinceSave >= 15) {
                ticksSinceSave = 0
                TripRecorder.save(this@TripService)
                DayLog.save(this@TripService)
            }
            if (TripRecorder.state.value.isRunning || DayLog.active) handler.postDelayed(this, 1000) else stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onCreate() {
        super.onCreate()
        TripRecorder.load(this)
        DayLog.load(this)
        startForeground(NOTIF_ID, buildNotification())
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            lm?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
        } catch (_: Exception) { /* no permission or no GPS: trip counts idle time only */ }
        lastTickAt = SystemClock.elapsedRealtime()
        handler.postDelayed(tickRunnable, 1000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        try { lm?.removeUpdates(listener) } catch (_: Exception) {}
        TripRecorder.save(this)
        DayLog.save(this)
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Trip tracker", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
                else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("Auris launcher")
            .setContentText("Counting today's distance and drive time")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }
}
