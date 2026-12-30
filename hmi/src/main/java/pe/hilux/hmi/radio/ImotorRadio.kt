package pe.hilux.hmi.radio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import dalvik.system.PathClassLoader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.Executors

/**
 * Enlace con el sintonizador a través de la API del sistema iMotor
 * (com.imotor.framework.radio.RadioManager, en /system/framework/com.imotor.framework.jar): la misma que usa la
 * radio de fábrica (com.imotor.fmam). No se modifica esa app ni se mandan comandos crudos al MCU: solo se llaman
 * los métodos públicos del administrador (play, seekToNext, fineTuneNext...) y se escucha su RadioStatusListener.
 *
 * Todo por reflexión: la biblioteca no está en el SDK. Si algo no existe en este equipo, [available] queda en false
 * y el HMI sigue como antes (sesión multimedia de la radio de fábrica).
 */
class ImotorRadio private constructor(private val ctx: Context) {

    data class Live(
        /** Banda iMotor: 0..2 = FM1..FM3, 3..4 = MW1..MW2 (AM). */
        val band: Int = -1,
        /** Frecuencia tal como la da el sistema (unidad por descubrir, ver [toKhz]). */
        val rawFreq: Int = 0,
        val ps: String? = null,
        val rt: String? = null,
        val stereo: Boolean = false,
        val seeking: Boolean = false,
        val updated: Long = 0,
    )

    private val _live = MutableStateFlow(Live())
    val live: StateFlow<Live> = _live.asStateFlow()

