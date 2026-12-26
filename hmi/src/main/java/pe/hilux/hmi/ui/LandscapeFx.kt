package pe.hilux.hmi.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.Landscape
import pe.hilux.hmi.vehicle.WeatherKind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Línea del horizonte, como fracción del alto de la pantalla (queda detrás de la camioneta). */
private const val HORIZON = 0.53f

/** Forma de la cresta de una capa. */
private enum class Ridge { SMOOTH, JAGGED, CANOPY, DUNES, FLAT }

/**
 * Una capa del paisaje. [top] y [amp] en fracciones del alto: la cresta oscila entre top y top+amp.
 * [depth] 0 = cerca, 1 = muy lejos (más neblina). [snow] = altura relativa (0..1) de la línea de nieve.
 */
private class Layer(
    val ridge: Ridge, val top: Float, val amp: Float, val color: Color, val depth: Float,
    val seed: Int, val freq: Float = 1f, val snow: Float? = null,
)

private fun layersFor(l: Landscape): List<Layer> = when (l) {
    Landscape.DESERT -> listOf(
        Layer(Ridge.SMOOTH, 0.38f, 0.12f, Color(0xFF8C7A66), 0.85f, 3, 0.8f),     // lomas lejanas
        Layer(Ridge.SMOOTH, 0.45f, 0.08f, Color(0xFFA88B68), 0.6f, 7, 1.3f),      // cerros pelados
        Layer(Ridge.DUNES, 0.50f, 0.06f, Color(0xFFC9A57A), 0.35f, 11, 1.6f),     // dunas
        Layer(Ridge.DUNES, HORIZON + 0.03f, 0.05f, Color(0xFFD6B386), 0.15f, 19, 1.1f),
    )
    Landscape.VALLEY -> listOf(
        Layer(Ridge.JAGGED, 0.22f, 0.20f, Color(0xFF7A808C), 0.9f, 5, 1.0f, snow = 0.55f), // nevados
        Layer(Ridge.JAGGED, 0.33f, 0.15f, Color(0xFF5E6B4E), 0.65f, 9, 1.4f),               // cerros
        Layer(Ridge.SMOOTH, 0.44f, 0.09f, Color(0xFF55703F), 0.4f, 13, 1.8f),               // faldas verdes
        Layer(Ridge.FLAT, HORIZON, 0f, Color(0xFF5E8A45), 0.1f, 17),                         // valle (chacras)
    )
    Landscape.PUNA -> listOf(
        Layer(Ridge.JAGGED, 0.20f, 0.22f, Color(0xFF858B96), 0.85f, 21, 0.8f, snow = 0.42f),
        Layer(Ridge.SMOOTH, 0.43f, 0.08f, Color(0xFF7D6E55), 0.55f, 23, 1.5f),
        Layer(Ridge.FLAT, HORIZON, 0f, Color(0xFFB59A5E), 0.1f, 29),                         // ichu
    )
    Landscape.JUNGLE -> listOf(
        Layer(Ridge.SMOOTH, 0.30f, 0.14f, Color(0xFF3E5A4A), 0.9f, 31, 0.9f),
        Layer(Ridge.CANOPY, 0.38f, 0.12f, Color(0xFF2F5A35), 0.65f, 37, 1.3f),
        Layer(Ridge.CANOPY, 0.46f, 0.08f, Color(0xFF2B5E2C), 0.35f, 41, 1.9f),
        Layer(Ridge.CANOPY, HORIZON + 0.02f, 0.05f, Color(0xFF285A26), 0.1f, 43, 2.6f),
    )
    Landscape.HILLS -> listOf(
        Layer(Ridge.SMOOTH, 0.38f, 0.10f, Color(0xFF5B6E66), 0.85f, 47, 0.9f),
        Layer(Ridge.SMOOTH, 0.44f, 0.08f, Color(0xFF4F7A45), 0.5f, 53, 1.4f),
        Layer(Ridge.SMOOTH, HORIZON, 0.04f, Color(0xFF5A8A48), 0.15f, 59, 1.1f),
    )
}

