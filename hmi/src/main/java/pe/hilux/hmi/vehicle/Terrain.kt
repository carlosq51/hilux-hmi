package pe.hilux.hmi.vehicle

/** Paisaje de fondo según dónde está la camioneta. */
enum class Landscape(val label: String) {
    DESERT("Costa"),          // desierto costero: dunas y lomas (Lima, Ica, Piura…)
    VALLEY("Valle andino"),   // valle verde entre cerros y nevados (Huancayo, Cusco…)
    PUNA("Puna"),             // altiplano amarillo con nevados (Puno, Cerro de Pasco…)
    JUNGLE("Selva"),          // cerros cubiertos de bosque y neblina (Tarapoto, La Merced…)
    HILLS("Campo"),           // colinas verdes (fuera del Perú, a poca altura)
}

/** Selector: AUTO decide por ubicación; el resto fuerza un paisaje. */
enum class LandscapeMode(val forced: Landscape?) {
    AUTO(null), DESERT(Landscape.DESERT), VALLEY(Landscape.VALLEY), PUNA(Landscape.PUNA),
    JUNGLE(Landscape.JUNGLE), HILLS(Landscape.HILLS);

    val label get() = forced?.label ?: "Auto"
    fun next() = entries[(ordinal + 1) % entries.size]
}

object Terrain {
    /**
     * Elige el paisaje por altitud (msnm, la da Open-Meteo para el punto) y, en el Perú,
     * por qué lado de los Andes está: oeste = costa desértica, este = selva.
     */
    fun classify(lat: Double, lon: Double, elevationM: Double): Landscape {
        if (elevationM >= 3700) return Landscape.PUNA
        if (elevationM >= 1800) return Landscape.VALLEY
        val inPeru = lat in -18.6..0.3 && lon in -81.6..-68.4
        if (inPeru) return if (lon > andesCrestLon(lat)) Landscape.JUNGLE else Landscape.DESERT
        return if (elevationM >= 900) Landscape.VALLEY else Landscape.HILLS
    }

    /** Longitud aproximada de la divisoria de los Andes peruanos para cada latitud. */
    private val crest = listOf(
        0.0 to -78.5, -4.0 to -79.6, -6.0 to -79.2, -8.0 to -78.0, -10.0 to -76.8,
        -12.0 to -75.8, -14.0 to -73.5, -16.0 to -70.8, -18.6 to -69.5,
    )

    private fun andesCrestLon(lat: Double): Double {
        if (lat >= crest.first().first) return crest.first().second
        for (i in 0 until crest.size - 1) {
            val (la, lo) = crest[i]
            val (lb, lob) = crest[i + 1]
            if (lat <= la && lat >= lb) return lo + (lob - lo) * (la - lat) / (la - lb)
        }
        return crest.last().second
    }
}
