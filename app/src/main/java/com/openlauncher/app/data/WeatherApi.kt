package com.openlauncher.app.data

import com.google.gson.annotations.SerializedName
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query

data class OpenMeteoResponse(
    @SerializedName("current_weather") val currentWeather: CurrentWeather?,
    @SerializedName("hourly")          val hourly: HourlyForecast? = null,
    @SerializedName("daily")           val daily: DailyForecast? = null
)

/** 7-day hourly forecast, cached on disk so the widget keeps working offline. */
data class HourlyForecast(
    @SerializedName("time")           val time: List<String> = emptyList(),   // local "yyyy-MM-ddTHH:mm"
    @SerializedName("temperature_2m") val temperature: List<Double?> = emptyList(),
    @SerializedName("weathercode")    val weathercode: List<Int?> = emptyList(),
    @SerializedName("is_day")         val isDay: List<Int?> = emptyList(),
    @SerializedName("windspeed_10m")  val windspeed: List<Double?> = emptyList()
)

data class DailyForecast(
    @SerializedName("time")               val time: List<String> = emptyList(), // local "yyyy-MM-dd"
    @SerializedName("temperature_2m_max") val max: List<Double?> = emptyList(),
    @SerializedName("temperature_2m_min") val min: List<Double?> = emptyList()
)

data class CurrentWeather(
    @SerializedName("temperature")  val temperature: Double,
    @SerializedName("windspeed")    val windspeed: Double,
    @SerializedName("weathercode")  val weathercode: Int,
    @SerializedName("is_day")       val isDay: Int
)

interface WeatherApiService {
    @GET("v1/forecast")
    suspend fun getForecast(
        @Query("latitude")         latitude: Double,
        @Query("longitude")        longitude: Double,
        @Query("current_weather")  currentWeather: Boolean = true,
        @Query("temperature_unit") temperatureUnit: String = "celsius",
        @Query("windspeed_unit")   windspeedUnit: String = "kmh",
        @Query("hourly")           hourly: String = "temperature_2m,weathercode,is_day,windspeed_10m",
        @Query("daily")            daily: String = "temperature_2m_max,temperature_2m_min",
        @Query("forecast_days")    forecastDays: Int = 7,
        @Query("timezone")         timezone: String = "auto"
    ): OpenMeteoResponse
}

object WeatherApi {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    val service: WeatherApiService = Retrofit.Builder()
        .baseUrl("https://api.open-meteo.com/")
        .client(client)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(WeatherApiService::class.java)
}