/** Altura de la cresta en x (0..1), resultado 0..1 (1 = más alto). */
private fun ridgeHeight(r: Ridge, x: Float, seed: Int, f: Float): Float {
    val s = seed * 1.7f
    val tau = 2f * PI.toFloat()
    return when (r) {
        Ridge.FLAT -> 0f
        Ridge.SMOOTH -> 0.5f + 0.5f * (0.6f * sin(tau * 1.1f * f * x + s) + 0.3f * sin(tau * 2.7f * f * x + 2 * s) +
            0.1f * sin(tau * 6.3f * f * x + 3 * s))
        Ridge.DUNES -> {
            val a = 0.5f + 0.5f * sin(tau * 1.6f * f * x + s)
            val b = 0.5f + 0.5f * sin(tau * 3.4f * f * x + 2 * s)
            (0.7f * a.pow(1.8f) + 0.3f * b.pow(2.2f))
        }
        Ridge.JAGGED -> {
            // picos: varias "carpas" agudas + ruido fino de roca
            var h = 0f
            for (k in 0 until 4) {
                val freq = (1.2f + k * 1.15f) * f
                val peak = (1f - abs(sin(PI.toFloat() * (x * freq + s * (0.31f + k * 0.17f))))).pow(1.6f)
                h = maxOf(h, peak * (1f - k * 0.18f))
            }
            (0.8f * h + 0.28f * fbm(x * 9f * f, seed) - 0.06f).coerceIn(0f, 1f)
        }
        Ridge.CANOPY -> {
            val base = 0.5f + 0.5f * (0.7f * sin(tau * 1.3f * f * x + s) + 0.3f * sin(tau * 3.1f * f * x + 2 * s))
            val crowns = abs(sin(tau * 38f * f * x + s)).pow(0.6f) * 0.12f + abs(sin(tau * 17f * f * x + 3 * s)).pow(0.7f) * 0.08f
            (base * 0.8f + crowns).coerceIn(0f, 1f)
        }
    }
}

/** Ruido de valor 1D (-1..1) determinista. */
private fun valueNoise(x: Float, seed: Int): Float {
    val i = kotlin.math.floor(x).toInt()
    val t = x - i
    fun hash(n: Int): Float {
        var v = n * 374761393 + seed * 668265263
        v = (v xor (v ushr 13)) * 1274126177
        return ((v xor (v ushr 16)) and 0xFFFF) / 32767.5f - 1f
    }
    val u = t * t * (3f - 2f * t)
    return hash(i) * (1f - u) + hash(i + 1) * u
}

/** Detalle de roca: suma de octavas con crestas agudas (0..1). */
private fun fbm(x: Float, seed: Int): Float {
    var sum = 0f; var amp = 0.5f; var fr = 1f
    for (o in 0 until 5) {
        sum += amp * (1f - abs(valueNoise(x * fr, seed + o * 31)))
        amp *= 0.5f; fr *= 2.1f
    }
    return sum / 0.97f
}

/** Ruta cerrada de la capa: cresta arriba, relleno hasta abajo. */
private fun layerPath(l: Layer, size: Size): Path {
    val p = Path()
    val w = size.width
    val h = size.height
    val step = 4f
    p.moveTo(0f, h)
    var x = 0f
    while (x <= w + step) {
        val y = (l.top + l.amp * (1f - ridgeHeight(l.ridge, x / w, l.seed, l.freq))) * h
        p.lineTo(x, y)
        x += step
    }
    p.lineTo(w, h)
    p.close()
    return p
}

/** Nieve en las cumbres: entre la cresta y una línea de nieve irregular. */
private fun snowPath(l: Layer, size: Size, snowLevel: Float): Path {
    val w = size.width
    val h = size.height
    val step = 4f
    val pts = ArrayList<Pair<Float, Float>>()
    var x = 0f
    while (x <= w + step) {
        val rh = ridgeHeight(l.ridge, x / w, l.seed, l.freq)
        val ridgeY = (l.top + l.amp * (1f - rh)) * h
        val u = x / w
        val line = snowLevel + 0.08f * sin(u * 61f + l.seed) + 0.05f * sin(u * 137f + 2f * l.seed)
        val lineY = (l.top + l.amp * (1f - line)) * h
        pts += x to ridgeY
        pts += x to maxOf(ridgeY, lineY)
        x += step
    }
    val p = Path()
    p.moveTo(pts[0].first, pts[0].second)
    for (i in pts.indices step 2) p.lineTo(pts[i].first, pts[i].second)
    for (i in pts.size - 1 downTo 1 step 2) p.lineTo(pts[i].first, pts[i].second)
    p.close()
    return p
}

/** Luz del ambiente: cuánto se ve el color propio del paisaje. */
private fun lightFor(a: Ambience) = when {
    a.night -> 0.24f
    a.kind == WeatherKind.CLEAR -> 0.62f
    a.kind == WeatherKind.CLOUDY -> 0.46f
    a.kind == WeatherKind.RAIN -> 0.36f
    a.kind == WeatherKind.STORM -> 0.28f
    else -> 0.55f
}

/** Color de la neblina/atmósfera hacia la que se funden las capas lejanas. */
private fun hazeFor(a: Ambience) = when {
    a.night -> Color(0xFF0C1528)
    a.kind == WeatherKind.CLEAR -> Color(0xFF34557A)
    a.kind == WeatherKind.CLOUDY -> Color(0xFF3A434E)
    a.kind == WeatherKind.RAIN -> Color(0xFF242F3C)
    a.kind == WeatherKind.STORM -> Color(0xFF1A1F2A)
    else -> Color(0xFF59656F)
}

