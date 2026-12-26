package pe.hilux.hmi.vehicle

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

enum class WeatherKind { CLEAR, CLOUDY, RAIN, STORM, SNOW }

/** Lo que la escena necesita para ambientarse. */
data class Ambience(val kind: WeatherKind = WeatherKind.CLEAR, val night: Boolean = false)

/** Modos del selector: AUTO usa el clima real; el resto lo fuerza. */
enum class WeatherMode(val label: String, val ambience: Ambience?) {
    AUTO("Auto", null),
    SUN("Sol", Ambience(WeatherKind.CLEAR, false)),
    CLOUDY("Nublado", Ambience(WeatherKind.CLOUDY, false)),
    RAIN("Lluvia", Ambience(WeatherKind.RAIN, false)),
    STORM("Tormenta", Ambience(WeatherKind.STORM, false)),
    SNOW("Nieve", Ambience(WeatherKind.SNOW, false)),
    NIGHT("Noche", Ambience(WeatherKind.CLEAR, true));

    fun next() = entries[(ordinal + 1) % entries.size]
}

data class WeatherReport(val ambience: Ambience, val temperatureC: Float)

/**
 * Clima real con Open-Meteo (gratis, sin cuenta), usando la última posición del GPS del radio.
 * Se actualiza cada 15 minutos. Si no hay internet ni posición, usa la hora para día/noche.
 */
class WeatherSource(private val context: Context) {

    val reports: Flow<WeatherReport?> = flow {
        while (true) {
            emit(fetch())
            delay(15 * 60 * 1000L)
        }
    }.flowOn(Dispatchers.IO)

    @SuppressLint("MissingPermission")
    private fun fetch(): WeatherReport? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = runCatching {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        }.getOrNull() ?: return null
        return try {
            val url = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f&current=weather_code,is_day,temperature_2m",
                loc.latitude, loc.longitude,
            )
            val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }
            val current = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONObject("current")
            WeatherReport(
                Ambience(kindFromWmo(current.getInt("weather_code")), current.optInt("is_day", 1) == 0),
                current.optDouble("temperature_2m", Double.NaN).toFloat(),
            )
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /** Códigos WMO de Open-Meteo → tipo de clima. */
        fun kindFromWmo(code: Int) = when (code) {
            0, 1 -> WeatherKind.CLEAR
            2, 3, 45, 48 -> WeatherKind.CLOUDY
            in 51..67, in 80..82 -> WeatherKind.RAIN
            in 71..77, 85, 86 -> WeatherKind.SNOW
            in 95..99 -> WeatherKind.STORM
            else -> WeatherKind.CLOUDY
        }

        fun nightByClock(): Boolean {
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            return h < 6 || h >= 18
        }
    }
}
