package pe.hilux.hmi.vehicle

import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlin.math.sin

/**
 * Junta todas las fuentes en un solo [VehicleState].
 *  - GPS del radio: velocidad, rumbo, altitud.
 *  - Celular: inclinación.
 *  - Motor (RPM, combustible, temperatura): simulado hasta tener OBD-II.
 */
class VehicleRepository(context: Context, phoneHost: String? = null) {
    private val gps = GpsSource(context).readings.onStart { emit(GpsReading()) }
    private val phone = PhoneLink(context, phoneHost).readings.onStart { emit(PhoneReading()) }
    private val ticker = flow { var t = 0L; while (true) { emit(t++); delay(100) } }

    val state: Flow<VehicleState> = combine(gps, phone, ticker) { g, p, tick ->
        val t = tick / 10.0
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
            rpm = simulatedRpm(speed) + (40 * sin(t * 3)).toFloat(),
            fuelPercent = 68f,
            coolantC = 88f + (sin(t / 20)).toFloat(),
            engineOrigin = DataOrigin.SIM,
        )
    }

    /** RPM aproximada con cambios ficticios (solo para que el tablero se vea vivo). */
    private fun simulatedRpm(speedKmh: Float): Float {
        if (speedKmh < 1f) return 780f
        val kmhPer1000 = floatArrayOf(8f, 15f, 24f, 34f, 44f, 55f)
        val limits = floatArrayOf(15f, 30f, 50f, 70f, 95f, Float.MAX_VALUE)
        val gear = limits.indexOfFirst { speedKmh < it }
        return (speedKmh / kmhPer1000[gear] * 1000f).coerceIn(900f, 4200f)
    }
}
