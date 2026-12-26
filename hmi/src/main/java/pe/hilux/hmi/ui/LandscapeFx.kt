package pe.hilux.hmi.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.Landscape
import pe.hilux.hmi.vehicle.WeatherKind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Línea del horizonte, como fracción del alto de la pantalla (queda detrás de la camioneta). */
private const val HORIZON = 0.53f

private fun smooth(a: Float, b: Float, x: Float): Float {
    val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** y en pantalla de un punto del suelo: t = 0 en el horizonte, 1 abajo del todo. */
private fun groundY(h: Float, t: Float) = h * HORIZON + h * (1f - HORIZON) * t

/** Tamaño relativo de un objeto según qué tan cerca está (perspectiva). */
private fun persp(t: Float) = 0.15f + 1.7f * t

// ======================= Luz y color según el clima =======================

/** Estado de la luz para pintar: todo color del paisaje pasa por [of]. */
private class Tint(val light: Float, val night: Float, val haze: Color, val mist: Float, val snow: Float, val wet: Float) {
    /** Cuánto sol directo hay (0 de noche o nublado cerrado, 1 con sol pleno). */
    val sun = ((light - 0.3f) / 0.55f).coerceIn(0f, 1f) * (1f - night) * (1f - mist * 1.5f).coerceIn(0f, 1f)

    fun of(base: Color, depth: Float, snowable: Float = 1f): Color {
        val b = lerp(base, Color(0xFFE6ECF2), (snow * snowable * (1f - depth) * 0.8f).coerceIn(0f, 1f))
        val r = b.red * light * (1f - 0.25f * night)
        val g = b.green * light * (1f - 0.12f * night)
        val bl = b.blue * light * (1f + 0.3f * night)
        val lit = Color(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), bl.coerceIn(0f, 1f))
        return lerp(lit, haze, (depth * (0.55f + mist)).coerceIn(0f, 0.9f))
    }
}

private fun lightFor(a: Ambience) = when {
    a.night -> 0.30f
    a.kind == WeatherKind.CLEAR -> 0.95f
    a.kind == WeatherKind.CLOUDY -> 0.68f
    a.kind == WeatherKind.RAIN -> 0.50f
    a.kind == WeatherKind.STORM -> 0.40f
    else -> 0.80f
}

private fun hazeFor(a: Ambience) = when {
    a.night -> Color(0xFF0C1528)
    a.kind == WeatherKind.CLEAR -> Color(0xFF5B80A8)
    a.kind == WeatherKind.CLOUDY -> Color(0xFF4A5560)
    a.kind == WeatherKind.RAIN -> Color(0xFF2C3846)
    a.kind == WeatherKind.STORM -> Color(0xFF1E2430)
    else -> Color(0xFF6A7682)
}

private fun mistFor(a: Ambience) = when (a.kind) {
    WeatherKind.CLEAR -> 0f; WeatherKind.CLOUDY -> 0.12f; WeatherKind.RAIN -> 0.25f
    WeatherKind.STORM -> 0.3f; WeatherKind.SNOW -> 0.28f
}

// ======================= Capas de cerros =======================

private enum class Ridge { SMOOTH, JAGGED, CANOPY, DUNES, FLAT }

/**
 * Una capa del paisaje. [top] y [amp] en fracciones del alto: la cresta oscila entre top y top+amp.
 * [depth] 0 = cerca, 1 = muy lejos. [snow] = altura relativa de la línea de nieve.
 * [shading] = cuánto se marcan las laderas al sol y en sombra. [env] escala la altura según x.
 */
private class Layer(
    val ridge: Ridge, val top: Float, val amp: Float, val color: Color, val depth: Float, val seed: Int,
    val freq: Float = 1f, val snow: Float? = null, val shading: Float = 0.7f, val env: (Float) -> Float = { 1f },
)

private class Scene(val layers: List<Layer>, val glow: Color)

private fun sceneFor(l: Landscape): Scene = when (l) {
    Landscape.DESERT -> Scene(
        listOf(
            // lomas costeras solo a la derecha: a la izquierda queda el mar
            Layer(Ridge.SMOOTH, 0.36f, 0.13f, Color(0xFFB59173), 0.7f, 3, 0.8f, env = { smooth(0.30f, 0.62f, it) }),
            Layer(Ridge.SMOOTH, 0.43f, 0.10f, Color(0xFFC99A6A), 0.45f, 7, 1.4f, shading = 0.9f, env = { smooth(0.40f, 0.72f, it) }),
            Layer(Ridge.DUNES, 0.535f, 0.05f, Color(0xFFE8B97E), 0.22f, 11, 1.6f, shading = 1.2f),
            Layer(Ridge.DUNES, 0.585f, 0.05f, Color(0xFFF0C48A), 0.08f, 19, 1.1f, shading = 1.2f),
        ),
        glow = Color(0xFFF2C08E),
    )
    Landscape.VALLEY -> Scene(
        listOf(
            Layer(Ridge.JAGGED, 0.17f, 0.23f, Color(0xFF8E95A2), 0.75f, 5, 1.0f, snow = 0.5f, shading = 1f),
            Layer(Ridge.JAGGED, 0.31f, 0.17f, Color(0xFF6F7E50), 0.5f, 9, 1.4f, shading = 1f),
            Layer(Ridge.SMOOTH, 0.43f, 0.10f, Color(0xFF5E9440), 0.28f, 13, 1.8f, shading = 0.8f,
                env = { 0.35f + 0.65f * min(1f, abs(it - 0.5f) * 2.4f) }),
            Layer(Ridge.FLAT, HORIZON, 0f, Color(0xFF72A84C), 0.06f, 17),
        ),
        glow = Color(0xFFA6CBEA),
    )
    Landscape.PUNA -> Scene(
        listOf(
            Layer(Ridge.JAGGED, 0.16f, 0.25f, Color(0xFF969DAA), 0.7f, 21, 0.8f, snow = 0.38f, shading = 1.1f),
            Layer(Ridge.SMOOTH, 0.42f, 0.09f, Color(0xFF907A58), 0.42f, 23, 1.5f, shading = 0.8f),
            Layer(Ridge.FLAT, HORIZON, 0f, Color(0xFFCDAA62), 0.06f, 29),
        ),
        glow = Color(0xFFBAD6F2),
    )
    Landscape.JUNGLE -> Scene(
        listOf(
            Layer(Ridge.SMOOTH, 0.28f, 0.16f, Color(0xFF4F7660), 0.75f, 31, 0.9f),
            Layer(Ridge.CANOPY, 0.36f, 0.13f, Color(0xFF337A3C), 0.5f, 37, 1.3f),
            Layer(Ridge.CANOPY, 0.45f, 0.09f, Color(0xFF2F8232), 0.28f, 41, 1.9f),
            Layer(Ridge.CANOPY, 0.585f, 0.05f, Color(0xFF2C7428), 0.06f, 43, 2.6f, shading = 0.5f),
        ),
        glow = Color(0xFFA8C4B2),
    )
    Landscape.HILLS -> Scene(
        listOf(
            Layer(Ridge.SMOOTH, 0.37f, 0.11f, Color(0xFF708A7E), 0.7f, 47, 0.9f),
            Layer(Ridge.SMOOTH, 0.44f, 0.08f, Color(0xFF5E9A4C), 0.4f, 53, 1.4f),
            Layer(Ridge.SMOOTH, HORIZON, 0.04f, Color(0xFF6AAA52), 0.1f, 59, 1.1f),
        ),
        glow = Color(0xFFB0CFE6),
    )
}

