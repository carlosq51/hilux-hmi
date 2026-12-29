package pe.hilux.hmi.radio

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Banda del sintonizador. Frecuencias siempre en kHz (FM 97.3 MHz = 97300). */
enum class Band(val minKhz: Int, val maxKhz: Int, val stepKhz: Int, val unit: String) {
    FM(87_500, 108_000, 100, "MHz"),
    AM(530, 1_700, 10, "kHz");

    fun clamp(khz: Int) = khz.coerceIn(minKhz, maxKhz)
    /** "97.3" en FM, "1160" en AM. */
    fun format(khz: Int): String = if (this == FM) "%d.%d".format(khz / 1000, (khz % 1000) / 100) else "$khz"
    /** 0..1 dentro de la banda (para escalas). */
    fun fraction(khz: Int) = (khz - minKhz).toFloat() / (maxKhz - minKhz)
}

data class TunerState(
    val band: Band = Band.FM,
    val khz: Int = 97_300,
    /** Nombre de la emisora: el RDS del sintonizador o el de nuestra lista. */
    val name: String? = null,
    /** Texto RDS (canción, programa…), si la emisora lo manda. */
    val rds: String? = null,
    val stereo: Boolean = false,
    /** En pausa. La radio en vivo no se puede pausar: pausar = silenciar el sintonizador. */
    val muted: Boolean = false,
    /** false = vista previa: todavía no controla el sintonizador real (lo sigue usando la radio original). */
    val linked: Boolean = false,
    /** false = no sabemos la frecuencia exacta (la radio de fábrica no la informó): se muestra "--.-". */
    val exact: Boolean = true,
) {
    val freqText: String get() = if (exact) band.format(khz) else if (band == Band.FM) "--.-" else "----"
}

/**
 * Control del sintonizador FM/AM. Hoy hay una sola implementación, [DemoTuner], que solo mueve la interfaz.
 * Cuando se descubra cómo la app de fábrica (com.imotor.fmam) le habla al sintonizador, se agrega otra
 * implementación y se cambia en [Radio.init]; la interfaz no cambia.
 */
interface Tuner {
    val state: StateFlow<TunerState>
    fun tune(band: Band, khz: Int)
    /** Un paso fino (0.1 MHz en FM, 10 kHz en AM). */
    fun step(up: Boolean)
    /** Busca la siguiente emisora con señal. */
    fun seek(up: Boolean)
    fun setBand(band: Band)
    fun toggleMute()
}

/** Acceso único al sintonizador y a las emisoras guardadas. */
object Radio {
    @Volatile private var _tuner: Tuner? = null
    @Volatile private var _stations: Stations? = null

    fun init(context: Context) {
        if (_tuner != null) return
        val app = context.applicationContext
        val st = Stations(app)
        _stations = st
        // En el radio maneja la radio de fábrica; en el emulador o el celular queda como vista previa.
        _tuner = FactoryTuner(app, st, DemoTuner(app, st))
    }

    fun tuner(context: Context): Tuner { init(context); return _tuner!! }
    fun stations(context: Context): Stations { init(context); return _stations!! }
}

/**
 * Sintonizador de vista previa: recuerda la frecuencia y usa los nombres de nuestra lista, pero no produce
 * sonido. "Buscar" salta a la siguiente emisora conocida de la banda.
 */
class DemoTuner(context: Context, private val stations: Stations) : Tuner {
    private val prefs = context.getSharedPreferences("radio", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(
        run {
            val band = runCatching { Band.valueOf(prefs.getString("band", "FM")!!) }.getOrDefault(Band.FM)
            val khz = band.clamp(prefs.getInt("khz_${band.name}", if (band == Band.FM) 97_300 else 1_160))
            describe(band, khz, muted = false)
        }
    )
    override val state: StateFlow<TunerState> = _state.asStateFlow()

    private fun describe(band: Band, khz: Int, muted: Boolean): TunerState {
        val known = stations.find(band, khz)
        return TunerState(band, khz, known?.name, rds = null, stereo = known != null && band == Band.FM, muted = muted, linked = false)
    }

    override fun tune(band: Band, khz: Int) {
        val k = band.clamp(khz)
        prefs.edit().putString("band", band.name).putInt("khz_${band.name}", k).apply()
        _state.value = describe(band, k, _state.value.muted)
    }

    override fun step(up: Boolean) {
        val s = _state.value
        val next = s.khz + if (up) s.band.stepKhz else -s.band.stepKhz
        // al pasar el extremo da la vuelta, como los radios de fábrica
        tune(s.band, when {
            next > s.band.maxKhz -> s.band.minKhz
            next < s.band.minKhz -> s.band.maxKhz
            else -> next
        })
    }

    override fun seek(up: Boolean) {
        val s = _state.value
        val list = stations.all(s.band).map { it.khz }.sorted()
        if (list.isEmpty()) { step(up); return }
        val target = if (up) list.firstOrNull { it > s.khz } ?: list.first()
                     else list.lastOrNull { it < s.khz } ?: list.last()
        tune(s.band, target)
    }

    override fun setBand(band: Band) {
        if (band == _state.value.band) return
        val khz = band.clamp(prefs.getInt("khz_${band.name}", if (band == Band.FM) 97_300 else 1_160))
        tune(band, khz)
    }

    override fun toggleMute() {
        _state.value = _state.value.copy(muted = !_state.value.muted)
    }
}