/** Cuánta neblina extra según el clima (lluvia y nieve borran lo lejano). */
private fun mistFor(a: Ambience) = when (a.kind) {
    WeatherKind.CLEAR -> 0f; WeatherKind.CLOUDY -> 0.12f; WeatherKind.RAIN -> 0.25f
    WeatherKind.STORM -> 0.3f; WeatherKind.SNOW -> 0.3f
}

private fun shade(base: Color, light: Float, night: Float, haze: Color, depth: Float, mist: Float): Color {
    // de noche la luz es azulada
    val r = base.red * light * (1f - 0.25f * night)
    val g = base.green * light * (1f - 0.12f * night)
    val b = base.blue * light * (1f + 0.25f * night)
    val lit = Color(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
    return lerp(lit, haze, (depth * (0.7f + mist)).coerceIn(0f, 0.93f))
}

/**
 * Paisaje del lugar dibujado detrás de la camioneta. Las formas se calculan una vez por tamaño;
 * los colores siguen el clima y la hora (luz, neblina, nieve).
 */
@Composable
fun LandscapeBackdrop(landscape: Landscape?, ambience: Ambience, modifier: Modifier = Modifier) {
    val light by animateFloatAsState(lightFor(ambience), tween(2500), label = "landLight")
    val night by animateFloatAsState(if (ambience.night) 1f else 0f, tween(2500), label = "landNight")
    val mist by animateFloatAsState(mistFor(ambience), tween(2500), label = "landMist")
    val snow by animateFloatAsState(if (ambience.kind == WeatherKind.SNOW) 1f else 0f, tween(3000), label = "landSnow")
    val haze by animateColorAsState(hazeFor(ambience), tween(2500), label = "landHaze")

    Crossfade(landscape, animationSpec = tween(1500), label = "landscape", modifier = modifier) { land ->
        if (land == null) return@Crossfade
        val layers = layersFor(land)
        Spacer(
            Modifier.fillMaxSize().drawWithCache {
                val paths = layers.map { layerPath(it, size) }
                val snows = layers.map { l -> l.snow?.let { snowPath(l, size, it) } }
                val details = landDetails(land, size)
                onDrawBehind {
                    layers.forEachIndexed { i, l ->
                        val c = shade(lerp(l.color, Color(0xFFE6ECF2), snow * (1f - l.depth) * 0.75f), light, night, haze, l.depth, mist)
                        // relleno con leve degradado vertical: más oscuro hacia abajo
                        // el suelo plano nace fundido con la neblina del horizonte (sin borde duro)
                        val stops = if (l.ridge == Ridge.FLAT) listOf(lerp(c, haze, 0.55f), c, lerp(c, Color.Black, 0.35f))
                        else listOf(c, lerp(c, Color.Black, 0.35f))
                        drawPath(paths[i], Brush.verticalGradient(stops, startY = l.top * size.height, endY = size.height))
                        snows[i]?.let { sp ->
                            val sc = shade(Color(0xFFE4E9F0), light * 1.05f, night, haze, l.depth * 0.8f, mist)
                            drawPath(sp, sc)
                        }
                    }
                    details(light, night, haze, mist, snow)
                    // neblina baja sobre el horizonte (más con lluvia)
                    val mh = size.height * HORIZON
                    drawRect(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, haze.copy(alpha = 0.25f + mist), Color.Transparent),
                            startY = mh - size.height * 0.10f, endY = mh + size.height * 0.04f,
                        ),
                        topLeft = Offset(0f, mh - size.height * 0.10f), size = Size(size.width, size.height * 0.14f),
                    )
                    // los costados (detrás de los paneles) más apagados, para que se lean bien
                    drawRect(Brush.horizontalGradient(
                        0f to Color(0x8C000000), 0.28f to Color.Transparent, 0.72f to Color.Transparent, 1f to Color(0x8C000000),
                    ))
                }
            },
        )
    }
}

/** Detalles propios de cada lugar sobre el suelo cercano (chacras y río, ichu, …). */
private typealias Details = DrawScope.(light: Float, night: Float, haze: Color, mist: Float, snow: Float) -> Unit