private fun valueNoise(x: Float, seed: Int): Float {
    val i = floor(x).toInt()
    val t = x - i
    fun hash(n: Int): Float {
        var v = n * 374761393 + seed * 668265263
        v = (v xor (v ushr 13)) * 1274126177
        return ((v xor (v ushr 16)) and 0xFFFF) / 32767.5f - 1f
    }
    val u = t * t * (3f - 2f * t)
    return hash(i) * (1f - u) + hash(i + 1) * u
}

/** Detalle de roca: octavas con crestas agudas (0..1). */
private fun fbm(x: Float, seed: Int): Float {
    var sum = 0f; var amp = 0.5f; var fr = 1f
    for (o in 0 until 5) {
        sum += amp * (1f - abs(valueNoise(x * fr, seed + o * 31)))
        amp *= 0.5f; fr *= 2.1f
    }
    return sum / 0.97f
}

/** Altura de la cresta en x (0..1); resultado 0..1. */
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
            0.7f * a.pow(1.8f) + 0.3f * b.pow(2.2f)
        }
        Ridge.JAGGED -> {
            var h = 0f
            for (k in 0 until 4) {
                val freq = (1.2f + k * 1.15f) * f
                val peak = (1f - abs(sin(PI.toFloat() * (x * freq + s * (0.31f + k * 0.17f))))).pow(1.6f)
                h = max(h, peak * (1f - k * 0.18f))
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

/** Una ladera: tramo de cresta que mira al sol (a la derecha) o le da la espalda. */
private class Face(val path: Path, val lit: Boolean, val y0: Float, val y1: Float)

/** Geometría de una capa ya calculada para un tamaño de pantalla. */
private class Geo(val ys: FloatArray, val step: Float, val fill: Path, val faces: List<Face>, val snow: Path?, val top: Float) {
    fun yAt(x: Float) = ys[(x / step).roundToInt().coerceIn(0, ys.size - 1)]
}

private fun buildGeo(l: Layer, size: Size): Geo {
    val w = size.width
    val h = size.height
    val step = 4f
    val n = (w / step).toInt() + 2
    val ys = FloatArray(n) { i ->
        val u = i * step / w
        (l.top + l.amp * (1f - ridgeHeight(l.ridge, u, l.seed, l.freq) * l.env(u))) * h
    }
    val fill = Path().apply {
        moveTo(0f, h)
        for (i in 0 until n) lineTo(i * step, ys[i])
        lineTo((n - 1) * step, h); close()
    }
    val faces = ArrayList<Face>()
    if (l.ridge != Ridge.FLAT && l.shading > 0f) {
        val depthPx = l.amp * h * 0.9f + h * 0.015f
        var start = 0
        var lit = ys[1] >= ys[0]
        for (i in 1 until n) {
            val now = if (ys[i] == ys[i - 1]) lit else ys[i] > ys[i - 1]  // baja hacia la derecha = mira al sol
            val end = i == n - 1
            if (now != lit || end) {
                val last = if (end) i else i - 1
                if (last > start) {
                    val p = Path()
                    p.moveTo(start * step, ys[start])
                    var y0 = ys[start]; var y1 = ys[start]
                    for (k in start..last) { p.lineTo(k * step, ys[k]); y0 = min(y0, ys[k]); y1 = max(y1, ys[k]) }
                    // el fondo de la ladera se afina hacia los extremos: sigue la forma del cerro, sin bordes verticales
                    val span = (last - start).toFloat()
                    for (k in last downTo start) {
                        val u = (k - start) / span
                        p.lineTo(k * step, ys[k] + depthPx * sin(PI.toFloat() * u).pow(0.6f))
                    }
                    p.close()
                    faces += Face(p, lit, y0, y1 + depthPx)
                }
                start = last; lit = now
            }
        }
    }
    val snow = l.snow?.let { level ->
        Path().apply {
            moveTo(0f, ys[0])
            for (i in 0 until n) lineTo(i * step, ys[i])
            for (i in n - 1 downTo 0) {
                val u = i * step / w
                val line = level + 0.08f * sin(u * 61f + l.seed) + 0.05f * sin(u * 137f + 2f * l.seed)
                lineTo(i * step, max(ys[i], (l.top + l.amp * (1f - line)) * h))
            }
            close()
        }
    }
    return Geo(ys, step, fill, faces, snow, l.top * h)
}

// ======================= Elementos de cada lugar =======================

/** Detalles de un paisaje: [back] antes de la capa i, [front] encima (estático), [life] animado cada cuadro. */
private abstract class Props {
    open fun DrawScope.back(i: Int, t: Tint) {}
    open fun DrawScope.front(t: Tint) {}
    open fun DrawScope.life(t: Tint, time: Float) {}
}

private fun DrawScope.bird(x: Float, y: Float, span: Float, flap: Float, color: Color, stroke: Float) {
    val wingY = y - span * 0.35f * flap
    val p = Path().apply {
        moveTo(x - span, wingY)
        quadraticBezierTo(x - span * 0.4f, y - span * 0.25f, x, y)
        quadraticBezierTo(x + span * 0.4f, y - span * 0.25f, x + span, wingY)
    }
    drawPath(p, color, style = Stroke(stroke, cap = StrokeCap.Round))
}

/** Bandada en V que cruza la pantalla cada [period] s (descansa entre pasadas). */
private fun DrawScope.flock(time: Float, t: Tint, y: Float, x0: Float, x1: Float, n: Int, period: Float, seed: Int, span: Float) {
    if (t.wet > 0.5f || t.night > 0.6f) return
    val cyc = (time / period + seed * 0.37f) % 1f
    if (cyc > 0.75f) return
    val p = cyc / 0.75f
    val cx = x0 + (x1 - x0) * p
    val col = Color(0xFF1A2230).copy(alpha = 0.75f * (1f - t.night))
    for (i in 0 until n) {
        val row = (i + 1) / 2
        val side = if (i % 2 == 0) 1 else -1
        val bx = cx - row * span * 2.2f * (if (x1 > x0) 1f else -1f)
        val by = y + side * row * span * 1.3f + sin(time * 0.7f + i) * span * 0.4f
        bird(bx, by, span, sin(time * 7f + i * 1.3f), col, 1.5f)
    }
}

/** Destellos del sol sobre el agua. */
private fun DrawScope.glints(pts: List<Offset>, t: Tint, time: Float, len: Float) {
    val k = t.sun * (1f - t.wet * 0.7f) + t.night * 0.15f
    if (k < 0.02f) return
    pts.forEachIndexed { i, p ->
        val a = sin(time * 2.3f + i * 1.91f).coerceAtLeast(0f).pow(6) * k
        if (a > 0.02f) drawLine(Color.White.copy(alpha = a * 0.7f), Offset(p.x - len * 0.25f, p.y), Offset(p.x + len * 0.25f, p.y), 1.4f, StrokeCap.Round)
    }
}

/** Sombras de nubes que pasan por el suelo. */
private fun DrawScope.cloudShadows(t: Tint, time: Float) {
    if (t.sun < 0.15f) return
    val w = size.width
    val h = size.height
    for (k in 0 until 3) {
        val x = ((time * 0.010f + k * 0.41f) % 1.5f - 0.25f) * w
        val tt = 0.10f + k * 0.17f
        val y = groundY(h, tt)
        val rx = w * 0.16f * persp(tt)
        scale(1f, 0.16f, pivot = Offset(x, y)) {
            drawCircle(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.28f * t.sun), Color.Transparent), Offset(x, y), rx), rx, Offset(x, y))
        }
    }
}

