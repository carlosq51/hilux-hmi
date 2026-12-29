package pe.hilux.hmi

import android.app.ActivityManager
import android.content.Context

/** Nivel de calidad, como en los videojuegos. Se elige por separado para el fondo y para el 3D (Ajustes). */
enum class Quality(val label: String) { ALTA("Alta"), MEDIA("Media"), BAJA("Baja"), APAGADO("Apagado") }

/**
 * Calidad gráfica elegida en Ajustes; cambiarla reinicia la pantalla (motor 3D limpio).
 *  - 3D: ALTA modelo completo (~210 mil triángulos) con sombras y suavizado; MEDIA modelo liviano (~65 mil), sin
 *    sombras 3D, 75 % de resolución; BAJA igual a 60 % y 20 fps; APAGADO sin camioneta 3D.
 *  - Fondo: foto panorámica a 5120 px (ALTA), 2560 (MEDIA), 1280 (BAJA) o un degradado oscuro (APAGADO).
 */
object GraphicsQuality {
    private const val PREF_3D = "quality3d"
    private const val PREF_BG = "qualityBg"
    private const val PREF_CINE = "cine"

    val details3d = mapOf(
        Quality.ALTA to "Modelo completo con sombras y suavizado. Para celulares potentes.",
        Quality.MEDIA to "Modelo liviano (65 mil triángulos), sin sombras 3D, 75 % de resolución, 30 fps.",
        Quality.BAJA to "Modelo liviano, 60 % de resolución, 20 fps.",
        Quality.APAGADO to "Sin camioneta 3D: solo el paisaje. Lo que menos gasta.",
    )
    val detailsBg = mapOf(
        Quality.ALTA to "Foto panorámica completa (5120 px).",
        Quality.MEDIA to "Foto a la mitad de resolución: un cuarto de memoria.",
        Quality.BAJA to "Foto reducida (1280 px): se ve más suave.",
        Quality.APAGADO to "Sin foto: fondo oscuro de estudio.",
    )

    fun load3d(context: Context) = load(context, PREF_3D) ?: default(context)
    fun loadBackground(context: Context) = load(context, PREF_BG) ?: default(context)

    /** commit (no apply): se guarda antes de reiniciar la pantalla. */
    fun save3d(context: Context, q: Quality) = save(context, PREF_3D, q)
    fun saveBackground(context: Context, q: Quality) = save(context, PREF_BG, q)

    /**
     * Modo Cine (solo Hilux 2026): animaciones pre-renderizadas en video (calidad de cine, casi sin GPU) y 3D en
     * vivo solo al girarla con el dedo. Viene encendido.
     */
    fun loadCine(context: Context) = context.getSharedPreferences("hmi", Context.MODE_PRIVATE).getBoolean(PREF_CINE, true)
    fun saveCine(context: Context, on: Boolean) =
        context.getSharedPreferences("hmi", Context.MODE_PRIVATE).edit().putBoolean(PREF_CINE, on).commit()

    /** Modelo a usar con esta calidad 3D (versión liviana salvo en ALTA). */
    fun model(q: Quality, asset: String) = if (q == Quality.ALTA) asset else asset.replace(".glb", "_lite.glb")

    /** Equipos con poca memoria (como el radio, 2 GB): MEDIA. Celulares: ALTA. */
    fun default(context: Context): Quality {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return if (am.isLowRamDevice || info.totalMem < 3L * 1024 * 1024 * 1024) Quality.MEDIA else Quality.ALTA
    }

    private fun load(context: Context, key: String) =
        context.getSharedPreferences("hmi", Context.MODE_PRIVATE).getString(key, null)
            ?.let { runCatching { Quality.valueOf(it) }.getOrNull() }

    private fun save(context: Context, key: String, q: Quality) =
        context.getSharedPreferences("hmi", Context.MODE_PRIVATE).edit().putString(key, q.name).commit()
}
