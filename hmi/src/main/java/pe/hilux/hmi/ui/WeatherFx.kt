package pe.hilux.hmi.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import pe.hilux.hmi.ui.theme.Hmi
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.WeatherKind
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** Paleta del cielo por clima: (arriba, abajo, halo). */
private fun skyFor(a: Ambience): Triple<Color, Color, Color> = when {
    a.night -> Triple(Color(0xFF060B18), Color(0xFF020306), Color(0xFF0E1A33))
    a.kind == WeatherKind.CLEAR -> Triple(Color(0xFF1C3A5C), Color(0xFF05090E), Color(0xFF2A4E74))
    a.kind == WeatherKind.CLOUDY -> Triple(Color(0xFF2A323C), Color(0xFF07090C), Color(0xFF353F4A))
    a.kind == WeatherKind.RAIN -> Triple(Color(0xFF17212C), Color(0xFF040609), Color(0xFF1E2A38))
    a.kind == WeatherKind.STORM -> Triple(Color(0xFF12161E), Color(0xFF030405), Color(0xFF1C2030))
    else -> Triple(Color(0xFF3A4552), Color(0xFF0C1015), Color(0xFF4A5868)) // nieve
}

/** Tiempo en segundos que solo se lee en la fase de dibujo (no recompone la pantalla). */
@Composable
internal fun rememberClock(): () -> Float {
    val t = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { t.floatValue = (it - start) / 1e9f }
    }
    return { t.floatValue }
}

// ---------------- Fondo: cielo, sol/luna, estrellas, nubes ----------------

@Composable
fun WeatherBackdrop(ambience: Ambience, modifier: Modifier = Modifier) {
    val (top, bottom, halo) = skyFor(ambience)
    val topC by animateColorAsState(top, tween(2500), label = "skyTop")
    val bottomC by animateColorAsState(bottom, tween(2500), label = "skyBottom")
    val haloC by animateColorAsState(halo, tween(2500), label = "halo")
    val sun by animateFloatAsState(if (ambience.kind == WeatherKind.CLEAR && !ambience.night) 1f else 0f, tween(2500), label = "sun")
    val moon by animateFloatAsState(if (ambience.night && ambience.kind == WeatherKind.CLEAR) 1f else 0f, tween(2500), label = "moon")
    val clouds by animateFloatAsState(
        when (ambience.kind) {
            WeatherKind.CLEAR -> 0.15f; WeatherKind.CLOUDY, WeatherKind.SNOW -> 0.8f
            WeatherKind.RAIN -> 1f; WeatherKind.STORM -> 1f
        }, tween(3000), label = "clouds",
    )
    val clock = rememberClock()
    val stars = remember { List(70) { Triple(Random.nextFloat(), Random.nextFloat() * 0.55f, Random.nextFloat() * 6.28f) } }

    Canvas(modifier) {
        val t = clock()
        drawRect(Brush.verticalGradient(listOf(topC, bottomC)))
        drawRect(Brush.radialGradient(listOf(haloC, Color.Transparent), Offset(size.width / 2, size.height * 0.58f), size.width * 0.5f))

        if (sun > 0.01f) {
            val c = Offset(size.width * 0.66f, size.height * 0.13f)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFFE2A8).copy(alpha = 0.35f * sun), Color.Transparent), c, size.width * 0.28f),
                size.width * 0.28f, c)
            drawCircle(Color(0xFFFFF4DC).copy(alpha = 0.9f * sun), size.width * 0.018f, c)
        }
        if (moon > 0.01f) {
            stars.forEach { (x, y, ph) ->
                val a = (0.4f + 0.6f * (0.5f + 0.5f * sin(t * 1.3f + ph))) * moon
                drawCircle(Color.White.copy(alpha = a * 0.8f), 1.2f + (ph % 1f), Offset(x * size.width, y * size.height))
            }
            val c = Offset(size.width * 0.67f, size.height * 0.14f)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFBFD4FF).copy(alpha = 0.25f * moon), Color.Transparent), c, size.width * 0.12f),
                size.width * 0.12f, c)
            drawCircle(Color(0xFFE8EEFF).copy(alpha = moon), size.width * 0.014f, c)
        }
        if (clouds > 0.01f) drawClouds(t, clouds, ambience)
    }
}