// ---------- Valle andino ----------

private class House(val x: Float, val y: Float, val ww: Float, val hh: Float, val wall: Color, val church: Boolean)

private class ValleyProps(size: Size, geos: List<Geo>) : Props() {
    val w = size.width
    val h = size.height
    val hy = h * HORIZON
    val cells = ArrayList<Triple<Path, Color, Float>>()
    val river: Path
    val riverPts = ArrayList<Offset>()
    val items = ArrayList<Pair<Float, DrawScope.(Tint) -> Unit>>()
    val windows = ArrayList<Offset>()
    val chimneys = ArrayList<Offset>()
    val hillLights = ArrayList<Offset>()

    init {
        val rnd = Random(7)
        // chacras: cuadrícula en perspectiva
        val palette = listOf(Color(0xFF79AC4E), Color(0xFF557F3A), Color(0xFFB0A653), Color(0xFF8CB55C), Color(0xFF9A7C4C), Color(0xFF6A9A3E))
        val vx = w * 0.5f
        fun xAt(col: Float, t: Float) = vx + col * (w * 0.004f + (w * 0.085f - w * 0.004f) * t)
        val rows = 9
        for (r in 0 until rows) {
            val t0 = (r.toFloat() / rows).pow(1.7f)
            val t1 = ((r + 1f) / rows).pow(1.7f)
            var c = -12f
            while (c < 12f) {
                val cw = 0.6f + rnd.nextFloat() * 1.2f
                val path = Path().apply {
                    moveTo(xAt(c, t0), groundY(h, t0)); lineTo(xAt(c + cw, t0), groundY(h, t0))
                    lineTo(xAt(c + cw, t1), groundY(h, t1)); lineTo(xAt(c, t1), groundY(h, t1)); close()
                }
                cells += Triple(path, palette[rnd.nextInt(palette.size)], 0.8f + rnd.nextFloat() * 0.35f)
                c += cw
            }
        }
        // río (como el Mantaro): se ensancha hacia adelante y serpentea
        val left = ArrayList<Offset>(); val right = ArrayList<Offset>()
        var t = 0f
        while (t <= 1.001f) {
            val y = groundY(h, t)
            val cx = w * 0.45f - w * 0.20f * t + w * 0.035f * sin(t * 7f) * t
            val half = w * (0.001f + 0.013f * t)
            left += Offset(cx - half, y); right += Offset(cx + half, y)
            if (t > 0.03f) riverPts += Offset(cx + (rnd.nextFloat() - 0.5f) * half, y)
            t += 0.025f
        }
        river = Path().apply {
            moveTo(left[0].x, left[0].y)
            left.forEach { lineTo(it.x, it.y) }
            right.asReversed().forEach { lineTo(it.x, it.y) }
            close()
        }
        // pueblitos de adobe con techo de teja (a los lados de la camioneta) e iglesia
        val walls = listOf(Color(0xFFC9A880), Color(0xFFE6DFD0), Color(0xFFB98F68), Color(0xFFD8C29A))
        fun town(cx: Float, tc: Float, n: Int, church: Boolean) {
            for (k in 0 until n) {
                val tt = tc + rnd.nextFloat() * 0.07f
                val s = h * 0.024f * persp(tt)
                val hs = House(cx + (rnd.nextFloat() - 0.5f) * w * 0.08f, groundY(h, tt), s * (1.3f + rnd.nextFloat() * 0.7f),
                    s * (0.65f + rnd.nextFloat() * 0.2f), walls[rnd.nextInt(walls.size)], church && k == 0)
                items += hs.y to { tint -> house(hs, tint) }
                windows += Offset(hs.x + hs.ww * 0.57f, hs.y - hs.hh * 0.56f)
                if (k % 2 == 1) chimneys += Offset(hs.x + hs.ww * 0.75f, hs.y - hs.hh * 1.5f)
            }
        }
        town(w * 0.30f, 0.04f, 7, true)
        town(w * 0.71f, 0.07f, 6, false)
        // arboledas de eucalipto
        for ((x0, x1, tt) in listOf(Triple(0.23f, 0.35f, 0.13f), Triple(0.64f, 0.78f, 0.16f), Triple(0.38f, 0.45f, 0.02f),
            Triple(0.56f, 0.63f, 0.03f), Triple(0.24f, 0.30f, 0.30f), Triple(0.72f, 0.79f, 0.34f))) {
            var x = x0 * w
            while (x < x1 * w) {
                val th = h * 0.055f * persp(tt) * (0.75f + rnd.nextFloat() * 0.5f)
                val y = groundY(h, tt + rnd.nextFloat() * 0.015f)
                val xx = x
                items += y to { tint -> eucalyptus(xx, y, th, tint) }
                x += th * (0.22f + rnd.nextFloat() * 0.25f)
            }
        }
        items.sortBy { it.first }
        // luces de casitas en las faldas (de noche)
        val g = geos[2]
        repeat(36) {
            val x = if (it % 2 == 0) w * (0.2f + rnd.nextFloat() * 0.2f) else w * (0.6f + rnd.nextFloat() * 0.2f)
            val top = g.yAt(x)
            hillLights += Offset(x, top + (hy - top) * (0.2f + rnd.nextFloat() * 0.75f))
        }
    }

