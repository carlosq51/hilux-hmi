package pe.hilux.hmi.vehicle

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.resume

enum class WeatherKind { CLEAR, CLOUDY, RAIN, STORM, SNOW }

/** Lo que la escena necesita para ambientarse. */
data class Ambience(val kind: WeatherKind = WeatherKind.CLEAR, val night: Boolean = false)

/**
 * Modos del selector: AUTO usa el clima real; el resto fuerza el tipo de clima.
 * El día/noche sigue siendo el real (lluvia de noche = lluvia + noche), salvo NIGHT que la fuerza.
 */
enum class WeatherMode(val label: String, val kind: WeatherKind?, val forceNight: Boolean = false) {
    AUTO("Auto", null),
    SUN("Despejado", WeatherKind.CLEAR),
    CLOUDY("Nublado", WeatherKind.CLOUDY),
    RAIN("Lluvia", WeatherKind.RAIN),
    STORM("Tormenta", WeatherKind.STORM),
    SNOW("Nieve", WeatherKind.SNOW),
    NIGHT("Noche", WeatherKind.CLEAR, forceNight = true);

    fun next() = entries[(ordinal + 1) % entries.size]
}

/** [landscape] sale de la ubicación y la altitud del punto (null si Open-Meteo no la dio). */
data class WeatherReport(val ambience: Ambience, val temperatureC: Float, val landscape: Landscape? = null)

/**
 * Clima real con Open-Meteo (gratis, sin cuenta), usando la posición del GPS/red.
 * Cada 15 minutos si todo va bien; cada minuto mientras no haya ubicación o internet.
 */
class WeatherSource(private val context: Context) {

    val reports: Flow<WeatherReport?> = flow {
        var last: WeatherReport? = null
        while (true) {
            val r = fetch()
            if (r != null) last = r
            emit(last)
            delay(if (r != null) 15 * 60 * 1000L else 60 * 1000L)
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun fetch(): WeatherReport? {
        val loc = location() ?: return null
        return try {
            val url = String.format(
                Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f" +
                    "&current=weather_code,is_day,temperature_2m,precipitation,rain,showers",
                loc.latitude, loc.longitude,
            )
            val conn = (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 8000; readTimeout = 8000 }
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val current = json.getJSONObject("current")
            val elevation = json.optDouble("elevation", Double.NaN)
            var kind = kindFromWmo(current.getInt("weather_code"))
            // La garúa suele venir como "nublado": si el modelo marca precipitación, es lluvia.
            val wet = current.optDouble("precipitation", 0.0) + current.optDouble("rain", 0.0) + current.optDouble("showers", 0.0)
            if (wet > 0.0 && (kind == WeatherKind.CLEAR || kind == WeatherKind.CLOUDY)) kind = WeatherKind.RAIN
            WeatherReport(
                Ambience(kind, current.optInt("is_day", 1) == 0),
                current.optDouble("temperature_2m", Double.NaN).toFloat(),
                if (elevation.isNaN()) null else Terrain.classify(loc.latitude, loc.longitude, elevation),
            )
        } catch (_: Exception) {
            null
        }
    }

    /** Última posición conocida de cualquier proveedor; si no hay, pide una nueva (máx. 20 s). */
    @SuppressLint("MissingPermission")
    private suspend fun location(): Location? {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val known = runCatching {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        }.getOrNull()
        if (known != null) return known
        val provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) } ?: return null
        return withContext(Dispatchers.Main) {
            withTimeoutOrNull(20_000) {
                suspendCancellableCoroutine { cont ->
                    val listener = object : LocationListener {
                        override fun onLocationChanged(l: Location) {
                            lm.removeUpdates(this)
                            if (cont.isActive) cont.resume(l)
                        }
                        @Deprecated("API antigua") override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) {}
                        override fun onProviderEnabled(p: String) {}
                        override fun onProviderDisabled(p: String) {}
                    }
                    try {
                        lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume(null)
                    }
                    cont.invokeOnCancellation { lm.removeUpdates(listener) }
                }
            }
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
