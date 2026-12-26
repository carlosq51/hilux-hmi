package pe.hilux.hmi

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer

/**
 * Sonido de la entrada (assets/sounds/intro.wav, sintetizado con tools/audio/intro_sound.py):
 * motor que se acerca y frena, golpe de suspensión y chime de bienvenida. Se puede apagar en Diagnóstico.
 */
object IntroSound {
    private const val PREF = "introSound"
    private var player: MediaPlayer? = null

    fun isEnabled(context: Context) = context.getSharedPreferences("hmi", Context.MODE_PRIVATE).getBoolean(PREF, true)

    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences("hmi", Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply()

    fun play(context: Context) {
        if (!isEnabled(context)) return
        runCatching {
            player?.release()
            val afd = context.assets.openFd("sounds/intro.wav")
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                setOnCompletionListener { it.release(); if (player === it) player = null }
                prepare()
                start()
            }
        }
    }
}
