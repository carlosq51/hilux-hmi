package pe.hilux.hmi.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Música del celular por el enlace de Hilux Link (misma conexión TCP que la inclinación).
 *  celular → radio: {"t":"media","title":…,"artist":…,"album":…,"dur":ms,"pos":ms,"age":ms,"playing":true,"pkg":…,"artId":n,"art":"base64"}
 *                   {"t":"media","none":true} si no suena nada. La carátula (JPEG chico) viaja solo cuando cambia.
 *  radio → celular: {"cmd":"PLAY_PAUSE" | "NEXT" | "PREVIOUS"}
 */
object PhoneMedia {
    private val _now = MutableStateFlow<NowPlaying?>(null)
    val now: StateFlow<NowPlaying?> = _now

    @Volatile var output: OutputStream? = null
    private var artId = 0
    private var art: Bitmap? = null

    /** Radio: procesa una línea de media que llegó del celular. */
    fun receive(json: JSONObject) {
        if (json.optBoolean("none")) { _now.value = null; return }
        val id = json.optInt("artId")
        json.optString("art").takeIf { it.isNotEmpty() }?.let { b64 ->
            runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()?.let { art = BitmapFactory.decodeByteArray(it, 0, it.size); artId = id }
        }
        _now.value = NowPlaying(
            title = json.optString("title"),
            artist = json.optString("artist"),
            durationMs = json.optLong("dur"),
            positionMs = json.optLong("pos"),
            positionAt = SystemClock.elapsedRealtime() - json.optLong("age"),
            playing = json.optBoolean("playing"),
            packageName = json.optString("pkg"),
            art = if (id == artId) art else null,
            fromPhone = true,
            album = json.optString("album"),
        )
    }

    fun disconnected() { output = null; _now.value = null }

    /** Radio: manda un botón al celular. */
    fun send(c: MediaCommand) {
        val out = output ?: return
        Thread { runCatching { synchronized(out) { out.write("{\"cmd\":\"${c.name}\"}\n".toByteArray()); out.flush() } } }.start()
    }

    /** Radio: manda un texto largo (reporte del analizador) al celular. false si no hay enlace. */
    fun sendReport(text: String): Boolean {
        val out = output ?: return false
        val line = JSONObject().put("t", "report").put("text", text).toString() + "\n"
        Thread { runCatching { synchronized(out) { out.write(line.toByteArray()); out.flush() } } }.start()
        return true
    }

    /** Celular: arma la línea a enviar; con [withArt] incluye la carátula. */
    fun encode(n: NowPlaying?, withArt: Boolean): String {
        if (n == null) return "{\"t\":\"media\",\"none\":true}\n"
        val j = JSONObject()
            .put("t", "media").put("title", n.title).put("artist", n.artist).put("album", n.album)
            .put("dur", n.durationMs).put("pos", n.positionMs)
            .put("age", SystemClock.elapsedRealtime() - n.positionAt)
            .put("playing", n.playing).put("pkg", n.packageName)
            .put("artId", artKey(n))
        if (withArt) n.art?.let { j.put("art", thumb(it)) }
        return j.toString() + "\n"
    }

    fun artKey(n: NowPlaying) = (n.title + "|" + n.artist).hashCode()

    private fun thumb(b: Bitmap): String {
        val s = 160f / maxOf(b.width, b.height)
        val small = if (s < 1f) Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true) else b
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
