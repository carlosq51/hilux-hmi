package pe.hilux.hmi

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool

/**
 * Efectos cortos de las animaciones (assets/sounds, generados con tools/audio/fx_sounds.py). SoundPool: se cargan
 * una vez (~0.9 MB en memoria) y suenan al instante. Se apagan junto con el sonido de entrada (Diagnóstico).
 */
enum class Sfx(val file: String, val volume: Float) {
    REV("sounds/rev.wav", 0.75f),              // vuelta de cámara: dos acelerones
    SALUTE("sounds/salute.wav", 0.7f),         // saludo: bocina corta + relé
    LIGHTS("sounds/lights.wav", 0.5f),         // faros que se encienden al anochecer
    SKID("sounds/skid.wav", 0.5f),             // derrape real (CC0) en la entrada y al frenar
    SKID_LONG("sounds/skid_long.wav", 0.5f),   // derrape largo del trompo
    THUNDER_NEAR("sounds/thunder_near.wav", 0.8f),
    THUNDER_FAR("sounds/thunder_far.wav", 0.6f);

    companion object {
        private var pool: SoundPool? = null
        private val ids = IntArray(entries.size)
        private val ready = BooleanArray(entries.size)

        /** Carga los efectos (en segundo plano dentro de SoundPool). Llamar una vez al arrancar la interfaz. */
        fun load(context: Context) {
            if (pool != null) return
            val p = SoundPool.Builder()
                .setMaxStreams(3)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)          // en los radios es el canal que llega a los parlantes
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            p.setOnLoadCompleteListener { _, id, status ->
                val i = ids.indexOf(id)
                if (i >= 0) ready[i] = status == 0
            }
            entries.forEach { s ->
                runCatching { context.assets.openFd(s.file).use { ids[s.ordinal] = p.load(it, 1) } }
            }
            pool = p
        }

        fun play(context: Context, sfx: Sfx, gain: Float = 1f) {
            if (!IntroSound.isEnabled(context)) return
            val p = pool ?: return
            if (!ready[sfx.ordinal]) return
            val v = (sfx.volume * gain).coerceIn(0f, 1f)
            p.play(ids[sfx.ordinal], v, v, 1, 0, 1f)
        }
    }
}
