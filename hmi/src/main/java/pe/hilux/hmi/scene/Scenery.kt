package pe.hilux.hmi.scene

import android.content.Context
import org.json.JSONObject
import pe.hilux.hmi.vehicle.Landscape

/**
 * Escenario fotográfico de cada paisaje (assets/scenery, generado por tools/blender/make_scenery.py desde HDRIs CC0
 * de Poly Haven): fondo panorámico, luz ambiente (reflejos + armónicos esféricos) y dirección del sol.
 */
class Scenery(
    val name: String,
    /** Fondo: ancho (360°) y alto en px, px por radián, fila del centro óptico e inclinación con que se generó. */
    val width: Int, val height: Int, val fp: Float, val r0: Float, val pitchDeg: Float,
    /** Dirección hacia el sol (mundo de la escena, +Y arriba). */
    val sunDir: FloatArray,
    /** Irradiancia/π en 3 bandas (27 valores, base de Filament). */
    val sh: FloatArray,
) {
    val image get() = "scenery/$name.webp"   // WebP: ~35 % menos que JPG con los mismos colores
    val ibl get() = "scenery/${name}_ibl.bin"

    companion object {
        fun nameFor(l: Landscape) = l.name.lowercase()

        private val cache = HashMap<String, Scenery>()

        fun load(ctx: Context, landscape: Landscape): Scenery? = load(ctx, nameFor(landscape))

        fun load(ctx: Context, name: String): Scenery? = synchronized(cache) {
            cache[name] ?: runCatching {
                val j = JSONObject(ctx.assets.open("scenery/$name.json").bufferedReader().use { it.readText() })
                val bg = j.getJSONObject("bg")
                val sun = j.getJSONObject("sun").getJSONArray("dir")
                val sh = j.getJSONArray("sh")
                Scenery(
                    name,
                    bg.getInt("width"), bg.getInt("height"), bg.getDouble("fp").toFloat(), bg.getDouble("r0").toFloat(),
                    bg.getDouble("pitchDeg").toFloat(),
                    FloatArray(3) { sun.getDouble(it).toFloat() },
                    FloatArray(27) { sh.getDouble(it).toFloat() },
                )
            }.getOrNull()?.also { cache[name] = it }
        }
    }
}
