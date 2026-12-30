package pe.hilux.hmi.radio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import pe.hilux.hmi.media.MediaListener

/**
 * La radio de fábrica del firmware iMotor (com.imotor.fmam), manejada desde afuera sin modificarla:
 *  - su sesión multimedia (si el HMI tiene "acceso a notificaciones"): estado y botones;
 *  - si no, su receptor de botones multimedia, que está exportado
 *    (com.imotor.radiosupport.radio.receiver.MediaButtonIntentReceiver).
 * La frecuencia exacta y la sintonía van por la API de radio del sistema ([ImotorRadio]).
 */
class FactoryRadio(context: Context) {
    private val ctx = context.applicationContext
    private val sessions = ctx.getSystemService(MediaSessionManager::class.java)

    val installed: Boolean = runCatching { ctx.packageManager.getPackageInfo(PKG, 0); true }.getOrDefault(false)

    fun controller(): MediaController? = runCatching {
        sessions.getActiveSessions(ComponentName(ctx, MediaListener::class.java)).firstOrNull { it.packageName == PKG }
    }.getOrNull()

    data class Session(val playing: Boolean, val title: String?, val subtitle: String?)

    fun session(): Session? {
        val c = controller() ?: return null
        val md = c.metadata
        return Session(
            playing = c.playbackState?.state.let { it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING },
            title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            subtitle = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
        )
    }

    fun next() = send(KeyEvent.KEYCODE_MEDIA_NEXT) { it.skipToNext() }
    fun previous() = send(KeyEvent.KEYCODE_MEDIA_PREVIOUS) { it.skipToPrevious() }
    fun playPause() {
        val c = controller()
        if (c != null) {
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
        } else if (!command(CMD_PLAY)) broadcastKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    }

    /** Enciende la radio de fábrica en segundo plano (sin abrir su pantalla), si no está sonando. */
    fun ensurePlaying() {
        if (session()?.playing != true) command(CMD_PLAY)
    }

    /**
     * Orden a su servicio, la misma que usa su widget del escritorio ("com.imotor.fmam.ACTION_START_COMMAND" con
     * CMD_NAME): no abre la pantalla de la radio de fábrica.
     */
    fun command(cmd: Int): Boolean = runCatching {
        ctx.startService(Intent(ACTION_COMMAND).setComponent(ComponentName(PKG, SERVICE)).putExtra("CMD_NAME", cmd)) != null
    }.getOrDefault(false)

    private fun send(code: Int, viaSession: (MediaController.TransportControls) -> Unit) {
        val c = controller()
        if (c != null) viaSession(c.transportControls) else broadcastKey(code)
    }