    fun DrawScope.house(hs: House, t: Tint) {
        val wall = t.of(hs.wall, 0.12f)
        val roof = t.of(Color(0xFFA54A2E), 0.12f)
        val top = hs.y - hs.hh
        drawRect(wall, Offset(hs.x, top), Size(hs.ww, hs.hh))
        drawRect(Color.Black.copy(alpha = 0.18f + 0.2f * t.sun), Offset(hs.x + hs.ww * 0.72f, top), Size(hs.ww * 0.28f, hs.hh))
        val rh = hs.hh * 0.55f
        drawPath(Path().apply {
            moveTo(hs.x - hs.ww * 0.08f, top); lineTo(hs.x + hs.ww * 1.08f, top)
            lineTo(hs.x + hs.ww * 0.88f, top - rh); lineTo(hs.x + hs.ww * 0.12f, top - rh); close()
        }, roof)
        drawRect(Color(0xFF2A1E18), Offset(hs.x + hs.ww * 0.18f, hs.y - hs.hh * 0.6f), Size(hs.ww * 0.14f, hs.hh * 0.6f))
        drawRect(Color(0xFF2A2420), Offset(hs.x + hs.ww * 0.5f, hs.y - hs.hh * 0.7f), Size(hs.ww * 0.14f, hs.hh * 0.28f))
        if (hs.church) {
            // torre del campanario con cúpula y cruz
            val tw = hs.ww * 0.38f
            val tx = hs.x + hs.ww * 1.05f
            val th = hs.hh * 2.4f
            val white = t.of(Color(0xFFF0ECE2), 0.12f)
            drawRect(white, Offset(tx, hs.y - th), Size(tw, th))
            drawRect(Color.Black.copy(alpha = 0.2f + 0.2f * t.sun), Offset(tx + tw * 0.65f, hs.y - th), Size(tw * 0.35f, th))
            drawRect(Color(0xFF2A2420), Offset(tx + tw * 0.3f, hs.y - th * 0.82f), Size(tw * 0.4f, th * 0.14f))
            drawCircle(white, tw * 0.5f, Offset(tx + tw / 2, hs.y - th))
            drawLine(white, Offset(tx + tw / 2, hs.y - th - tw * 0.5f), Offset(tx + tw / 2, hs.y - th - tw * 1.3f), 1.5f)
            drawLine(white, Offset(tx + tw * 0.3f, hs.y - th - tw * 1.05f), Offset(tx + tw * 0.7f, hs.y - th - tw * 1.05f), 1.5f)
        }
    }

    fun DrawScope.eucalyptus(x: Float, y: Float, th: Float, t: Tint) {
        val tw = th * 0.34f
        drawLine(t.of(Color(0xFF9C8F7C), 0.12f), Offset(x, y), Offset(x, y - th * 0.4f), max(1f, tw * 0.12f))
        drawOval(t.of(Color(0xFF34552F), 0.12f), Offset(x - tw / 2, y - th), Size(tw, th * 0.72f))
        drawOval(t.of(Color(0xFF5C8A44), 0.12f).copy(alpha = 0.35f + 0.5f * t.sun), Offset(x - tw * 0.05f, y - th * 0.95f), Size(tw * 0.5f, th * 0.5f))
    }

    override fun DrawScope.front(t: Tint) {
        cells.forEach { (path, base, tone) ->
            val c = t.of(base, 0.1f)
            drawPath(path, Color((c.red * tone).coerceIn(0f, 1f), (c.green * tone).coerceIn(0f, 1f), (c.blue * tone).coerceIn(0f, 1f)).copy(alpha = 0.65f))
        }
        val rc = lerp(t.of(Color(0xFF9FC0DE), 0.15f), t.haze, 0.2f)
        drawPath(river, Brush.verticalGradient(listOf(rc.copy(alpha = 0.5f), rc), startY = hy, endY = h))
        items.forEach { (_, d) -> d(t) }
    }

    override fun DrawScope.life(t: Tint, time: Float) {
        cloudShadows(t, time)
        glints(riverPts, t, time, w * 0.006f)
        // humo de las chimeneas
        chimneys.forEachIndexed { ci, c ->
            for (j in 0 until 6) {
                val p = (time * 0.12f + j / 6f + ci * 0.13f) % 1f
                val r = 1.5f + p * 7f
                val x = c.x + sin(p * 6f + time + ci) * w * 0.003f + p * w * 0.012f
                drawCircle(Color(0xFFD8DDE2).copy(alpha = (1f - p) * 0.22f * (1f - t.wet * 0.6f) * (0.4f + t.light * 0.6f)), r, Offset(x, c.y - p * h * 0.07f))
            }
        }
        // de noche: ventanas encendidas y luces en las faldas
        if (t.night > 0.05f) {
            windows.forEachIndexed { i, p ->
                val a = t.night * (0.7f + 0.3f * sin(time * 1.7f + i * 2.3f))
                drawCircle(Color(0xFFFFC46A).copy(alpha = a * 0.35f), 6f, p)
                drawCircle(Color(0xFFFFD58A).copy(alpha = a), 1.8f, p)
            }
            hillLights.forEachIndexed { i, p ->
                val a = (t.night * (0.5f + 0.5f * sin(time * (0.8f + i % 5 * 0.3f) + i))).coerceIn(0f, 1f)
                drawCircle(Color(0xFFFFD08A).copy(alpha = a * 0.9f), 1.3f, p)
            }
        }
        flock(time, t, h * 0.24f, -0.05f * w, 1.05f * w, 7, 38f, 1, w * 0.006f)
    }
}

