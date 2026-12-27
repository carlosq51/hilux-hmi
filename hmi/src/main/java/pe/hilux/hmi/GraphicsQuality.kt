package pe.hilux.hmi

import android.app.ActivityManager
import android.content.Context

/**
 * Calidad gráfica, como en los videojuegos. Se elige en Ajustes; cambiarla reinicia la pantalla (motor 3D limpio).
 *  - CINE: sin 3D en tiempo real; la camioneta es un video pre-renderizado en calidad foto (lo más liviano).
 *  - BAJA / MEDIA: modelo de ~65 mil triángulos, sin sombras 3D, resolución interna reducida.
 *  - ALTA: modelo completo (~210 mil triángulos) con sombras y suavizado (para celulares potentes).
 */
enum class GraphicsQuality(val label: String, val detail: String) {
    CINE("Cine", "Video en calidad foto. Lo más fluido: el radio solo reproduce video. Se descarga la primera vez (~20 MB por paisaje)."),
    BAJA("Baja", "3D simple: modelo liviano, 60 % de resolución, 20 cuadros por segundo."),
    MEDIA("Media", "3D liviano: modelo de 65 mil triángulos, sin sombras 3D, 75 % de resolución, 30 fps."),
    ALTA("Alta", "3D completo con sombras y suavizado. Para celulares potentes.");

    /** Modelo a usar en esta calidad (versión liviana salvo en ALTA). */
    fun model(asset: String) = if (this == ALTA) asset else asset.replace(".glb", "_lite.glb")

    companion object {
        private const val PREF = "quality"

        fun load(context: Context): GraphicsQuality {
            val saved = context.getSharedPreferences("hmi", Context.MODE_PRIVATE).getString(PREF, null)
            return saved?.let { runCatching { valueOf(it) }.getOrNull() } ?: defaultFor(context)
        }

        /** commit (no apply): se guarda antes de reiniciar la pantalla. */
        fun save(context: Context, q: GraphicsQuality) =
            context.getSharedPreferences("hmi", Context.MODE_PRIVATE).edit().putString(PREF, q.name).commit()

        /** Equipos con poca memoria (como el radio, 2 GB): MEDIA. Celulares: ALTA. */
        fun defaultFor(context: Context): GraphicsQuality {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            return if (am.isLowRamDevice || info.totalMem < 3L * 1024 * 1024 * 1024) MEDIA else ALTA
        }
    }
}
