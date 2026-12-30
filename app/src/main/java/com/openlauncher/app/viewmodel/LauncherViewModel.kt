package com.openlauncher.app.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings as AndroidSettings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.openlauncher.app.data.AppSettings
import com.openlauncher.app.data.DayNightMode
import com.openlauncher.app.data.DefaultShortcutIcon
import com.openlauncher.app.data.GRID_COLS
import com.openlauncher.app.data.GRID_ROWS
import com.openlauncher.app.data.SettingsRepository
import com.openlauncher.app.data.ShortcutConfig
import com.openlauncher.app.data.SoundPadConfig
import com.openlauncher.app.data.WeatherApi
import com.openlauncher.app.data.WeatherCache
import com.openlauncher.app.util.HzbhdShare
import com.openlauncher.app.data.activeWidgetIds
import com.openlauncher.app.data.computeWidgetMove
import com.openlauncher.app.data.defaultShortcuts
import com.openlauncher.app.util.SunriseSunset
import com.openlauncher.app.model.AppInfo
import com.openlauncher.app.model.NavDestination
import com.openlauncher.app.model.NowPlayingState
import com.openlauncher.app.model.WeatherState
import com.openlauncher.app.service.MediaListenerService
import com.openlauncher.app.util.LocationCompassManager
import com.openlauncher.app.util.LocationData
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class LauncherViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = SettingsRepository(application)
    private val locationMgr  = LocationCompassManager(application)

    // ── Settings ──────────────────────────────────────────────────────────────
    private val _settingsLoaded = MutableStateFlow(false)
    val settingsLoaded: StateFlow<Boolean> = _settingsLoaded

    val settings: StateFlow<AppSettings> = settingsRepo.settingsFlow
        .onEach { _settingsLoaded.value = true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    fun updateSettings(block: AppSettings.() -> AppSettings) {
        viewModelScope.launch { settingsRepo.updateSettings { it.block() } }
    }

    fun resetSettings() {
        viewModelScope.launch { settingsRepo.resetToDefaults() }
    }

    // ── Navigation ────────────────────────────────────────────────────────────
    private val _nav = MutableStateFlow(NavDestination.HOME)
    val nav: StateFlow<NavDestination> = _nav

    fun navigate(dest: NavDestination) { _nav.value = dest }

    /** Home key pressed while the launcher is already in front: leave any sub-screen or picker. */
    fun goHome() {
        _shortcutPickerSlot.value = null
        _appPickerTarget.value = null
        _nav.value = NavDestination.HOME
    }

    // ── Shortcut picker ───────────────────────────────────────────────────────
    private val _shortcutPickerSlot = MutableStateFlow<Int?>(null)
    val shortcutPickerSlot: StateFlow<Int?> = _shortcutPickerSlot

    fun startShortcutPicker(slot: Int) {
        _shortcutPickerSlot.value = slot
        _nav.value = NavDestination.APP_LIBRARY
    }

    fun assignShortcut(slot: Int, app: AppInfo) {
        updateSettings {
            copy(shortcuts = shortcuts.toMutableList().also { list ->
                while (list.size <= slot) list.add(ShortcutConfig())
                list[slot] = ShortcutConfig(packageName = app.packageName, label = app.appName)
            })
        }
        _shortcutPickerSlot.value = null
        _nav.value = NavDestination.HOME
    }

    fun removeShortcut(slot: Int) {
        updateSettings {
            copy(shortcuts = shortcuts.toMutableList().also { list ->
                if (slot in list.indices) {
                    list[slot] = defaultShortcuts().getOrNull(slot) ?: ShortcutConfig()
                }
            })
        }
    }

    fun reorderShortcut(from: Int, to: Int) {
        updateSettings {
            copy(shortcuts = shortcuts.toMutableList().also { list ->
                val item = list.removeAt(from)
                list.add(to.coerceIn(0, list.size), item)
            })
        }
    }

    fun setShortcutIcon(slot: Int, icon: DefaultShortcutIcon?) {
        updateSettings {
            copy(shortcuts = shortcuts.toMutableList().also { list ->
                if (slot in list.indices) list[slot] = list[slot].copy(customIconOverride = icon)
            })
        }
    }

    fun cancelShortcutPicker() {
        _shortcutPickerSlot.value = null
    }

    // ── CarPlay / Android Auto picker ─────────────────────────────────────────
    enum class AppPickerTarget { CARPLAY, ANDROID_AUTO, PIP, RADIO }

    private val _appPickerTarget = MutableStateFlow<AppPickerTarget?>(null)
    val carPlayPickerActive: StateFlow<Boolean> = MutableStateFlow(false) // kept for compat
    val appPickerTarget: StateFlow<AppPickerTarget?> = _appPickerTarget

    fun startCarPlayPicker() {
        _appPickerTarget.value = AppPickerTarget.CARPLAY
        _nav.value = NavDestination.APP_LIBRARY
    }

    fun startAndroidAutoPicker() {
        _appPickerTarget.value = AppPickerTarget.ANDROID_AUTO
        _nav.value = NavDestination.APP_LIBRARY
    }

    fun startPipPicker() {
        _appPickerTarget.value = AppPickerTarget.PIP
        _nav.value = NavDestination.APP_LIBRARY
    }

    fun startRadioPicker() {
        _appPickerTarget.value = AppPickerTarget.RADIO
        _nav.value = NavDestination.APP_LIBRARY
    }

    fun assignPickerApp(app: AppInfo) {
        when (_appPickerTarget.value) {
            AppPickerTarget.CARPLAY      -> updateSettings { copy(carPlayPackage = app.packageName) }
            AppPickerTarget.ANDROID_AUTO -> updateSettings { copy(androidAutoPackage = app.packageName) }
            AppPickerTarget.PIP          -> updateSettings { copy(pipAppPackage = app.packageName) }
            AppPickerTarget.RADIO        -> updateSettings { copy(radioPackage = app.packageName) }
            null -> {}
        }
        _appPickerTarget.value = null
        _nav.value = NavDestination.HOME
    }

    fun clearCarPlayApp()      { updateSettings { copy(carPlayPackage = "") } }
    fun clearAndroidAutoApp()  { updateSettings { copy(androidAutoPackage = "") } }
    fun clearPipApp()          { updateSettings { copy(pipAppPackage = "") } }
    fun clearRadioApp()        { updateSettings { copy(radioPackage = "") } }

    fun updateWidgetConfig(id: String, spanX: Int, spanY: Int) {
        updateSettings {
            val resized = widgetLayout.map { w ->
                if (w.id == id) w.copy(
                    spanX = spanX.coerceIn(1, GRID_COLS - w.gridX),
                    spanY = spanY.coerceIn(1, GRID_ROWS - w.gridY)
                ) else w
            }
            // Re-run collision resolution so enlarging a widget pushes neighbors
            // aside instead of stacking on top of them
            val activeIds = activeWidgetIds()
            val active    = resized.filter { it.enabled && it.id in activeIds }
            val inactive  = resized.filter { !it.enabled || it.id !in activeIds }
            val target    = active.find { it.id == id }
            copy(widgetLayout = if (target != null)
                computeWidgetMove(active, id, target.gridX, target.gridY) + inactive
            else resized)
        }
    }

    fun moveWidgetConfig(id: String, gridX: Int, gridY: Int) {
        updateSettings {
            val activeIds = activeWidgetIds()
            val active   = widgetLayout.filter { it.enabled && it.id in activeIds }
            val inactive = widgetLayout.filter { !it.enabled || it.id !in activeIds }
            copy(widgetLayout = computeWidgetMove(active, id, gridX, gridY) + inactive)
        }
    }

    fun addWidget(id: String) {
        updateSettings {
            val activeIds = activeWidgetIds()
            var layout    = widgetLayout
            var cell      = freeCellIn(layout, activeIds)

            // If grid is full, shrink the largest multi-cell widget by one span to make room
            if (cell == null) {
                val candidate = layout
                    .filter { it.enabled && it.id in activeIds && it.spanX * it.spanY > 1 }
                    .maxByOrNull { it.spanX * it.spanY }
                if (candidate != null) {
                    layout = layout.map { w ->
                        if (w.id == candidate.id)
                            if (w.spanY > 1) w.copy(spanY = w.spanY - 1) else w.copy(spanX = w.spanX - 1)
                        else w
                    }
                    cell = freeCellIn(layout, activeIds)
                }
            }

            val cell_ = cell ?: return@updateSettings this

            val withShow = when (id) {
                "CLOCK"       -> copy(showClock = true)
                "WEATHER"     -> copy(showWeather = true)
                "NOW_PLAYING" -> copy(showNowPlaying = true)
                "TELEMETRY"   -> copy(showTelemetry = true)
                "ALTIMETER"   -> copy(showAltimeter = true)
                "SPEEDOMETER" -> copy(showSpeedometer = true)
                "CAR"         -> copy(showCar = true)
                "TODAY"       -> copy(showToday = true)
                "VITALS"      -> copy(showVitals = true)
                "TRIP_TRACKER" -> copy(showTripTracker = true)
                "SOUNDBOARD"  -> copy(showSoundboard = true)
                else          -> this
            }
            val idx       = layout.indexOfFirst { it.id == id }
            val newLayout = if (idx >= 0) layout.toMutableList().also { list ->
                val w = list[idx]
                // Try to keep the widget's previous span; if no free area fits it,
                // fall back to 1×1 at the free cell so it can't overlap neighbors
                val area = if (w.spanX > 1 || w.spanY > 1) freeAreaIn(layout, activeIds, w.spanX, w.spanY) else null
                list[idx] = if (area != null)
                    w.copy(enabled = true, gridX = area.first, gridY = area.second)
                else
                    w.copy(enabled = true, gridX = cell_.first, gridY = cell_.second, spanX = 1, spanY = 1)
            } else {
                layout + com.openlauncher.app.data.WidgetConfig(id, cell_.first, cell_.second)
            }
            withShow.copy(widgetLayout = newLayout)
        }
    }

    fun removeWidget(id: String) {
        updateSettings {
            when (id) {
                "CLOCK"       -> copy(showClock = false)
                "WEATHER"     -> copy(showWeather = false)
                "NOW_PLAYING" -> copy(showNowPlaying = false)
                "TELEMETRY"   -> copy(showTelemetry = false)
                "ALTIMETER"   -> copy(showAltimeter = false)
                "SPEEDOMETER" -> copy(showSpeedometer = false)
                "CAR"         -> copy(showCar = false)
                "TODAY"       -> copy(showToday = false)
                "VITALS"      -> copy(showVitals = false)
                "TRIP_TRACKER" -> copy(showTripTracker = false)
                "SOUNDBOARD"  -> copy(showSoundboard = false)
                else          -> this
            }
        }
    }

    fun updateSoundboardPad(index: Int, pad: SoundPadConfig) {
        updateSettings {
            // Persisted lists from older versions may be shorter than the 6 pads
            // the widget displays — pad before assigning to avoid IndexOutOfBounds
            val padded = soundboardPads.toMutableList()
            while (padded.size <= index) padded.add(SoundPadConfig("+", synthType = ""))
            padded[index] = pad
            copy(soundboardPads = padded)
        }
    }

    private fun freeCellIn(
        layout: List<com.openlauncher.app.data.WidgetConfig>,
        activeIds: Set<String>
    ): Pair<Int, Int>? = freeAreaIn(layout, activeIds, 1, 1)

    private fun freeAreaIn(
        layout: List<com.openlauncher.app.data.WidgetConfig>,
        activeIds: Set<String>,
        spanX: Int,
        spanY: Int
    ): Pair<Int, Int>? {
        val occupied = buildSet<Pair<Int, Int>> {
            layout.filter { it.enabled && it.id in activeIds }.forEach { w ->
                for (dx in 0 until w.spanX) for (dy in 0 until w.spanY) add(w.gridX + dx to w.gridY + dy)
            }
        }
        for (row in 0 until GRID_ROWS) for (col in 0 until GRID_COLS) {
            if (col + spanX > GRID_COLS || row + spanY > GRID_ROWS) continue
            if ((0 until spanX).all { dx -> (0 until spanY).all { dy -> (col + dx to row + dy) !in occupied } })
                return col to row
        }
        return null
    }

    fun cancelCarPlayPicker() {
        _appPickerTarget.value = null
    }

    // ── Rearrange mode ────────────────────────────────────────────────────────
    private val _rearrangeMode = MutableStateFlow(false)
    val rearrangeMode: StateFlow<Boolean> = _rearrangeMode

    fun toggleRearrangeMode() { _rearrangeMode.value = !_rearrangeMode.value }
    fun exitRearrangeMode()   { _rearrangeMode.value = false }

    // ── Installed apps ────────────────────────────────────────────────────────
    private val _apps = MutableStateFlow<List<AppInfo>>(emptyList())
    val apps: StateFlow<List<AppInfo>> = _apps

    private val _appsLoading = MutableStateFlow(false)
    val appsLoading: StateFlow<Boolean> = _appsLoading

    // A reload asked for while one runs is queued, so a change is never missed
    private val appsLoadRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var appsReloadPending = false
    private var packageReceiver: android.content.BroadcastReceiver? = null
    private var appsReloadJob: kotlinx.coroutines.Job? = null

    /** Install / uninstall / update / enable / disable → refresh the app list. */
    private fun registerPackageReceiver() {
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                // One install fires several broadcasts; reload once they settle
                appsReloadJob?.cancel()
                appsReloadJob = viewModelScope.launch {
                    delay(700L)
                    loadInstalledApps()
                }
            }
        }
        getApplication<Application>().registerReceiver(r, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        packageReceiver = r
    }

    fun loadInstalledApps() {
        if (!appsLoadRunning.compareAndSet(false, true)) { appsReloadPending = true; return }
        viewModelScope.launch(Dispatchers.IO) {
          try {
            // Spinner only for the first load; later refreshes swap the list in place
            if (_apps.value.isEmpty()) _appsLoading.value = true
            val pm = getApplication<Application>().packageManager

            // Use getInstalledApplications — same source Android Settings uses,
            // catches apps with no launcher/ACTION_MAIN activity (e.g. CarPlay companions)
            _apps.value = pm.getInstalledApplications(0)
                .mapNotNull { appInfo ->
                    try {
                        val label = pm.getApplicationLabel(appInfo).toString()
                        if (label.isBlank()) return@mapNotNull null
                        AppInfo(
                            packageName = appInfo.packageName,
                            appName     = label,
                            icon        = pm.getApplicationIcon(appInfo),
                            isSystemApp = (appInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                        )
                    } catch (_: Exception) { null }
                }
                .distinctBy { it.packageName }
                .sortedBy { it.appName }
          } finally {
            _appsLoading.value = false
            appsLoadRunning.set(false)
            if (appsReloadPending) { appsReloadPending = false; loadInstalledApps() }
          }
        }
    }

    fun launchApp(packageName: String) {
        val app = getApplication<Application>()
        val pm  = app.packageManager
        // Try standard launch intent first; fall back to first ACTION_MAIN activity in package
        val intent = pm.getLaunchIntentForPackage(packageName)
            ?: pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).setPackage(packageName), 0
            ).firstOrNull()?.activityInfo?.let { ai ->
                Intent(Intent.ACTION_MAIN).apply {
                    setClassName(ai.packageName, ai.name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        intent?.let { app.startActivity(it) }
    }

    // ── Now Playing ───────────────────────────────────────────────────────────
    val nowPlaying: StateFlow<NowPlayingState?> = MediaListenerService.nowPlaying
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun playPause() { nowPlaying.value?.controller?.also { ctrl ->
        val state = ctrl.playbackState?.state
        if (state == android.media.session.PlaybackState.STATE_PLAYING)
            ctrl.transportControls?.pause()
        else
            ctrl.transportControls?.play()
    }}

    fun skipNext() { nowPlaying.value?.controller?.transportControls?.skipToNext() }
    fun skipPrev() { nowPlaying.value?.controller?.transportControls?.skipToPrevious() }

    // ── Weather ───────────────────────────────────────────────────────────────
    private val _weather = MutableStateFlow<WeatherState?>(null)
    val weather: StateFlow<WeatherState?> = _weather

    private val _weatherError = MutableStateFlow<String?>(null)
    val weatherError: StateFlow<String?> = _weatherError

    private var weatherJob: Job? = null
    @Volatile private var weatherOkMs = 0L
    @Volatile private var weatherTryMs = 0L
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var lastLiveWeatherMs = 0L

    /** Show the cached forecast for this hour unless a recent live reading is on screen. */
    private fun showCachedWeatherIfStale() {
        if (System.currentTimeMillis() - lastLiveWeatherMs < 45 * 60 * 1_000L) return
        val entry = WeatherCache.load(getApplication()) ?: return
        runCatching { WeatherCache.stateAt(entry) }.getOrNull()?.let { _weather.value = it }
    }

    fun fetchWeather(lat: Double, lon: Double, metric: Boolean, onResult: (Boolean) -> Unit = {}) {
        weatherJob?.cancel()
        weatherJob = viewModelScope.launch {
            try {
                // Always request celsius — the state stores celsius and the widget
                // converts for display, so requesting fahrenheit just round-tripped
                // the value through two lossy conversions
                val resp = WeatherApi.service.getForecast(lat, lon, temperatureUnit = "celsius")
                WeatherCache.save(getApplication(), lat, lon, resp)
                val (hi, lo) = runCatching { WeatherCache.todayHighLow(resp) }.getOrDefault(null to null)
                resp.currentWeather?.let { cw ->
                    lastLiveWeatherMs = System.currentTimeMillis()
                    _weather.value = WeatherState(
                        temperatureCelsius = cw.temperature,
                        weatherCode       = cw.weathercode,
                        windspeedKmh      = cw.windspeed,
                        isDay             = cw.isDay == 1,
                        highCelsius       = hi,
                        lowCelsius        = lo,
                        fetchedAtMs       = System.currentTimeMillis()
                    )
                }
                _weatherError.value = null
                onResult(true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _weatherError.value = e.message
                showCachedWeatherIfStale()
                onResult(false)
            }
        }
    }

    // ── Location & Compass ────────────────────────────────────────────────────
    val location: StateFlow<LocationData?> = locationMgr.location
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val compassBearing: StateFlow<Float> = locationMgr.bearing
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0f)

    // Re-evaluated every minute: a parked car produces no location updates
    // (minDistance filters), so AUTO mode must also flip on time alone.
    private val minuteTicker = flow { while (true) { emit(Unit); delay(60_000L) } }

    // Headlight input from the hzbhd MCU (null = unit doesn't report it)
    private val _carLights = MutableStateFlow<Boolean?>(null)

    // hzbhd tuner, mirrored while the radio is the active source
    private val _bhdRadio = MutableStateFlow<HardwareRadioState?>(null)

    // On wake the unit re-opens the last source's full-screen app (radio, USB player…)
    // on top of the launcher. Bring the home screen back once that has settled — the
    // audio keeps playing — but never over the reverse camera or a projection app.
    private val homeOnWakeSources = setOf(1, 2, 3, 4, 5, 6, 7, 18, 22, 24)
    private var wakeReceiver: android.content.BroadcastReceiver? = null
    // Armed at screen off; the first time the restored source covers home after
    // the next wake we come straight back (no fixed delay). A touch disarms it,
    // so the user opening an app from home is never undone.
    @Volatile private var wakeArmed = false
    @Volatile private var screenOnAtMs = 0L

    /** MainActivity.onPause: something covered home. */
    fun onHomeCovered() {
        if (!wakeArmed) return
        val app = getApplication<Application>()
        val pm = app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (!pm.isInteractive) return
        wakeArmed = false
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            bringHomeOverRestoredSource("covered", longArrayOf(250L))
        }
    }

    /** Any touch on home: the user is in control now. */
    fun onUserTouch() {
        if (wakeArmed && android.os.SystemClock.elapsedRealtime() - screenOnAtMs > 300L) wakeArmed = false
    }

    /** The unit restores the last source app (radio etc.) over home after a
     *  wake or a cold boot; bring home back over it unless reversing. */
    private suspend fun bringHomeOverRestoredSource(reason: String, waits: LongArray) {
        val app = getApplication<Application>()
        for (wait in waits) {
            delay(wait)
            val rev = HzbhdShare.reverseOn()
            val src = HzbhdShare.currentSourceId()
            android.util.Log.i("AurisWake", "$reason: reverse=$rev source=$src")
            if (rev != false) return // unknown or reversing: never cover the camera
            if (src != null && src !in homeOnWakeSources) return
            runCatching {
                app.startActivity(Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    setPackage(app.packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                })
            }.onFailure { android.util.Log.w("AurisWake", "home failed", it) }
        }
    }

    /** Cold boot: wait for the unit to restore its last source (it does so
     *  ~30 s after home first shows), then bring home over it once. */
    private suspend fun bringHomeAfterBootRestore() {
        while (android.os.SystemClock.elapsedRealtime() < 100_000L) {
            val src = HzbhdShare.currentSourceId()
            android.util.Log.i("AurisWake", "boot poll: source=$src")
            if (src != null && src > 0 && android.os.SystemClock.elapsedRealtime() >= 40_000L) {
                if (src in homeOnWakeSources) bringHomeOverRestoredSource("boot", longArrayOf(1_500L, 3_000L))
                return
            }
            delay(1_000L)
        }
    }

    private fun registerHomeOnWake() {
        if (wakeReceiver != null) return
        val app = getApplication<Application>()
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (i.action == Intent.ACTION_SCREEN_OFF) { wakeArmed = true; return }
                screenOnAtMs = now
                // Fallback for when the cover isn't seen (launcher not on top
                // at wake): check once after the source has surely settled.
                viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    delay(3_000L)
                    if (wakeArmed) {
                        wakeArmed = false
                        bringHomeOverRestoredSource("screen on", longArrayOf(0L))
                    }
                }
            }
        }
        app.registerReceiver(r, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF)
        })
        wakeReceiver = r
    }

    private fun startHzbhdPolling() = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        if (!HzbhdShare.available) return@launch
        // Headlights get their own fast loop (one cheap binder int) so the
        // day/night theme follows the light switch within ~0.4 s
        launch {
            while (true) {
                val l = HzbhdShare.headlightsOn()
                if (l != _carLights.value) {
                    android.util.Log.i("AurisTheme", "lights=$l")
                    _carLights.value = l
                    if (l != null) onLightsForBrightness(l)
                }
                delay(400L)
            }
        }
        var tick = 0
        while (true) {
            _bhdRadio.value = HzbhdShare.activeRadio()?.let { r ->
                val band = r.band.ifBlank { "FM" }
                if (r.presetIndex in 1..6 && r.freq.isNotBlank()) learnPreset(band, r.presetIndex, r.freq)
                HardwareRadioState(
                    band = band,
                    freq = r.freq.ifBlank { "—" },
                    stationName = r.psName.takeIf { it.isNotBlank() },
                    canTune = false,
                    presetIndex = r.presetIndex,
                    presetFreqs = (1..6).map { presetFreq(band, it) }
                )
            }
            tick++
            delay(1_500L)
        }
    }

    // ── Night dimming ─────────────────────────────────────────────────────────
    // Lights on: remember the day brightness, glide to the night one.
    // Lights off: remember the night brightness (the user may have changed it),
    // glide back to the day one. "dimmed" survives a restart, so a launcher
    // killed at night still restores the day level when the lights go off.
    private var dimJob: kotlinx.coroutines.Job? = null
    @Volatile private var dimRampTarget = -1

    private fun onLightsForBrightness(on: Boolean) {
        val ctx = getApplication<Application>()
        if (!android.provider.Settings.System.canWrite(ctx)) {
            android.util.Log.i("AurisTheme", "night dim skipped: no WRITE_SETTINGS"); return
        }
        val cr = ctx.contentResolver
        val key = android.provider.Settings.System.SCREEN_BRIGHTNESS
        val sp = ctx.getSharedPreferences("night_dim", Context.MODE_PRIVATE)
        // Mid-ramp the setting is an in-between value; count the ramp's goal
        val cur = if (dimJob?.isActive == true && dimRampTarget >= 0) dimRampTarget
                  else android.provider.Settings.System.getInt(cr, key, 102)
        val dimmed = sp.getBoolean("dimmed", false)
        val target = if (on) {
            if (dimmed) return
            sp.edit().putInt("day", cur).putBoolean("dimmed", true).apply()
            sp.getInt("night", (cur * 0.4f).toInt().coerceAtLeast(20))
        } else {
            if (!dimmed) return
            sp.edit().putInt("night", cur).putBoolean("dimmed", false).apply()
            sp.getInt("day", 102)
        }.coerceIn(10, 255)
        android.util.Log.i("AurisTheme", "brightness $cur -> $target (lights=$on)")
        dimJob?.cancel()
        dimRampTarget = target
        dimJob = viewModelScope.launch(Dispatchers.IO) {
            val from = android.provider.Settings.System.getInt(cr, key, cur)
            val steps = 12
            for (i in 1..steps) {
                val v = from + (target - from) * i / steps
                runCatching { android.provider.Settings.System.putInt(cr, key, v) }
                delay(50L)
            }
        }
    }

    private fun sunsetIsDay(loc: LocationData?): Boolean {
        // Before the first GPS fix use where the weather was last fetched,
        // so the theme doesn't sit in dark mode all morning in a garage
        val pos = loc?.let { it.latitude to it.longitude }
            ?: WeatherCache.load(getApplication())?.let { it.lat to it.lon }
        return if (pos != null) SunriseSunset.isDay(pos.first, pos.second)
        else java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) in 7..18
    }

    val isDayMode: StateFlow<Boolean> = combine(settings, locationMgr.location, minuteTicker, _carLights) { s, loc, _, lights ->
        when (s.dayNightMode) {
            DayNightMode.DARK   -> false
            DayNightMode.LIGHT  -> true
            DayNightMode.AUTO   -> sunsetIsDay(loc)
            // Follow the headlight switch; fall back to sunset on units without it
            DayNightMode.HEADLIGHTS -> lights?.let { !it } ?: sunsetIsDay(loc)
            DayNightMode.SYSTEM -> false // placeholder — overridden in MainActivity via isSystemInDarkTheme()
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun startLocationUpdates() = locationMgr.start()
    fun stopLocationUpdates()  = locationMgr.stop()

    // ── Connectivity ──────────────────────────────────────────────────────────
    private val _isWifi = MutableStateFlow(false)
    private val _isData = MutableStateFlow(false)
    val isWifi: StateFlow<Boolean> = _isWifi
    val isData: StateFlow<Boolean> = _isData

    fun refreshMedia() {
        MediaListenerService.requestRefresh()
    }

    // ── Radio ─────────────────────────────────────────────────────────────────
    // Android has no public FM tuner API (the Broadcast Radio HAL is @SystemApi),
    // so the radio widget mirrors the unit's real tuner through two backends:
    //   1. szchoiceway MCU units — Settings.Global JSON + canbus broadcasts.
    //      Full control: seek, band switching, direct frequency tuning.
    //   2. Any other unit — the vendor radio app's MediaSession. Frequency and
    //      station are parsed from session metadata; seek maps to skip next/prev
    //      (how steering-wheel keys drive these apps). No direct tuning.
    data class HardwareRadioState(
        val band: String,
        val freq: String,
        val stationName: String? = null,
        // Direct tuning + FM1/FM2/FM3/AM switching — vendor MCU backend only
        val canTune: Boolean = false,
        // hzbhd units: active preset (1..6, 0 = none) and the frequency learned
        // for each preset of this band (null = not seen yet)
        val presetIndex: Int = 0,
        val presetFreqs: List<String?>? = null
    ) {
        val display get() = "$band  $freq"
        val isAm    get() = band.equals("AM", ignoreCase = true)
    }

    private val _mcuRadio = MutableStateFlow<HardwareRadioState?>(null)

    private fun packageInstalled(pkg: String) = runCatching {
        getApplication<Application>().packageManager.getPackageInfo(pkg, 0)
    }.isSuccess

    private val hasSzchoicewayMcu: Boolean by lazy {
        packageInstalled("com.szchoiceway.radio") ||
        packageInstalled("com.szchoiceway.eventcenter") ||
        runCatching {
            AndroidSettings.Global.getString(
                getApplication<Application>().contentResolver, "SYS_MEDIA_INFO_JSON"
            ) != null
        }.getOrDefault(false)
    }

    private fun parseRadioJson(): HardwareRadioState? {
        return try {
            val json = AndroidSettings.Global.getString(
                getApplication<Application>().contentResolver, "SYS_MEDIA_INFO_JSON"
            ) ?: return null
            val title = org.json.JSONObject(json).optString("mediaTitle", "") // e.g. "FM1 90.10"
            if (title.isEmpty()) return null
            val parts = title.trim().split("\\s+".toRegex())
            if (parts.size < 2) return null
            HardwareRadioState(band = parts[0], freq = parts[1], canTune = true)
        } catch (e: Exception) {
            android.util.Log.e("RadioMcu", "parseRadioJson error", e)
            null
        }
    }

    private var radioObserver: ContentObserver? = null

    private fun startHardwareRadioObserver() {
        if (radioObserver != null) return
        _mcuRadio.value = parseRadioJson()
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                _mcuRadio.value = parseRadioJson()
            }
        }
        getApplication<Application>().contentResolver.registerContentObserver(
            AndroidSettings.Global.getUriFor("SYS_MEDIA_INFO_JSON"),
            false, observer
        )
        radioObserver = observer
    }

    // ── MediaSession radio backend (universal fallback) ───────────────────────

    private fun looksLikeRadioPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return "radio" in p || "fmradio" in p || "tuner" in p || p.endsWith(".fm") || ".fm." in p
    }

    private fun isRadioSessionPackage(pkg: String): Boolean {
        val assigned = settings.value.radioPackage
        return if (assigned.isNotEmpty()) pkg == assigned else looksLikeRadioPackage(pkg)
    }

    // Matches "FM1 90.10", "99.9 MHz", "FM 99.9 WXYZ", "1040 kHz", "99,9" …
    private val sessionFreqPattern =
        Regex("""(?:\b(FM\s?\d?|AM)\b)?\s*(\d{2,4}(?:[.,]\d{1,2})?)\s*(MHz|kHz)?""", RegexOption.IGNORE_CASE)

    private fun parseSessionRadio(np: NowPlayingState): HardwareRadioState? {
        val pkg = np.controller?.packageName ?: return null
        if (!isRadioSessionPackage(pkg)) return null

        val text = listOf(np.title, np.artist)
            .filter { it.isNotBlank() && it != "Unknown" }
            .joinToString("  ")
        val match   = sessionFreqPattern.find(text)
        val rawFreq = match?.groupValues?.get(2)?.replace(',', '.')?.takeIf { it.isNotEmpty() }
        val freqVal = rawFreq?.toFloatOrNull()
        val explicitBand = match?.groupValues?.get(1)?.replace(" ", "")?.uppercase().orEmpty()
        val band = when {
            explicitBand.isNotEmpty()                 -> explicitBand
            freqVal != null && freqVal in 520f..1710f -> "AM"
            else                                      -> "FM"
        }
        // Whatever isn't the frequency is the station / RDS text
        val station = (if (match != null) text.replace(match.value, "") else text)
            .trim(' ', '-', '|', '/', '•')
            .takeIf { it.isNotBlank() }
        return HardwareRadioState(band = band, freq = rawFreq ?: "—", stationName = station, canTune = false)
    }

    // MCU backend wins when present; otherwise mirror the radio app's session
    val hardwareRadio: StateFlow<HardwareRadioState?> =
        combine(_mcuRadio, _bhdRadio, nowPlaying, settings) { mcu, bhd, np, _ ->
            mcu ?: bhd ?: np?.let { parseSessionRadio(it) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun radioSessionController() = nowPlaying.value?.controller?.takeIf { c ->
        c.packageName?.let { isRadioSessionPackage(it) } == true
    }

    // Send a radio keyCode to the MCU via the EventService broadcast channel.
    // Permission com.szchoiceway.permission.broadcast (prot=normal) is required and declared.
    // keyCodes: 15=seek_up, 14=seek_down, 30=fm_cycle, 31=am
    private fun sendMcuByteArray(bytes: ByteArray) {
        runCatching {
            val intent = Intent("com.szchoiceway.eventcenter.EventUtils.ACTION_MCU_CMD_EVENT").apply {
                putExtra("EventUtils.MCU_CMD_DATA", bytes)
            }
            getApplication<Application>().sendBroadcast(intent)
        }
    }

    private fun sendMcuBytes(vararg bytes: Byte) = sendMcuByteArray(bytes)

    // Tune to a specific frequency.
    // Canbus frame: 0x5a 0xa5 0x0d [0x91 bandByte bank(2) zeros... freqAscii] checksum
    // Checksum = low byte of sum of all preceding bytes.
    // Wrapped with 0x0d 0x08 sub-command prefix for MCU_CMD_DATA.
    fun radioTune(band: String, freqMhz: Float) {
        if (!hasSzchoicewayMcu) return // direct tuning is MCU-only
        val bandByte  = when (band) { "FM3" -> 0x03.toByte(); "AM" -> 0x04.toByte(); else -> 0x01.toByte() }
        val bankStr   = if (band == "FM2") "02" else "01"
        val freqStr   = if (band == "AM") String.format(java.util.Locale.US, "%.0f", freqMhz) else String.format(java.util.Locale.US, "%.1f", freqMhz)
        val padding   = 9 - freqStr.length
        val header    = byteArrayOf(0x5a.toByte(), 0xa5.toByte(), 0x0d.toByte())
        val data      = byteArrayOf(0x91.toByte(), bandByte,
                            bankStr[0].code.toByte(), bankStr[1].code.toByte()) +
                        ByteArray(padding) +
                        freqStr.map { it.code.toByte() }.toByteArray()
        val frame     = header + data
        val checksum  = (frame.sumOf { it.toInt() and 0xFF } and 0xFF).toByte()
        val finalPayload = byteArrayOf(0x0d.toByte(), 0x08.toByte()) + frame + byteArrayOf(checksum)
        sendMcuByteArray(finalPayload)
    }

    private val mcuActive get() = _mcuRadio.value != null

    // Seek routes to the MCU when that backend is live, otherwise to the radio
    // app's MediaSession — skip next/prev is how these apps expose seek.
    // Preset frequencies as the radio reports them (presetIndex + freq); the
    // tuner's own list isn't shared, so we learn it as presets get played.
    private val presetPrefs by lazy {
        getApplication<Application>().getSharedPreferences("radio_presets", Context.MODE_PRIVATE)
    }
    private fun presetFreq(band: String, n: Int): String? = presetPrefs.getString("$band.$n", null)
    private fun learnPreset(band: String, n: Int, freq: String) {
        if (presetFreq(band, n) != freq) presetPrefs.edit().putString("$band.$n", freq).apply()
    }

    /** Recall preset [n] (1..6) on the unit's tuner, like the panel number keys. */
    fun radioPreset(n: Int) {
        if (n !in 1..6) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) { HzbhdShare.sendKey(HzbhdShare.K_1 + n - 1) }
    }

    fun radioSeekUp()   = radioSeek(up = true)
    fun radioSeekDown() = radioSeek(up = false)

    private fun radioSeek(up: Boolean) {
        when {
            mcuActive -> sendMcuBytes(0x02, if (up) 0x0f else 0x0e)
            // hzbhd units: press the same key the panel/steering wheel sends
            _bhdRadio.value != null -> viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                HzbhdShare.sendKey(if (up) HzbhdShare.K_SEEK_UP else HzbhdShare.K_SEEK_DOWN)
            }
            else -> radioSessionController()?.transportControls?.let { if (up) it.skipToNext() else it.skipToPrevious() }
        }
    }
    // Band switching and direct tuning only exist on the MCU backend
    fun radioCycleFm()  { if (mcuActive) sendMcuBytes(0x02, 0x1e) }
    fun radioSwitchAm() { if (mcuActive) sendMcuBytes(0x02, 0x1f) }
    fun radioStart()    { sendMcuBytes(0x01, 0x01) }
    fun radioStop()     { sendMcuBytes(0x01, 0x63) }

    fun stopHardwareRadioApp() {
        if (mcuActive) radioStop()
        else radioSessionController()?.transportControls?.pause()
    }

    fun launchHardwareRadioApp() {
        if (hasSzchoicewayMcu) radioStart()
        val pkg = settings.value.radioPackage.ifEmpty {
            when {
                hasSzchoicewayMcu -> "com.szchoiceway.radio"
                else              -> radioSessionController()?.packageName ?: ""
            }
        }
        if (pkg.isNotEmpty()) {
            runCatching {
                val intent = getApplication<Application>().packageManager
                    .getLaunchIntentForPackage(pkg)
                    ?: Intent(Intent.ACTION_MAIN).apply {
                        `package` = pkg
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                getApplication<Application>().startActivity(intent)
            }
        }
        // Resume playback if the session is just paused
        radioSessionController()?.transportControls?.play()
    }

    fun refreshConnectivity() {
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            _isWifi.value = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            _isData.value = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        } else {
            // activeNetwork requires API 23 — legacy path for Android 5.x head units
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo
            @Suppress("DEPRECATION")
            val connected = info?.isConnected == true
            @Suppress("DEPRECATION")
            val type = info?.type
            _isWifi.value = connected && type == ConnectivityManager.TYPE_WIFI
            _isData.value = connected && type == ConnectivityManager.TYPE_MOBILE
        }
    }

    override fun onCleared() {
        super.onCleared()
        locationMgr.stop()
        radioObserver?.let { getApplication<Application>().contentResolver.unregisterContentObserver(it) }
        radioObserver = null
        wakeReceiver?.let { runCatching { getApplication<Application>().unregisterReceiver(it) } }
        wakeReceiver = null
        packageReceiver?.let { runCatching { getApplication<Application>().unregisterReceiver(it) } }
        packageReceiver = null
        netCallback?.let {
            val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            runCatching { cm.unregisterNetworkCallback(it) }
        }
        netCallback = null
    }

    init {
        loadInstalledApps()
        registerPackageReceiver()
        refreshConnectivity()
        if (hasSzchoicewayMcu) startHardwareRadioObserver()
        startHzbhdPolling()
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ok = HzbhdShare.available
            android.util.Log.i("AurisWake", "hzbhd available=$ok")
            if (ok) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { registerHomeOnWake() }
            // Cold boot: the radio is restored ~30 s after home first shows.
            if (ok && android.os.SystemClock.elapsedRealtime() < 90_000L) bringHomeAfterBootRestore()
        }
        // Weather: show the offline cache straight away, then fetch on the first
        // location fix (or the cached position before GPS locks) every 30 minutes.
        // Failed fetches retry after 5 minutes and fall back to the cached forecast,
        // which the minute ticker also rolls forward hour by hour while offline.
        showCachedWeatherIfStale()
        registerNetworkWeatherTrigger()
        viewModelScope.launch {
            merge(
                locationMgr.location.filterNotNull().map { it.latitude to it.longitude },
                minuteTicker.mapNotNull {
                    locationMgr.location.value?.let { it.latitude to it.longitude }
                        ?: WeatherCache.load(getApplication())?.let { it.lat to it.lon }
                }
            ).collect { (lat, lon) ->
                showCachedWeatherIfStale()
                val now = System.currentTimeMillis()
                if (now - weatherOkMs >= 30 * 60 * 1_000L && now - weatherTryMs >= 5 * 60 * 1_000L) {
                    fetchWeatherNow(lat, lon)
                }
            }
        }
    }

    private fun fetchWeatherNow(lat: Double, lon: Double) {
        weatherTryMs = System.currentTimeMillis()
        fetchWeather(lat, lon, settings.value.unitSystem.name == "METRIC") { ok ->
            if (ok) weatherOkMs = System.currentTimeMillis()
        }
    }

    /** Internet often appears only later (phone hotspot, Wi-Fi at home): fetch
     *  the weather as soon as a network is validated instead of waiting for the
     *  next 30-minute slot. */
    private fun registerNetworkWeatherTrigger() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var validated = false
            override fun onCapabilitiesChanged(network: android.net.Network, caps: NetworkCapabilities) {
                val ok = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (ok && !validated) viewModelScope.launch {
                    refreshConnectivity()
                    // Skip if a live forecast arrived in the last 10 minutes
                    if (System.currentTimeMillis() - weatherOkMs < 10 * 60 * 1_000L) return@launch
                    val pos = locationMgr.location.value?.let { it.latitude to it.longitude }
                        ?: WeatherCache.load(getApplication())?.let { it.lat to it.lon }
                        ?: return@launch
                    fetchWeatherNow(pos.first, pos.second)
                }
                validated = ok
            }
            override fun onLost(network: android.net.Network) {
                validated = false
                viewModelScope.launch { refreshConnectivity() }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { netCallback = cb }
    }
}