// ---------- Costa desértica ----------

private class DesertProps(size: Size, geos: List<Geo>) : Props() {
    val w = size.width
    val h = size.height
    val seaTop = h * 0.49f
    val seaBottom = h * 0.535f
    val seaPts = ArrayList<Offset>()
    val cityLights = ArrayList<Offset>()
    val trees = ArrayList<Triple<Float, Float, Float>>()
    val streaks = ArrayList<Triple<Float, Float, Float>>()
    val shrubs = ArrayList<Triple<Float, Float, Float>>()

    init {
        val rnd = Random(5)
        repeat(40) {
            val u = rnd.nextFloat()
            seaPts += Offset(u * u * w * 0.55f, seaTop + rnd.nextFloat() * (seaBottom - seaTop - h * 0.005f))
        }
        repeat(70) { cityLights += Offset(rnd.nextFloat().pow(1.4f) * w * 0.5f, seaTop - rnd.nextFloat() * h * 0.006f) }
        // huarangos sobre las dunas
        for (x in listOf(0.27f, 0.70f, 0.78f, 0.34f)) {
            val g = if (x < 0.5f) geos[3] else geos[2]
            val y = g.yAt(x * w) + h * 0.008f
            trees += Triple(x * w, y, h * (if (g === geos[3]) 0.05f else 0.035f))
        }
        repeat(40) {
            val x = rnd.nextFloat() * w
            val g = if (rnd.nextBoolean()) geos[2] else geos[3]
            shrubs += Triple(x, g.yAt(x) + h * (0.006f + rnd.nextFloat() * 0.04f), 1.5f + rnd.nextFloat() * 2.5f)
        }
        repeat(22) { streaks += Triple(rnd.nextFloat(), 0.58f + rnd.nextFloat() * 0.35f, 0.04f + rnd.nextFloat() * 0.05f) }
    }

    override fun DrawScope.back(i: Int, t: Tint) {
        if (i == 1) {
            // resplandor naranja de la ciudad sobre el mar (Lima de noche)
            if (t.night > 0.05f) {
                val c = Offset(w * 0.15f, seaTop)
                drawCircle(Brush.radialGradient(listOf(Color(0xFFE88A3A).copy(alpha = 0.45f * t.night), Color.Transparent), c, w * 0.42f), w * 0.42f, c)
            }
            // el mar
            val sea = t.of(Color(0xFF2E78A8), 0.35f)
            val far = lerp(sea, t.haze, 0.45f)
            val mid = lerp(far, sea, 0.5f)
            drawRect(Brush.horizontalGradient(0f to mid, 0.62f to mid, 1f to mid.copy(alpha = 0f), startX = 0f, endX = w * 0.6f),
                Offset(0f, seaTop), Size(w * 0.6f, seaBottom - seaTop))
            drawLine(Brush.horizontalGradient(listOf(lerp(far, Color.White, 0.25f * (1f - t.night)), Color.Transparent), startX = 0f, endX = w * 0.5f), Offset(0f, seaTop), Offset(w * 0.5f, seaTop), 1.2f)
        }
    }

    override fun DrawScope.front(t: Tint) {
        val col = t.of(Color(0xFF55602F), 0.15f)
        shrubs.forEach { (x, y, r) -> drawOval(t.of(Color(0xFF7A6E3E), 0.15f).copy(alpha = 0.7f), Offset(x - r * 1.5f, y - r), Size(r * 3f, r * 1.4f)) }
        trees.forEach { (x, y, s) ->
            // huarango: tronco que se abre y copa ancha y plana
            drawLine(t.of(Color(0xFF4A3A2A), 0.15f), Offset(x, y), Offset(x - s * 0.15f, y - s * 0.55f), s * 0.08f, StrokeCap.Round)
            drawLine(t.of(Color(0xFF4A3A2A), 0.15f), Offset(x, y), Offset(x + s * 0.2f, y - s * 0.5f), s * 0.07f, StrokeCap.Round)
            drawOval(col, Offset(x - s * 0.75f, y - s * 0.85f), Size(s * 1.5f, s * 0.42f))
            drawOval(col, Offset(x - s * 0.45f, y - s * 1.0f), Size(s * 0.8f, s * 0.35f))
            drawOval(lerp(col, Color(0xFFB8B070), 0.3f * t.sun), Offset(x - s * 0.1f, y - s * 0.98f), Size(s * 0.55f, s * 0.22f))
        }
    }

    override fun DrawScope.life(t: Tint, time: Float) {
        glints(seaPts, t, time, w * 0.007f)
        // espuma de las olas en la orilla
        val foam = Color.White.copy(alpha = 0.35f * (0.4f + t.light * 0.6f))
        var x = 0f
        while (x < w * 0.5f) {
            val a = (0.5f + 0.5f * sin(x * 0.045f - time * 1.6f)) * (1f - x / (w * 0.5f))
            drawLine(foam.copy(alpha = foam.alpha * a), Offset(x, seaBottom - 2f), Offset(x + 10f, seaBottom - 2f), 1.5f)
            x += 12f
        }
        // luces de la ciudad a lo largo de la costa
        if (t.night > 0.05f) cityLights.forEachIndexed { i, p ->
            val a = (t.night * (0.6f + 0.4f * sin(time * 2f + i * 1.7f))).coerceIn(0f, 1f)
            drawCircle(Color(0xFFFFC27A).copy(alpha = a), 1.2f, p)
        }
        // arena que vuela con el viento
        val sand = Color(0xFFF5DDB0).copy(alpha = (0.16f * (1f - t.wet) * (0.3f + t.light)).coerceIn(0f, 1f))
        streaks.forEachIndexed { i, (x0, y0, len) ->
            val sx = ((x0 + time * (0.05f + (i % 4) * 0.02f)) % 1.2f - 0.1f) * w
            val sy = h * y0 + sin(time * 2f + i) * 3f
            drawLine(sand, Offset(sx, sy), Offset(sx + len * w, sy - 2f), 1f, StrokeCap.Round)
        }
        // espejismo de calor sobre el horizonte
        if (t.sun > 0.4f) for (k in 0 until 3) {
            val y = h * (0.545f + k * 0.012f)
            val p = Path().apply {
                moveTo(w * 0.3f, y)
                var xx = w * 0.3f
                while (xx < w * 0.75f) { xx += 8f; lineTo(xx, y + sin(xx * 0.05f + time * 3f + k) * 1.5f) }
            }
            drawPath(p, Color.White.copy(alpha = 0.05f * t.sun), style = Stroke(2f))
        }
        // gaviotas sobre el mar
        flock(time, t, h * 0.40f, w * 0.55f, -0.05f * w, 4, 30f, 2, w * 0.005f)
    }
}