    /** Tecla multimedia directo al receptor de la radio (pulsar y soltar). */
    private fun broadcastKey(code: Int) {
        val t = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            runCatching {
                ctx.sendBroadcast(
                    Intent(Intent.ACTION_MEDIA_BUTTON)
                        .setComponent(ComponentName(PKG, RECEIVER))
                        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(t, t, action, code, 0))
                )
            }
        }
    }

    /** Todo lo que se puede averiguar de la radio de fábrica sin ADB (para el Diagnóstico). */
    fun probe(): String = buildString {
        appendLine("== RADIO DE FÁBRICA ($PKG) ==")
        val pm = ctx.packageManager
        val info = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(PKG, PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
                PackageManager.GET_PROVIDERS or PackageManager.GET_ACTIVITIES or PackageManager.GET_PERMISSIONS)
        }.getOrNull()
        if (info == null) { appendLine("No instalada"); return@buildString }
        appendLine("Versión: ${info.versionName}  APK: ${info.applicationInfo?.sourceDir}")
        info.activities?.forEach { appendLine("  actividad ${it.name}${if (it.exported) " (exportada)" else ""}") }
        info.services?.forEach { appendLine("  servicio ${it.name}${if (it.exported) " (exportado)" else ""}${it.permission?.let { p -> " perm=$p" } ?: ""}") }
        info.receivers?.forEach { appendLine("  receptor ${it.name}${if (it.exported) " (exportado)" else ""}") }
        info.providers?.forEach { appendLine("  proveedor ${it.name} auth=${it.authority}") }
        info.requestedPermissions?.filter { !it.startsWith("android.permission.") }?.forEach { appendLine("  permiso $it") }
        val c = controller()
        if (c == null) appendLine("Sesión multimedia: no visible (falta \"Música del radio: permitir\" o la radio no está activa)")
        else {
            appendLine("Sesión multimedia: estado=${c.playbackState?.state} acciones=${c.playbackState?.actions}")
            val md = c.metadata
            if (md == null) appendLine("  metadatos: ninguno")
            else md.keySet().forEach { k -> appendLine("  $k = ${runCatching { md.getString(k) ?: md.getLong(k) }.getOrNull()}") }
            c.extras?.let { e -> e.keySet().forEach { appendLine("  extra $it = ${e.get(it)}") } }
        }
        // Ajustes del sistema que suelen guardar la frecuencia en estos firmwares
        val words = listOf("radio", "fm", "am_", "freq", "band", "tuner", "imotor", "mcu", "can")
        for ((label, uri) in listOf("system" to Settings.System.CONTENT_URI, "global" to Settings.Global.CONTENT_URI)) {
            runCatching {
                ctx.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { cur ->
                    while (cur.moveToNext()) {
                        val name = cur.getString(0) ?: continue
                        if (words.any { name.contains(it, ignoreCase = true) }) appendLine("  ajuste $label: $name = ${cur.getString(1)}")
                    }
                }
            }.onFailure { appendLine("  ajustes $label: no se pueden leer (${it.javaClass.simpleName})") }
        }
        appendLine()
        if (installed) runCatching { ImotorRadio.get(ctx) }
        append(ImotorRadio.describe(ctx))
    }

    companion object {
        const val PKG = "com.imotor.fmam"
        const val RECEIVER = "com.imotor.radiosupport.radio.receiver.MediaButtonIntentReceiver"
        const val SERVICE = "com.imotor.radiosupport.radio.RadioService"
        const val ACTION_COMMAND = "com.imotor.fmam.ACTION_START_COMMAND"
        const val CMD_PLAY = 4
    }
}

/** "FM 97.3", "97.30MHz", "AM 1160" → banda y kHz. */
internal fun parseFrequency(vararg texts: String?): Pair<Band, Int>? {
    for (t in texts) {
        if (t == null) continue
        Regex("""(\d{2,3})[.,](\d{1,2})""").find(t)?.let { m ->
            val mhz = "${m.groupValues[1]}.${m.groupValues[2]}".toDouble()
            if (mhz in 87.5..108.0) return Band.FM to (Math.round(mhz * 10) * 100).toInt()
        }
        Regex("""\b(\d{3,4})\b""").findAll(t).forEach { m ->
            val k = m.groupValues[1].toInt()
            if (k in 530..1700 && (t.contains("AM", true) || t.contains("kHz", true))) return Band.AM to k
        }
    }
    return null
}

/**
 * Sintonizador que maneja la radio de fábrica. Si el sistema ofrece su API de radio ([ImotorRadio]) se usa para
 * leer la frecuencia exacta y el RDS, sintonizar cualquier frecuencia, buscar y dar pasos finos; la app de fábrica
 * sigue siendo la que reproduce el audio (pausa/play van a ella). Sin esa API se usa solo su sesión multimedia.
 * Sin radio de fábrica (emulador, otro equipo) se comporta como [DemoTuner].
 */
