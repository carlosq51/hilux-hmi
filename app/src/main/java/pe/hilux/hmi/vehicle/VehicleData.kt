package pe.hilux.hmi.vehicle

/** De dónde viene cada dato: la interfaz lo muestra para no confundir datos reales con simulados. */
enum class DataOrigin { NONE, GPS, PHONE, OBD, SIM }

/** Estado del vehículo que la interfaz muestra. Todo llega en unidades finales. */
data class VehicleState(
    val speedKmh: Float = 0f,
    val speedOrigin: DataOrigin = DataOrigin.NONE,
    val headingDeg: Float = 0f,
    val altitudeM: Float = 0f,
    val gpsSatellites: Int = 0,
    val gpsFix: Boolean = false,

    val pitchDeg: Float = 0f,   // + = nariz arriba
    val rollDeg: Float = 0f,    // + = lado derecho abajo
    val tiltOrigin: DataOrigin = DataOrigin.NONE,
    val phoneConnected: Boolean = false,

    val rpm: Float = 0f,
    val fuelPercent: Float = 0f,
    val coolantC: Float = 0f,
    val engineOrigin: DataOrigin = DataOrigin.SIM,

    val headlightsOn: Boolean = true,
)

/** Lectura del GPS del radio. */
data class GpsReading(
    val fix: Boolean = false,
    val speedKmh: Float = 0f,
    val headingDeg: Float = 0f,
    val altitudeM: Float = 0f,
    val satellites: Int = 0,
)

/** Lectura que envía la app del celular. */
data class PhoneReading(
    val connected: Boolean = false,
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
)