// ---------- Puna ----------

private class Alpaca(val x: Float, val y: Float, val s: Float, val dir: Float, val grazing: Boolean, val color: Color)

private class PunaProps(size: Size) : Props() {
    val w = size.width
    val h = size.height
    val hy = h * HORIZON
    val lake: Path
    val lakePts = ArrayList<Offset>()
    val alpacas = ArrayList<Alpaca>()
    val tufts = ArrayList<Triple<Float, Float, Float>>()

    init {
        val rnd = Random(3)
        lake = Path().apply {
            val x0 = w * 0.60f
            moveTo(x0, hy + h * 0.004f)
            lineTo(w * 1.02f, hy + h * 0.004f)
            lineTo(w * 1.02f, hy + h * 0.05f)
            var x = w * 1.02f
            while (x > x0) {
                x -= 10f
                val u = (x - x0) / (w - x0)
                lineTo(x, hy + h * (0.006f + 0.045f * smooth(0f, 0.5f, u)) + sin(x * 0.03f) * 2f)
            }
            close()
        }
        repeat(30) {
            val x = w * (0.66f + rnd.nextFloat() * 0.34f)
            lakePts += Offset(x, hy + h * (0.008f + rnd.nextFloat() * 0.035f))
        }
        val fleece = listOf(Color(0xFFF2EEE6), Color(0xFFDCCAA6), Color(0xFF8A5A3A), Color(0xFF3E3029), Color(0xFFF2EEE6))
        fun herd(x0: Float, x1: Float, t0: Float, t1: Float, n: Int) = repeat(n) {
            val tt = t0 + rnd.nextFloat() * (t1 - t0)
            alpacas += Alpaca(w * (x0 + rnd.nextFloat() * (x1 - x0)), groundY(h, tt), h * 0.03f * persp(tt),
                if (rnd.nextBoolean()) 1f else -1f, rnd.nextFloat() < 0.4f, fleece[rnd.nextInt(fleece.size)])
        }
        herd(0.25f, 0.36f, 0.10f, 0.30f, 6)
        herd(0.64f, 0.74f, 0.18f, 0.32f, 4)
        alpacas.sortBy { it.y }
        repeat(110) {
            val tt = rnd.nextFloat()
            tufts += Triple(rnd.nextFloat() * w, groundY(h, tt * tt), 2f + 11f * tt * tt)
        }
    }

    fun DrawScope.alpaca(a: Alpaca, t: Tint) {
        val c = t.of(a.color, 0.1f, 0f)
        val dark = lerp(c, Color.Black, 0.45f)
        val s = a.s
        val sw = max(1f, s * 0.09f)
        for (lx in listOf(-0.33f, -0.18f, 0.2f, 0.34f)) drawLine(dark, Offset(a.x + lx * s, a.y - s * 0.55f), Offset(a.x + lx * s, a.y), sw)
        drawOval(c, Offset(a.x - s * 0.5f, a.y - s * 0.98f), Size(s, s * 0.52f))
        val nx = a.x + a.dir * s * 0.4f
        if (a.grazing) {
            drawLine(c, Offset(nx, a.y - s * 0.8f), Offset(a.x + a.dir * s * 0.75f, a.y - s * 0.22f), s * 0.2f, StrokeCap.Round)
            drawOval(c, Offset(a.x + a.dir * s * 0.75f - s * 0.12f, a.y - s * 0.26f), Size(s * 0.24f, s * 0.18f))
        } else {
            val hx = a.x + a.dir * s * 0.52f
            drawLine(c, Offset(nx, a.y - s * 0.8f), Offset(hx, a.y - s * 1.55f), s * 0.2f, StrokeCap.Round)
            drawOval(c, Offset(hx - s * 0.1f + a.dir * s * 0.06f, a.y - s * 1.66f), Size(s * 0.26f, s * 0.17f))
            drawLine(c, Offset(hx - a.dir * s * 0.03f, a.y - s * 1.62f), Offset(hx - a.dir * s * 0.05f, a.y - s * 1.8f), sw)
        }
    }

    override fun DrawScope.front(t: Tint) {
        val water = t.of(Color(0xFF3F7CB0), 0.25f, 0f)
        drawPath(lake, Brush.verticalGradient(listOf(lerp(water, Color(0xFFD6E2F0), 0.35f * (1f - t.night)), water), startY = hy, endY = hy + h * 0.05f))
        alpacas.forEach { alpaca(it, t) }
    }

    override fun DrawScope.life(t: Tint, time: Float) {
        glints(lakePts, t, time, w * 0.006f)
        // el ichu se mece con el viento
        val c = t.of(Color(0xFFE2C680), 0.08f).copy(alpha = 0.45f)
        tufts.forEach { (x, y, s) ->
            val sway = sin(time * 1.4f + x * 0.015f) * s * 0.3f
            drawLine(c, Offset(x - s * 0.4f, y), Offset(x - s * 0.15f + sway, y - s), 1f)
            drawLine(c, Offset(x, y), Offset(x + sway, y - s * 1.2f), 1f)
            drawLine(c, Offset(x + s * 0.4f, y), Offset(x + s * 0.15f + sway, y - s), 1f)
        }
        // cóndor planeando en círculos
        if (t.night < 0.6f && t.wet < 0.5f) {
            val a = time * 0.11f
            val cx = w * 0.58f + cos(a) * w * 0.12f
            val cy = h * 0.19f + sin(a) * h * 0.035f
            val span = w * 0.028f * (0.85f + 0.15f * sin(a))
            val bank = sin(a) * span * 0.12f
            val col = Color(0xFF15171C).copy(alpha = 0.9f * (1f - t.night))
            val p = Path().apply {
                moveTo(cx - span, cy - span * 0.06f - bank)
                quadraticBezierTo(cx - span * 0.45f, cy - span * 0.18f, cx, cy)
                quadraticBezierTo(cx + span * 0.45f, cy - span * 0.18f, cx + span, cy - span * 0.06f + bank)
            }
            drawPath(p, col, style = Stroke(span * 0.13f, cap = StrokeCap.Round))
            drawCircle(Color.White.copy(alpha = 0.6f * (1f - t.night)), span * 0.06f, Offset(cx, cy - span * 0.02f)) // collar blanco
        }
    }
}

