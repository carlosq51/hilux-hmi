package pe.hilux.hmi.vehicle

import android.content.Context
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart

/**
 * Junta todas las fuentes en un solo [VehicleState].
 *  - GPS del radio: velocidad, rumbo, altitud.
 *  - Celular: inclinación.
 *  - Motor (RPM, combustible, temperatura): simulado hasta tener OBD-II.
 */
class VehicleRepository(context: Context, phoneHost: String? = null) {
    private val gps = GpsSource(context).readings.onStart { emit(GpsReading()) }
    private val phone = PhoneLink(context, phoneHost).readings.onStart { emit(PhoneReading()) }
    // Sin reloj propio: el estado cambia solo cuando llega un dato (GPS o celular). Antes un "temblor" simulado
    // de RPM y temperatura obligaba a redibujar la pantalla todo el tiempo, aun estacionado.
    val state: Flow<VehicleState> = combine(gps, phone) { g, p ->
        val speed = if (g.fix) g.speedKmh else 0f
        VehicleState(
            speedKmh = speed,
            speedOrigin = if (g.fix) DataOrigin.GPS else DataOrigin.NONE,
            headingDeg = g.headingDeg,
            altitudeM = g.altitudeM,
            gpsSatellites = g.satellites,
            gpsFix = g.fix,
            pitchDeg = p.pitchDeg,
            rollDeg = p.rollDeg,
            tiltOrigin = if (p.connected) DataOrigin.PHONE else DataOrigin.NONE,
            phoneConnected = p.connected,
            rpm = simulatedRpm(speed),
            fuelPercent = 68f,
            coolantC = 88f,
            engineOrigin = DataOrigin.SIM,
        )
    }.distinctUntilChanged()

    /** RPM aproximada con cambios ficticios (solo para que el tablero se vea vivo). */
    private fun simulatedRpm(speedKmh: Float): Float {
        if (speedKmh < 1f) return 780f
        val kmhPer1000 = floatArrayOf(8f, 15f, 24f, 34f, 44f, 55f)
        val limits = floatArrayOf(15f, 30f, 50f, 70f, 95f, Float.MAX_VALUE)
        val gear = limits.indexOfFirst { speedKmh < it }
        return (speedKmh / kmhPer1000[gear] * 1000f).coerceIn(900f, 4200f)
    }
}
