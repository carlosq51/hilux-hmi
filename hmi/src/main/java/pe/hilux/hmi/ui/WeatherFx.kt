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

/** Tiempo en segundos que solo se lee en la fase de dibujo (no recompone la pantalla). */
@Composable
internal fun rememberClock(active: Boolean = true): () -> Float {
    val t = remember { mutableFloatStateOf(0f) }
    // Solo corre mientras hace falta: sin lluvia ni nieve no redibuja nada cada cuadro.
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        val start = withFrameNanos { it } - (t.floatValue * 1e9f).toLong()
        while (true) withFrameNanos { t.floatValue = (it - start) / 1e9f }
    }
    return { t.floatValue }
}

// ---------------- Partículas sobre la camioneta: lluvia, nieve, relámpagos ----------------

private class Drop(val x: Float, val y0: Float, val speed: Float, val len: Float, val alpha: Float)

@Composable
fun WeatherParticles(ambience: Ambience, flash: Float, modifier: Modifier = Modifier) {
    val rain by animateFloatAsState(
        when (ambience.kind) { WeatherKind.RAIN -> 1f; WeatherKind.STORM -> 1.6f; else -> 0f }, tween(2000), label = "rain",
    )
    val snow by animateFloatAsState(if (ambience.kind == WeatherKind.SNOW) 1f else 0f, tween(2000), label = "snow")
    val clock = rememberClock(active = rain > 0.01f || snow > 0.01f)
    val drops = remember { List(170) { Drop(Random.nextFloat(), Random.nextFloat(), 1.4f + Random.nextFloat(), 0.04f + Random.nextFloat() * 0.05f, 0.25f + Random.nextFloat() * 0.45f) } }
    val flakes = remember { List(110) { Drop(Random.nextFloat(), Random.nextFloat(), 0.06f + Random.nextFloat() * 0.08f, 1.5f + Random.nextFloat() * 2.5f, 0.5f + Random.nextFloat() * 0.5f) } }

    Canvas(modifier) {
        val t = clock()
        val floorY = size.height
        if (rain > 0.01f) {
            val count = (drops.size * (rain / 1.6f)).toInt().coerceAtMost(drops.size)
            val wind = 0.18f
            for (i in 0 until count) {
                val d = drops[i]
                val p = (d.y0 + t * d.speed) % 1f
                val x = (d.x + p * wind * 0.25f) % 1f * size.width
                val y = p * floorY
                val len = d.len * size.height
                drawLine(Color(0xFFD5E2EE).copy(alpha = 0.55f * d.alpha * minOf(1f, rain)), Offset(x, y - len), Offset(x + len * wind, y),
                    strokeWidth = 1.2f, cap = StrokeCap.Round)
            }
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