// ---------- Selva ----------

private class JungleProps(size: Size) : Props() {
    val w = size.width
    val h = size.height
    val river: Path
    val riverPts = ArrayList<Offset>()
    val flies = ArrayList<Triple<Float, Float, Float>>()

    init {
        val rnd = Random(11)
        // río amazónico: cinta ancha que serpentea en el fondo del valle, de lado a lado
        val top = ArrayList<Offset>(); val bottom = ArrayList<Offset>()
        var u = 0f
        while (u <= 1.001f) {
            val x = w * (-0.05f + 1.1f * u)
            val y = h * (0.535f + 0.010f * sin(u * 8f) + 0.012f * u)
            val half = h * (0.005f + 0.008f * sin(PI.toFloat() * u))
            top += Offset(x, y - half); bottom += Offset(x, y + half)
            if (u > 0.05f && u < 0.95f) riverPts += Offset(x, y + (rnd.nextFloat() - 0.5f) * half)
            u += 0.02f
        }
        river = Path().apply {
            moveTo(top[0].x, top[0].y)
            top.forEach { lineTo(it.x, it.y) }
            bottom.asReversed().forEach { lineTo(it.x, it.y) }
            close()
        }
        repeat(30) { flies += Triple(0.22f + rnd.nextFloat() * 0.56f, rnd.nextFloat(), rnd.nextFloat() * 6.28f) }
    }

    fun DrawScope.palm(bx: Float, topY: Float, lean: Float, t: Tint) {
        val col = t.of(Color(0xFF1E3D22), 0.04f)
        val top = Offset(bx + lean, topY)
        drawPath(Path().apply { moveTo(bx, h); quadraticBezierTo(bx + lean * 0.2f, (h + topY) / 2, top.x, top.y) },
            t.of(Color(0xFF3A3326), 0.04f), style = Stroke(w * 0.006f, cap = StrokeCap.Round))
        val len = w * 0.06f
        for (k in 0 until 5) {
            for (side in listOf(-1f, 1f)) {
                val ang = PI.toFloat() * (0.05f + k * 0.11f)  // abanico de hojas
                val dx = cos(ang) * len * side
                val dy = -sin(ang) * len * 0.5f
                val end = Offset(top.x + dx, top.y + dy + len * 0.45f)
                val ctrl = Offset(top.x + dx * 0.5f, top.y + dy - len * 0.2f)
                drawPath(Path().apply { moveTo(top.x, top.y); quadraticBezierTo(ctrl.x, ctrl.y, end.x, end.y) }, col,
                    style = Stroke(w * 0.0045f, cap = StrokeCap.Round))
            }
        }
    }

    override fun DrawScope.back(i: Int, t: Tint) {
        if (i == 3) {
            val water = t.of(Color(0xFFB0874E), 0.25f, 0f)
            drawPath(river, Brush.verticalGradient(listOf(lerp(water, t.of(Color(0xFFCFE0EC), 0.3f, 0f), 0.3f), water), startY = h * 0.52f, endY = h * 0.56f))
        }
    }

    override fun DrawScope.front(t: Tint) {
        palm(w * 0.25f, h * 0.36f, w * 0.03f, t)
        palm(w * 0.775f, h * 0.31f, -w * 0.04f, t)
        palm(w * 0.70f, h * 0.46f, w * 0.02f, t)
    }

    override fun DrawScope.life(t: Tint, time: Float) {
        glints(riverPts, t, time, w * 0.006f)
        // neblina que avanza entre los cerros
        val mc = lerp(t.haze, Color(0xFFDCE6E0), 0.45f * t.light * (1f - t.night))
        for (k in 0 until 6) {
            val x = ((k * 0.23f + time * 0.005f * (1 + k % 3)) % 1.4f - 0.2f) * w
            val y = h * (0.40f + (k % 3) * 0.045f)
            val r = w * 0.22f
            scale(1f, 0.16f, pivot = Offset(x, y)) {
                drawCircle(Brush.radialGradient(listOf(mc.copy(alpha = (0.32f + t.mist * 0.3f).coerceAtMost(1f)), Color.Transparent), Offset(x, y), r), r, Offset(x, y))
            }
        }
        // loros cruzando (rojo y verde)
        if (t.night < 0.6f && t.wet < 0.5f) {
            val cyc = (time / 26f) % 1f
            if (cyc < 0.6f) {
                val p = cyc / 0.6f
                for (i in 0 until 3) {
                    val x = w * (1.05f - 1.1f * p) + i * w * 0.02f
                    val y = h * (0.30f + 0.03f * sin(p * 9f + i)) + i * h * 0.012f
                    bird(x, y, w * 0.006f, sin(time * 11f + i * 2f), if (i == 1) Color(0xFF3FA34A) else Color(0xFFD8402E), 2f)
                }
            }
        }
        // luciérnagas
        if (t.night > 0.05f) flies.forEach { (x0, y0, ph) ->
            val x = (x0 + 0.02f * sin(time * 0.3f + ph)) * w
            val y = h * (0.60f + y0 * 0.3f + 0.01f * sin(time * 0.5f + ph))
            val a = t.night * sin(time * 1.5f + ph * 3f).coerceAtLeast(0f).pow(3)
            drawCircle(Color(0xFFD8FF7A).copy(alpha = a * 0.3f), 6f, Offset(x, y))
            drawCircle(Color(0xFFEFFFB0).copy(alpha = a), 1.6f, Offset(x, y))
        }
    }
}

// ---------- Campo ----------

private class HillsProps(size: Size, geos: List<Geo>) : Props() {
    val w = size.width
    val h = size.height
    val trees = ArrayList<Triple<Float, Float, Float>>()
    val posts = ArrayList<Pair<Float, Float>>()

    init {
        val rnd = Random(13)
        repeat(26) {
            val x = w * (if (it % 2 == 0) 0.2f + rnd.nextFloat() * 0.2f else 0.6f + rnd.nextFloat() * 0.2f)
            val g = if (it % 3 == 0) geos[1] else geos[2]
            val y = g.yAt(x) + h * rnd.nextFloat() * 0.03f
            trees += Triple(x, y, h * (if (g === geos[1]) 0.018f else 0.03f) * (0.8f + rnd.nextFloat() * 0.4f))
        }
        trees.sortBy { it.second }
        var x = w * 0.2f
        while (x < w * 0.8f) { posts += x to groundY(h, 0.18f); x += w * 0.025f }
    }

