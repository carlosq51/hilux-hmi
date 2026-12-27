package pe.hilux.hmi.radio

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Station(val band: Band, val khz: Int, val name: String?) {
    val key get() = "${band.name}:$khz"
    val label get() = name ?: "${band.name} ${band.format(khz)}"
}

/**
 * Emisoras conocidas (Lima) y favoritas del usuario. Las favoritas se guardan en preferencias como
 * "FM:97300,FM:89700,…". Cuando el sintonizador real mande RDS, su nombre tiene prioridad.
 */
class Stations(context: Context) {
    private val prefs = context.getSharedPreferences("radio", Context.MODE_PRIVATE)

    /** Lista de Lima. Frecuencias por confirmar en el radio real (el RDS las corrige). */
    private val catalog = listOf(
        Station(Band.FM, 89_700, "RPP"),
        Station(Band.FM, 90_500, "La Zona"),
        Station(Band.FM, 92_500, "Studio 92"),
        Station(Band.FM, 93_900, "Ritmo Romántica"),
        Station(Band.FM, 97_300, "Radio Moda"),
        Station(Band.FM, 102_100, "Oxígeno"),
        Station(Band.FM, 103_900, "Radio Nacional"),
        Station(Band.FM, 106_300, "Radiomar"),
        Station(Band.FM, 107_700, "Planeta"),
        Station(Band.AM, 730, "RPP"),
        Station(Band.AM, 850, "Radio Nacional"),
    )

    private val defaultFavorites = listOf(97_300, 89_700, 92_500, 93_900, 102_100, 106_300, 107_700, 90_500)
        .joinToString(",") { "FM:$it" }

    private val _favorites = MutableStateFlow(load())
    val favorites: StateFlow<List<Station>> = _favorites.asStateFlow()

    fun find(band: Band, khz: Int): Station? = catalog.firstOrNull { it.band == band && it.khz == khz }

    /** Posición en la lista conocida (para darle a cada emisora su propio color), o null. */
    fun colorIndex(band: Band, khz: Int): Int? = catalog.indexOfFirst { it.band == band && it.khz == khz }.takeIf { it >= 0 }

    /** Todas las emisoras de la banda: las conocidas más las favoritas que no están en la lista. */
    fun all(band: Band): List<Station> =
        (catalog.filter { it.band == band } + _favorites.value.filter { it.band == band })
            .distinctBy { it.key }.sortedBy { it.khz }

    fun isFavorite(band: Band, khz: Int) = _favorites.value.any { it.band == band && it.khz == khz }

    fun toggleFavorite(band: Band, khz: Int) {
        val cur = _favorites.value
        val next = if (isFavorite(band, khz)) cur.filterNot { it.band == band && it.khz == khz }
                   else cur + (find(band, khz) ?: Station(band, khz, null))
        _favorites.value = next
        prefs.edit().putString("favorites", next.joinToString(",") { it.key }).apply()
    }

    private fun load(): List<Station> =
        prefs.getString("favorites", defaultFavorites)!!.split(',').mapNotNull { item ->
            val parts = item.split(':')
            val band = runCatching { Band.valueOf(parts[0]) }.getOrNull() ?: return@mapNotNull null
            val khz = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
            find(band, khz) ?: Station(band, khz, null)
        }
}
