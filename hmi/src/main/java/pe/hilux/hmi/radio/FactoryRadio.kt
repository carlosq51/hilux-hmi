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
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import pe.hilux.hmi.media.MediaListener

/**
 * La radio de fábrica del firmware iMotor (com.imotor.fmam), manejada desde afuera sin modificarla:
 *  - su sesión multimedia (si el HMI tiene "acceso a notificaciones"): estado y botones;
 *  - si no, su receptor de botones multimedia, que está exportado
 *    (com.imotor.radiosupport.radio.receiver.MediaButtonIntentReceiver).
 * Buscar emisora y pausa funcionan así. Sintonizar una frecuencia exacta necesita su servicio interno
 * (com.imotor.radiosupport.radio.RadioService), que se descifrará con ADB.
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
        } else broadcastKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
    }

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
    }

    companion object {
        const val PKG = "com.imotor.fmam"
        const val RECEIVER = "com.imotor.radiosupport.radio.receiver.MediaButtonIntentReceiver"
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
 * Sintonizador que maneja la radio de fábrica: buscar y pausa van a ella; lo que ella informe (nombre,
 * frecuencia) se muestra. Si la radio no da la frecuencia, se marca como desconocida en vez de inventarla.
 * Sin radio de fábrica (emulador, otro equipo) se comporta como [DemoTuner].
 */
class FactoryTuner(context: Context, private val stations: Stations, private val demo: DemoTuner) : Tuner {
    private val ctx = context.applicationContext
    private val radio = FactoryRadio(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val polled = flow {
        while (true) { emit(radio.session()); delay(1200) }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    override val state: StateFlow<TunerState> = combine(demo.state, polled) { d, s ->
        if (!radio.installed) return@combine d
        val parsed = parseFrequency(s?.title, s?.subtitle)
        val band = parsed?.first ?: d.band
        val khz = parsed?.second ?: d.khz
        val titleIsName = s?.title != null && parseFrequency(s.title) == null
        TunerState(
            band = band, khz = khz,
            name = (if (titleIsName) s?.title else null) ?: parsed?.let { stations.find(it.first, it.second)?.name },
            rds = s?.subtitle?.takeIf { parseFrequency(it) == null },
            stereo = false,
            muted = s?.playing == false,
            linked = true,
            exact = parsed != null,
        )
    }.stateIn(scope, SharingStarted.WhileSubscribed(5000), demo.state.value)

    override fun seek(up: Boolean) { if (radio.installed) { if (up) radio.next() else radio.previous() } else demo.seek(up) }
    override fun toggleMute() { if (radio.installed) radio.playPause() else demo.toggleMute() }

    // Frecuencia exacta: todavía no (necesita el servicio interno de la radio). Se avisa en vez de fingir.
    override fun tune(band: Band, khz: Int) { if (radio.installed) notYet() else demo.tune(band, khz) }
    override fun step(up: Boolean) { if (radio.installed) notYet() else demo.step(up) }
    override fun setBand(band: Band) { if (radio.installed) notYet() else demo.setBand(band) }

    private fun notYet() = Toast.makeText(ctx, "Sintonizar una frecuencia exacta llega con el enlace completo. Usa ⏮ ⏭ para buscar.", Toast.LENGTH_SHORT).show()
}
