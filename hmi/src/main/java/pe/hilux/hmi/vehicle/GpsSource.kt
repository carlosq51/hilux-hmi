package pe.hilux.hmi.vehicle

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll

/** GPS propio del radio (verificado: tiene receptor GNSS). Velocidad, rumbo y altitud a 1 Hz. */
class GpsSource(private val context: Context) {

    val readings: Flow<GpsReading> = flow {
        // Espera a que el usuario conceda el permiso de ubicación.
        while (!hasPermission()) {
            emit(GpsReading())
            delay(2000)
        }
        emitAll(updates())
    }

    private fun hasPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun updates(): Flow<GpsReading> = callbackFlow {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        var satellites = 0
        var last = GpsReading()

        val gnss = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                satellites = (0 until status.satelliteCount).count { status.usedInFix(it) }
                last = last.copy(satellites = satellites)
                trySend(last)
            }
            override fun onStopped() {
                last = last.copy(fix = false)
                trySend(last)
            }
        }
        val listener = LocationListener { loc ->
            last = GpsReading(
                fix = true,
                // Bajo ~3 km/h el GPS "deriva": se muestra 0 para que no tiemble en un semáforo.
                speedKmh = if (loc.hasSpeed()) (loc.speed * 3.6f).let { if (it < 3f) 0f else it } else 0f,
                headingDeg = if (loc.hasBearing()) loc.bearing else last.headingDeg,
                altitudeM = if (loc.hasAltitude()) loc.altitude.toFloat() else last.altitudeM,
                satellites = satellites,
            )
            trySend(last)
        }

        lm.registerGnssStatusCallback(gnss, android.os.Handler(Looper.getMainLooper()))
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
        lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let {
            last = last.copy(altitudeM = it.altitude.toFloat(), headingDeg = it.bearing)
            trySend(last)
        }
        awaitClose {
            lm.removeUpdates(listener)
            lm.unregisterGnssStatusCallback(gnss)
        }
    }
}