    /** Llamadas al servicio fuera del hilo principal (son binder) y en orden. */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "imotor-radio").apply { isDaemon = true } }

    private var manager: Any? = null
    private var cls: Class<*>? = null
    private var listenerCls: Class<*>? = null
    private var listener: Any? = null
    @Volatile var available = false; private set
    @Volatile var error: String? = null; private set

    private fun m(name: String, vararg types: Class<*>): Method? =
        runCatching { cls!!.getMethod(name, *types) }.getOrNull()

    private fun call(name: String, vararg args: Any): Any? {
        val types = args.map { if (it is Int) Int::class.javaPrimitiveType!! else if (it is Boolean) Boolean::class.javaPrimitiveType!! else it.javaClass }
        val mm = m(name, *types.toTypedArray()) ?: return null
        return runCatching { mm.invoke(manager, *args) }.onFailure { Log.w(TAG, "$name falló", it) }.getOrNull()
    }

    private fun connect() {
        val jars = JARS.filter { File(it).canRead() }
        if (jars.none { it.endsWith("com.imotor.framework.jar") }) { error = "sin com.imotor.framework.jar"; return }
        runCatching {
            // Primero el cargador del sistema (si la biblioteca ya está en el classpath de arranque), si no los JAR.
            val c = runCatching { Class.forName(MANAGER) }.getOrNull()
                ?: Class.forName(MANAGER, true,
                    PathClassLoader(jars.joinToString(File.pathSeparator), ImotorRadio::class.java.classLoader?.parent))
            cls = c
            listenerCls = Class.forName(LISTENER, false, c.classLoader)
            // getInstance crea Handlers: se llama en el hilo principal.
            manager = onMain { c.getMethod("getInstance", Context::class.java).invoke(null, ctx) }
            if (manager == null) error("getInstance devolvió null")
        }.onFailure { error = "${it.javaClass.simpleName}: ${it.cause?.message ?: it.message}"; Log.w(TAG, "no conecta", it); return }

        // Escucha de cambios (emisora, RDS, búsqueda).
        runCatching {
            val l = Proxy.newProxyInstance(listenerCls!!.classLoader, arrayOf(listenerCls)) { proxy, method, args ->
                when (method.name) {
                    "onStationChanged", "onRadioStatusChanged", "onSeekStatusChanged" -> worker.execute { refresh() }
                    "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                    "equals" -> return@newProxyInstance proxy === args?.getOrNull(0)
                    "toString" -> return@newProxyInstance "HiluxRadioListener"
                }
                null
            }
            m("registerListener", listenerCls!!)?.invoke(manager, l)
            listener = l
        }.onFailure { Log.w(TAG, "sin listener", it) }

        available = true
        worker.execute { refresh() }
    }

    /** Lee el estado actual del sintonizador. */
    private fun refresh() {
        if (manager == null) return
        val band = (call("getBand") as? Int) ?: -1
        var freq = (call("getPlayingFreq") as? Int) ?: 0
        val st = call("getCurrentStation")
        if (freq <= 0 && st != null) freq = intGetter(st, "getFreq", "getFrequency", "getCurFreq") ?: 0
        val rs = call("getRadioStatus")
        val ps = (rs?.let { strGetter(it, "getPsName") } ?: st?.let { strGetter(it, "getPsName", "getPs", "getName") })
            ?.trim()?.takeIf { it.isNotEmpty() }
        val rt = rs?.let { strGetter(it, "getRt") }?.trim()?.takeIf { it.isNotEmpty() }
        val stereo = rs?.let { boolGetter(it, "getStereo") } ?: false
        val seek = call("getSeekStatus")
        val seeking = seek?.let { boolGetter(it, "isSeeking", "getSeeking", "isBusy") } ?: false
        _live.value = Live(band, freq, ps, rt, stereo, seeking, System.currentTimeMillis())
    }

    fun poll() = worker.execute { if (available) refresh() }

    // ---- Control ----

    fun play(imotorBand: Int, rawFreq: Int) = worker.execute { call("play", imotorBand, rawFreq); refresh() }
    fun seek(up: Boolean) = worker.execute { call(if (up) "seekToNext" else "seekToPrev"); refresh() }
    fun fineTune(up: Boolean) = worker.execute { call(if (up) "fineTuneNext" else "fineTunePrev"); refresh() }

    /** Texto para el Diagnóstico: qué ve el HMI del sintonizador. */
    fun describe(): String = buildString {
        appendLine("== SINTONIZADOR iMotor (RadioManager) ==")
        if (!available) { appendLine("No conectado: ${error ?: "?"}"); return@buildString }
        val f = worker.submit<String> {
            refresh()
            buildString {
                val l = _live.value
                appendLine("banda=${l.band} freq=${l.rawFreq} → ${toKhz(l.band, l.rawFreq)?.let { "$it kHz" } ?: "unidad desconocida"}")
                appendLine("PS='${l.ps}' RT='${l.rt}' estéreo=${l.stereo} buscando=${l.seeking}")
                for (g in listOf("getBandMode", "getArea", "getFreqList", "getCurrentStation", "getRadioStatus", "getSeekStatus")) {
                    val v = call(g)
                    appendLine("$g = ${dump(v)}")
                }
            }
        }
        append(runCatching { f.get(3, java.util.concurrent.TimeUnit.SECONDS) }.getOrElse { "lectura: ${it.javaClass.simpleName}\n" })
        appendLine()
    }

    private fun dump(v: Any?): String = when (v) {
        null -> "null"
        is IntArray -> v.joinToString(prefix = "[", postfix = "]")
        is Number, is String, is Boolean -> v.toString()
        else -> v.javaClass.methods
            .filter { it.parameterCount == 0 && (it.name.startsWith("get") || it.name.startsWith("is")) && it.name != "getClass" }
            .sortedBy { it.name }
            .joinToString(prefix = "${v.javaClass.simpleName}{", postfix = "}") { mm ->
                "${mm.name}=${runCatching { mm.invoke(v).let { r -> if (r is IntArray) r.joinToString(",") else r } }.getOrNull()}"
            }
    }

    companion object {
        private const val TAG = "ImotorRadio"
        private const val MANAGER = "com.imotor.framework.radio.RadioManager"
        private const val LISTENER = "com.imotor.framework.radio.RadioStatusListener"
        private val JARS = listOf(
            "/system/framework/com.imotor.framework.jar",
            "/system/framework/android.mcu.jar",
            "/system/framework/com.imotor.common.jar",
        )
        const val BAND_FM1 = 0
        const val BAND_MW1 = 3

        @Volatile private var instance: ImotorRadio? = null

        /** Conecta una sola vez; null si este equipo no tiene la API iMotor. */
        fun get(context: Context): ImotorRadio? {
            instance?.let { return it.takeIf { r -> r.available } }
            synchronized(this) {
                if (instance == null) instance = ImotorRadio(context.applicationContext).also { it.connect() }
            }
            return instance?.takeIf { it.available }
        }

        /** Diagnóstico, también cuando no conectó (dice por qué). */
        fun describe(context: Context): String =
            instance?.describe() ?: "== SINTONIZADOR iMotor (RadioManager) ==\nNo se intentó (sin radio de fábrica)\n\n"

        fun isFm(band: Int) = band in 0..2
        fun isAm(band: Int) = band in 3..4

        /**
         * La unidad de la frecuencia depende del firmware. Se deduce del valor: FM 8750..10800 = decenas de kHz,
         * 87500..108000 = kHz, 875..1080 = centenas de kHz; AM en kHz. null = no se reconoce (no se sintoniza a ciegas).
         */
        fun fmScale(raw: Int): Int? = when (raw) {
            in 8_750..10_800 -> 10
            in 87_500..108_000 -> 1
            in 875..1_080 -> 100
            else -> null
        }

        fun toKhz(band: Int, raw: Int): Int? = when {
            isFm(band) -> fmScale(raw)?.let { raw * it }
            isAm(band) -> raw.takeIf { it in 500..1_720 }
            else -> null
        }

        private fun <T> onMain(block: () -> T): T? {
            if (Looper.myLooper() == Looper.getMainLooper()) return block()
            val q = java.util.concurrent.ArrayBlockingQueue<Result<T>>(1)
            Handler(Looper.getMainLooper()).post { q.put(runCatching(block)) }
            return q.poll(3, java.util.concurrent.TimeUnit.SECONDS)?.getOrThrow()
        }

        private fun getter(o: Any, names: Array<out String>): Any? {
            for (n in names) {
                val mm = runCatching { o.javaClass.getMethod(n) }.getOrNull() ?: continue
                return runCatching { mm.invoke(o) }.getOrNull()
            }
            return null
        }
        private fun intGetter(o: Any, vararg n: String) = getter(o, n) as? Int
        private fun strGetter(o: Any, vararg n: String) = getter(o, n) as? String
        private fun boolGetter(o: Any, vararg n: String) = getter(o, n) as? Boolean
    }
}