class FactoryTuner(context: Context, private val stations: Stations, private val demo: DemoTuner) : Tuner {
    private val ctx = context.applicationContext
    private val radio = FactoryRadio(ctx)
    private val prefs = ctx.getSharedPreferences("radio", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val imotor: ImotorRadio? by lazy { if (radio.installed) ImotorRadio.get(ctx) else null }

    private val polled = flow {
        // El sintonizador avisa sus cambios (listener); la lectura directa queda de respaldo cada ~6 s.
        var n = 0
        while (true) { emit(radio.session()); if (n++ % 5 == 0) imotor?.poll(); delay(1200) }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private val liveFlow = flow { imotor?.live?.let { emitAll(it) } ?: emit(ImotorRadio.Live()) }.flowOn(Dispatchers.Default)

    override val state: StateFlow<TunerState> = combine(demo.state, polled, liveFlow) { d, s, live ->
        if (!radio.installed) return@combine d
        val playing = s?.playing
        // 1) Lo que dice el sintonizador del sistema
        val liveKhz = if (live.updated > 0) ImotorRadio.toKhz(live.band, live.rawFreq) else null
        if (liveKhz != null) {
            val band = if (ImotorRadio.isAm(live.band)) Band.AM else Band.FM
            if (band == Band.FM) ImotorRadio.fmScale(live.rawFreq)?.let { if (prefs.getInt("fm_scale", 0) != it) prefs.edit().putInt("fm_scale", it).apply() }
            prefs.edit().putString("band", band.name).putInt("khz_${band.name}", liveKhz).apply()
            return@combine TunerState(
                band = band, khz = liveKhz,
                name = live.ps ?: stations.find(band, liveKhz)?.name,
                rds = live.rt,
                stereo = live.stereo,
                muted = playing == false,
                linked = true,
                exact = true,
            )
        }
        // 2) Solo la sesión multimedia de la radio de fábrica
        val parsed = parseFrequency(s?.title, s?.subtitle)
        val band = parsed?.first ?: d.band
        val khz = parsed?.second ?: d.khz
        val titleIsName = s?.title != null && parseFrequency(s.title) == null
        TunerState(
            band = band, khz = khz,
            name = (if (titleIsName) s?.title else null) ?: parsed?.let { stations.find(it.first, it.second)?.name },
            rds = s?.subtitle?.takeIf { parseFrequency(it) == null },
            stereo = false,
            muted = playing == false,
            linked = true,
            exact = parsed != null,
        )
    }.stateIn(scope, SharingStarted.WhileSubscribed(5000), demo.state.value)

    override fun seek(up: Boolean) {
        val im = imotor
        when {
            !radio.installed -> demo.seek(up)
            im != null -> { radio.ensurePlaying(); im.seek(up) }
            up -> radio.next()
            else -> radio.previous()
        }
    }

    override fun toggleMute() { if (radio.installed) radio.playPause() else demo.toggleMute() }

    override fun step(up: Boolean) {
        val im = imotor
        when {
            !radio.installed -> demo.step(up)
            im != null -> { radio.ensurePlaying(); im.fineTune(up) }
            else -> notYet()
        }
    }

    override fun tune(band: Band, khz: Int) {
        if (!radio.installed) { demo.tune(band, khz); return }
        val im = imotor ?: run { notYet(); return }
        val k = band.clamp(khz)
        val cur = im.live.value.band
        val raw: Int
        val imBand: Int
        if (band == Band.FM) {
            // misma unidad que usa el sintonizador; si aún no se vio una frecuencia FM, no se adivina
            val scale = im.live.value.rawFreq.takeIf { ImotorRadio.isFm(cur) }?.let { ImotorRadio.fmScale(it) }
                ?: prefs.getInt("fm_scale", 0).takeIf { it > 0 }
                ?: run { toast("Pon una emisora FM una vez en la radio para enlazar la sintonía."); return }
            raw = k / scale
            imBand = if (ImotorRadio.isFm(cur)) cur else ImotorRadio.BAND_FM1
        } else {
            raw = k
            imBand = if (ImotorRadio.isAm(cur)) cur else ImotorRadio.BAND_MW1
        }
        radio.ensurePlaying()
        im.play(imBand, raw)
    }

    override fun setBand(band: Band) {
        if (!radio.installed) { demo.setBand(band); return }
        if (imotor == null) { notYet(); return }
        if (band == state.value.band && state.value.exact) return
        tune(band, prefs.getInt("khz_${band.name}", if (band == Band.FM) 97_300 else 1_160))
    }

    private fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
    private fun notYet() = toast("Este equipo no permite sintonizar una frecuencia exacta desde el HMI. Usa ⏮ ⏭ para buscar.")
}
