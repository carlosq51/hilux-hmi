package pe.hilux.hmi.media

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lo que está sonando (Spotify u otra app de música), venga del radio o del celular.
 * La posición se extrapola: [positionMs] medida en [positionAt] (SystemClock.elapsedRealtime del equipo que la midió;
 * el radio la vuelve a anclar a su propio reloj al recibirla).
 */
data class NowPlaying(
    val title: String,
    val artist: String,
    val durationMs: Long,
    val positionMs: Long,
    val positionAt: Long,
    val playing: Boolean,
    val packageName: String,
    val art: Bitmap? = null,
    val fromPhone: Boolean = false,
    val album: String = "",
) {
    fun positionNow(now: Long = SystemClock.elapsedRealtime()) =
        (if (playing) positionMs + (now - positionAt) else positionMs).coerceIn(0, durationMs.coerceAtLeast(0))
}

enum class MediaCommand { PLAY_PAUSE, NEXT, PREVIOUS }

/**
 * Servicio vacío: Android solo deja leer las sesiones de música a las apps con "acceso a notificaciones".
 * Se activa una vez en Ajustes del sistema (en el radio para Spotify del radio; en el celular para Hilux Link).
 */
class MediaListener : NotificationListenerService()

/**
 * Sigue la app de música activa (prefiere la que está sonando, y Spotify si hay varias) y expone su estado.
 * Los botones (pausa, siguiente, anterior) se mandan a esa misma app.
 */
class MediaSessions(private val context: Context) {
    private val _now = MutableStateFlow<NowPlaying?>(null)
    val now: StateFlow<NowPlaying?> = _now

    private val main = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, MediaListener::class.java)
    private var controller: MediaController? = null
    private var started = false

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onSessionDestroyed() { pick(manager.getActiveSessionsSafe()) }
    }
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { pick(it ?: emptyList()) }

    /** true si el usuario ya dio "acceso a notificaciones" a esta app. */
    fun hasAccess(): Boolean =
        Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            ?.contains(context.packageName) == true

    fun start() {
        if (started || !hasAccess()) return
        runCatching {
            manager.addOnActiveSessionsChangedListener(sessionsListener, component, main)
            started = true
            pick(manager.getActiveSessionsSafe())
        }
    }

    fun stop() {
        if (!started) return
        runCatching { manager.removeOnActiveSessionsChangedListener(sessionsListener) }
        controller?.unregisterCallback(callback)
        controller = null
        started = false
        _now.value = null
    }

    fun command(c: MediaCommand) {
        val ctl = controller ?: return
        val tc = ctl.transportControls
        when (c) {
            MediaCommand.PLAY_PAUSE -> if (ctl.playbackState?.state == PlaybackState.STATE_PLAYING) tc.pause() else tc.play()
            MediaCommand.NEXT -> tc.skipToNext()
            MediaCommand.PREVIOUS -> tc.skipToPrevious()
        }
    }

    private fun MediaSessionManager.getActiveSessionsSafe(): List<MediaController> =
        runCatching { getActiveSessions(component) }.getOrDefault(emptyList())

    private fun pick(list: List<MediaController>) {
        val best = list.sortedWith(
            compareByDescending<MediaController> { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                .thenByDescending { it.packageName == SPOTIFY },
        ).firstOrNull { it.metadata != null } ?: list.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = best
            best?.registerCallback(callback, main)
        }
        publish()
    }

    private fun publish() {
        val ctl = controller
        val md = ctl?.metadata
        if (ctl == null || md == null) { _now.value = null; return }
        val st = ctl.playbackState
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        if (title.isNullOrBlank()) { _now.value = null; return }
        val art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        _now.value = NowPlaying(
            title = title,
            artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "",
            durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION),
            positionMs = st?.position ?: 0L,
            positionAt = st?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            playing = st?.state == PlaybackState.STATE_PLAYING,
            packageName = ctl.packageName,
            art = art,
            album = md.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "",
        )
    }

    companion object {
        const val SPOTIFY = "com.spotify.music"
    }
}