private fun DrawScope.drawClouds(t: Float, amount: Float, a: Ambience) {
    val tint = when {
        a.night && (a.kind == WeatherKind.RAIN || a.kind == WeatherKind.STORM) -> Color(0xFF2A3548) // nubes de lluvia visibles de noche
        a.night -> Color(0xFF1A2233)
        a.kind == WeatherKind.STORM || a.kind == WeatherKind.RAIN -> Color(0xFF2E3846)
        else -> Color(0xFF5C6876)
    }
    // 7 nubes: elipses difusas a distintas alturas y velocidades
    for (i in 0 until 7) {
        val speed = 0.006f + i * 0.0025f
        val x = ((i * 0.37f + t * speed) % 1.4f - 0.2f) * size.width
        val y = size.height * (0.06f + (i % 4) * 0.08f)
        val r = size.width * (0.16f + (i % 3) * 0.05f)
        scale(1f, 0.35f, pivot = Offset(x, y)) {
            drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = 0.55f * amount), Color.Transparent), Offset(x, y), r), r, Offset(x, y))
        }
    }
}

// ---------------- Partículas sobre la camioneta: lluvia, nieve, relámpagos ----------------

private class Drop(val x: Float, val y0: Float, val speed: Float, val len: Float, val alpha: Float)

@Composable
fun WeatherParticles(ambience: Ambience, flash: Float, modifier: Modifier = Modifier) {
    val rain by animateFloatAsState(
        when (ambience.kind) { WeatherKind.RAIN -> 1f; WeatherKind.STORM -> 1.6f; else -> 0f }, tween(2000), label = "rain",
    )
    val snow by animateFloatAsState(if (ambience.kind == WeatherKind.SNOW) 1f else 0f, tween(2000), label = "snow")
    val clock = rememberClock()
    val drops = remember { List(170) { Drop(Random.nextFloat(), Random.nextFloat(), 1.4f + Random.nextFloat(), 0.04f + Random.nextFloat() * 0.05f, 0.25f + Random.nextFloat() * 0.45f) } }
    val flakes = remember { List(110) { Drop(Random.nextFloat(), Random.nextFloat(), 0.06f + Random.nextFloat() * 0.08f, 1.5f + Random.nextFloat() * 2.5f, 0.5f + Random.nextFloat() * 0.5f) } }

    Canvas(modifier) {
        val t = clock()
        val floorY = size.height * 0.81f
        if (rain > 0.01f) {
            val count = (drops.size * (rain / 1.6f)).toInt().coerceAtMost(drops.size)
            val wind = 0.18f
            for (i in 0 until count) {
                val d = drops[i]
                val p = (d.y0 + t * d.speed) % 1f
                val x = (d.x + p * wind * 0.25f) % 1f * size.width
                val y = p * floorY
                val len = d.len * size.height
                drawLine(Color(0xFFBFD8F0).copy(alpha = d.alpha * minOf(1f, rain)), Offset(x, y - len), Offset(x + len * wind, y),
                    strokeWidth = 1.2f, cap = StrokeCap.Round)
                // salpicadura al tocar el piso
                if (p > 0.96f) {
                    val s = (p - 0.96f) / 0.04f
                    scale(1f, 0.3f, pivot = Offset(x, floorY)) {
                        drawCircle(Color(0xFFBFD8F0).copy(alpha = (1f - s) * 0.5f), 3f + s * 9f, Offset(x, floorY),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(1f))
                    }
                }
            }
            // charco brillante en el piso
            drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Hmi.AccentCool.copy(alpha = 0.08f * minOf(1f, rain)), Color.Transparent)),
                Offset(size.width * 0.12f, floorY - 2f), Size(size.width * 0.76f, 10f))
        }
        if (snow > 0.01f) {
            flakes.forEach { f ->
                val p = (f.y0 + t * f.speed) % 1f
                val x = (f.x + 0.03f * sin(t * 0.8f + f.y0 * 2f * PI.toFloat())) * size.width
                drawCircle(Color.White.copy(alpha = f.alpha * snow), f.len, Offset(x, p * floorY))
            }
        }
        if (flash > 0.01f) drawRect(Color(0xFFDDE8FF).copy(alpha = flash * 0.35f))
    }
}