private fun landDetails(land: Landscape, size: Size): Details {
    val w = size.width
    val h = size.height
    val hy = h * HORIZON
    val vx = w * 0.5f   // punto de fuga
    return when (land) {
        Landscape.VALLEY -> {
            // Chacras: cuadrícula en perspectiva (filas más finas hacia el horizonte) con tonos variados
            val rnd = Random(7)
            val palette = listOf(Color(0xFF6E9A4A), Color(0xFF4F7A3A), Color(0xFF9A9A52), Color(0xFF86A45A), Color(0xFF8A7448))
            val rows = 8
            val cells = ArrayList<Triple<Path, Color, Float>>()
            fun xAt(col: Float, t: Float) = vx + col * (w * 0.004f + (w * 0.085f - w * 0.004f) * t)
            for (r in 0 until rows) {
                val t0 = (r.toFloat() / rows).pow(1.7f)
                val t1 = ((r + 1f) / rows).pow(1.7f)
                val y0 = hy + (h - hy) * t0
                val y1 = hy + (h - hy) * t1
                var c = -12f
                while (c < 12f) {
                    val cw = 0.6f + rnd.nextFloat() * 1.2f
                    val path = Path().apply {
                        moveTo(xAt(c, t0), y0); lineTo(xAt(c + cw, t0), y0)
                        lineTo(xAt(c + cw, t1), y1); lineTo(xAt(c, t1), y1); close()
                    }
                    cells += Triple(path, palette[rnd.nextInt(palette.size)], 0.75f + rnd.nextFloat() * 0.4f)
                    c += cw
                }
            }
            // río: se ensancha hacia adelante y serpentea
            val river = Path().apply {
                val left = ArrayList<Offset>(); val right = ArrayList<Offset>()
                var t = 0f
                while (t <= 1.001f) {
                    val y = hy + (h - hy) * t
                    val cx = w * 0.45f - w * 0.20f * t + w * 0.035f * sin(t * 7f) * t
                    val half = w * (0.001f + 0.012f * t)
                    left += Offset(cx - half, y); right += Offset(cx + half, y)
                    t += 0.02f
                }
                moveTo(left[0].x, left[0].y)
                left.forEach { lineTo(it.x, it.y) }
                right.asReversed().forEach { lineTo(it.x, it.y) }
                close()
            }
            val d: Details = { light, night, haze, mist, snow ->
                cells.forEach { (path, base, tone) ->
                    val c = shade(lerp(base, Color(0xFFE6ECF2), snow * 0.75f), light * tone, night, haze, 0.12f, mist)
                    drawPath(path, c.copy(alpha = 0.55f))
                }
                val rc = shade(Color(0xFFA9C2DA), light * 1.2f, night, haze, 0.2f, mist)
                drawPath(river, Brush.verticalGradient(listOf(rc.copy(alpha = 0.25f), rc.copy(alpha = 0.6f)), startY = hy, endY = h))
            }
            d
        }
        Landscape.PUNA -> {
            val rnd = Random(3)
            val tufts = List(90) {
                val t = rnd.nextFloat()
                Triple(rnd.nextFloat() * w, hy + (h - hy) * t * t, 2f + 10f * t * t)
            }
            val d: Details = { light, night, haze, mist, snow ->
                val c = shade(lerp(Color(0xFFD6BE7A), Color(0xFFE6ECF2), snow * 0.7f), light, night, haze, 0.1f, mist)
                tufts.forEach { (x, y, s) ->
                    val a = c.copy(alpha = 0.3f)
                    drawLine(a, Offset(x - s * 0.4f, y), Offset(x - s * 0.1f, y - s), strokeWidth = 1f)
                    drawLine(a, Offset(x, y), Offset(x, y - s * 1.2f), strokeWidth = 1f)
                    drawLine(a, Offset(x + s * 0.4f, y), Offset(x + s * 0.15f, y - s), strokeWidth = 1f)
                }
            }
            d
        }
        Landscape.DESERT -> {
            // ondas de viento sobre la arena
            val rnd = Random(5)
            val ripples = List(26) {
                val t = rnd.nextFloat()
                Triple(rnd.nextFloat() * w, hy + (h - hy) * (0.15f + 0.85f * t * t), w * (0.015f + 0.04f * t))
            }
            val d: Details = { light, night, haze, mist, _ ->
                val c = shade(Color(0xFFF0D2A2), light, night, haze, 0.1f, mist)
                ripples.forEach { (x, y, len) ->
                    drawLine(c.copy(alpha = 0.14f), Offset(x - len, y), Offset(x + len, y - len * 0.08f), strokeWidth = 1f,
                        cap = StrokeCap.Round)
                }
            }
            d
        }
        Landscape.JUNGLE -> {
            // bancos de neblina entre los cerros
            val d: Details = { light, night, haze, mist, _ ->
                val c = lerp(haze, Color(0xFFCAD6D0), 0.35f * (1f - night) * light)
                for ((y0, a) in listOf(0.40f to 0.28f, 0.47f to 0.22f)) {
                    drawRect(
                        Brush.verticalGradient(listOf(Color.Transparent, c.copy(alpha = a), Color.Transparent),
                            startY = h * (y0 - 0.03f), endY = h * (y0 + 0.03f)),
                        topLeft = Offset(0f, h * (y0 - 0.03f)), size = Size(w, h * 0.06f),
                    )
                }
            }
            d
        }
        Landscape.HILLS -> {
            val d: Details = { _, _, _, _, _ -> }
            d
        }
    }
}