    override fun DrawScope.front(t: Tint) {
        trees.forEach { (x, y, s) ->
            drawLine(t.of(Color(0xFF5A4630), 0.1f), Offset(x, y), Offset(x, y - s * 0.5f), max(1f, s * 0.12f))
            drawCircle(t.of(Color(0xFF3C6A32), 0.1f), s * 0.45f, Offset(x, y - s * 0.75f))
            drawCircle(t.of(Color(0xFF6A9A48), 0.1f).copy(alpha = 0.3f + 0.5f * t.sun), s * 0.22f, Offset(x + s * 0.12f, y - s * 0.88f))
        }
        val pc = t.of(Color(0xFF8A7458), 0.1f)
        posts.forEach { (x, y) -> drawLine(pc, Offset(x, y), Offset(x, y - h * 0.018f), 2f) }
        drawLine(pc, Offset(posts.first().first, posts.first().second - h * 0.012f), Offset(posts.last().first, posts.last().second - h * 0.012f), 1f)
    }

    override fun DrawScope.life(t: Tint, time: Float) {
        cloudShadows(t, time)
        flock(time, t, h * 0.26f, -0.05f * w, 1.05f * w, 5, 34f, 3, w * 0.006f)
    }
}

private fun propsFor(land: Landscape, size: Size, geos: List<Geo>): Props = when (land) {
    Landscape.VALLEY -> ValleyProps(size, geos)
    Landscape.DESERT -> DesertProps(size, geos)
    Landscape.PUNA -> PunaProps(size)
    Landscape.JUNGLE -> JungleProps(size)
    Landscape.HILLS -> HillsProps(size, geos)
}

/** Geometría y detalles de un paisaje, recalculados solo si cambia el tamaño. */
private class World(val land: Landscape) {
    val scene = sceneFor(land)
    private var size = Size.Zero
    lateinit var geos: List<Geo>
    lateinit var props: Props

    fun ensure(s: Size) {
        if (s != size) {
            size = s
            geos = scene.layers.map { buildGeo(it, s) }
            props = propsFor(land, s, geos)
        }
    }
}

private fun DrawScope.drawStatic(world: World, t: Tint) {
    val h = size.height
    val hy = h * HORIZON
    // brillo del cielo sobre el horizonte, con el color propio del lugar
    val glowA = (0.5f * t.sun + 0.15f * (1f - t.night)).coerceIn(0f, 1f)
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, world.scene.glow.copy(alpha = glowA)), startY = h * 0.1f, endY = hy),
        Offset(0f, h * 0.1f), Size(size.width, hy - h * 0.1f))

    world.scene.layers.forEachIndexed { i, l ->
        with(world.props) { back(i, t) }
        val g = world.geos[i]
        val c = t.of(l.color, l.depth)
        val stops = if (l.ridge == Ridge.FLAT) listOf(lerp(c, t.haze, 0.5f), c, lerp(c, Color.Black, 0.4f))
        else listOf(c, lerp(c, Color.Black, 0.4f))
        drawPath(g.fill, Brush.verticalGradient(stops, startY = g.top, endY = h))
        g.snow?.let { drawPath(it, t.of(Color(0xFFF0F4F8), l.depth * 0.75f)) }
        // laderas: al sol más claras y cálidas, a la sombra más oscuras y azuladas
        val dark = 0.22f + 0.22f * t.sun
        g.faces.forEach { f ->
            val col = if (f.lit) Color(0xFFFFF0D2).copy(alpha = (l.shading * 0.16f * t.sun).coerceIn(0f, 0.3f))
            else Color(0xFF0E1628).copy(alpha = (l.shading * dark * 0.7f).coerceIn(0f, 0.4f))
            if (col.alpha > 0.01f) drawPath(f.path, col)
        }
    }
    with(world.props) { front(t) }

    // neblina baja sobre el horizonte (más con lluvia)
    drawRect(
        Brush.verticalGradient(listOf(Color.Transparent, t.haze.copy(alpha = (0.18f + t.mist).coerceAtMost(1f)), Color.Transparent),
            startY = hy - h * 0.08f, endY = hy + h * 0.03f),
        Offset(0f, hy - h * 0.08f), Size(size.width, h * 0.11f),
    )
    // costados un poco más apagados detrás de los paneles
    drawRect(Brush.horizontalGradient(0f to Color(0x55000000), 0.22f to Color.Transparent, 0.78f to Color.Transparent, 1f to Color(0x55000000)))
}

/**
 * Paisaje del lugar detrás de la camioneta. La parte fija se dibuja en su propia capa y solo se repinta
 * cuando cambia la luz; lo animado (agua, aves, humo, neblina, luces) se dibuja cada cuadro encima.
 */
@Composable
fun LandscapeBackdrop(landscape: Landscape?, ambience: Ambience, modifier: Modifier = Modifier) {
    val light by animateFloatAsState(lightFor(ambience), tween(2500), label = "landLight")
    val night by animateFloatAsState(if (ambience.night) 1f else 0f, tween(2500), label = "landNight")
    val mist by animateFloatAsState(mistFor(ambience), tween(2500), label = "landMist")
    val snow by animateFloatAsState(if (ambience.kind == WeatherKind.SNOW) 1f else 0f, tween(3000), label = "landSnow")
    val wet by animateFloatAsState(
        if (ambience.kind == WeatherKind.RAIN || ambience.kind == WeatherKind.STORM) 1f else 0f, tween(2000), label = "landWet",
    )
    val haze by animateColorAsState(hazeFor(ambience), tween(2500), label = "landHaze")
    val clock = rememberClock()

    Crossfade(landscape, animationSpec = tween(1500), label = "landscape", modifier = modifier) { land ->
        if (land == null) return@Crossfade
        val world = remember(land) { World(land) }
        Box(Modifier.fillMaxSize()) {
            Spacer(
                Modifier.fillMaxSize().graphicsLayer().drawBehind {
                    world.ensure(size)
                    drawStatic(world, Tint(light, night, haze, mist, snow, wet))
                },
            )
            Canvas(Modifier.fillMaxSize()) {
                world.ensure(size)
                with(world.props) { life(Tint(light, night, haze, mist, snow, wet), clock()) }
            }
        }
    }
}
