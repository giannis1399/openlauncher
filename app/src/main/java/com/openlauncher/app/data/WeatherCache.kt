package com.openlauncher.app.data

import android.content.Context
import com.google.gson.Gson
import com.openlauncher.app.model.WeatherState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists the last Open-Meteo 7-day forecast so the weather widget still shows the
 * expected conditions for the current hour with no internet (head units are often
 * offline). Also remembers where it was fetched, which lets the launcher refresh the
 * weather — and pick day/night colours — before the first GPS fix.
 */
object WeatherCache {
    private const val PREFS = "weather_cache"
    private val gson = Gson()

    data class Entry(
        val fetchedAtMs: Long,
        val lat: Double,
        val lon: Double,
        val response: OpenMeteoResponse
    )

    fun save(ctx: Context, lat: Double, lon: Double, resp: OpenMeteoResponse) {
        if (resp.hourly == null || resp.hourly.time.isEmpty()) return
        val entry = Entry(System.currentTimeMillis(), lat, lon, resp)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("entry", gson.toJson(entry))
            .apply()
    }

    fun load(ctx: Context): Entry? = runCatching {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("entry", null)
            ?.let { gson.fromJson(it, Entry::class.java) }
    }.getOrNull()

    /** Forecast for the current local hour, or null when the cache does not cover it. */
    fun stateAt(entry: Entry, now: Date = Date()): WeatherState? {
        val h = entry.response.hourly ?: return null
        val hourKey = SimpleDateFormat("yyyy-MM-dd'T'HH:00", Locale.US).format(now)
        val i = h.time.indexOf(hourKey)
        if (i < 0) return null
        val temp = h.temperature.getOrNull(i) ?: return null
        val code = h.weathercode.getOrNull(i) ?: return null

        val dayKey = hourKey.substring(0, 10)
        val d = entry.response.daily
        val di = d?.time?.indexOf(dayKey) ?: -1
        return WeatherState(
            temperatureCelsius = temp,
            weatherCode        = code,
            windspeedKmh       = h.windspeed.getOrNull(i) ?: 0.0,
            isDay              = (h.isDay.getOrNull(i) ?: 1) == 1,
            highCelsius        = if (di >= 0) d?.max?.getOrNull(di) else null,
            lowCelsius         = if (di >= 0) d?.min?.getOrNull(di) else null,
            fromCache          = true,
            fetchedAtMs        = entry.fetchedAtMs
        )
    }

    /** Today's high/low from a fresh response, for the live state. */
    fun todayHighLow(resp: OpenMeteoResponse, now: Date = Date()): Pair<Double?, Double?> {
        val d = resp.daily ?: return null to null
        val key = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
        val i = d.time.indexOf(key).takeIf { it >= 0 } ?: 0
        return d.max.getOrNull(i) to d.min.getOrNull(i)
    }
}
