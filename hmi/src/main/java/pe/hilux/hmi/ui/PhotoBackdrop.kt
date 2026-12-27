package pe.hilux.hmi.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pe.hilux.hmi.Quality
import pe.hilux.hmi.scene.HiluxScene
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import pe.hilux.hmi.scene.Scenery
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.WeatherKind
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.tan

private class LoadedScenery(val info: Scenery, val image: ImageBitmap)

/**
 * Fondo fotográfico: panorama 360° real del paisaje, encajado con la misma lente que la cámara 3D y desplazado
 * según hacia dónde mira (al girar la camioneta con el dedo, el paisaje gira con ella). El clima y la noche
 * se aplican como gradación de color sobre la foto.
 */
@Composable
fun PhotoBackdrop(
    scenery: String?,
    ambience: Ambience,
    yaw: () -> Float,
    pitch: () -> Float,
    modifier: Modifier = Modifier,
    quality: Quality = Quality.ALTA,
) {
    val context = LocalContext.current
    if (quality == Quality.APAGADO) {          // sin foto: degradado oscuro de estudio
        Canvas(modifier) {
            drawRect(Brush.verticalGradient(listOf(Color(0xFF1A222C), Color(0xFF0B0F14), Color(0xFF06080B))))
        }
        return
    }
    val loaded by produceState<LoadedScenery?>(null, scenery) {
        val name = scenery ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val info = Scenery.load(context, name) ?: return@runCatching null
                // Bitmap de hardware: la foto (5120 px, ~22 MB) vive solo en la memoria gráfica, sin una segunda copia en Java.
                val opts = BitmapFactory.Options().apply {
                    if (android.os.Build.VERSION.SDK_INT >= 26) inPreferredConfig = android.graphics.Bitmap.Config.HARDWARE
                    // MEDIA: mitad (un cuarto de memoria); BAJA: un cuarto de resolución
                    inSampleSize = when (quality) { Quality.MEDIA -> 2; Quality.BAJA -> 4; else -> 1 }
                }
                val bmp = context.assets.open(info.image).use { BitmapFactory.decodeStream(it, null, opts) }
                    ?: context.assets.open(info.image).use { BitmapFactory.decodeStream(it) }
                    ?: return@runCatching null
                LoadedScenery(info, bmp.asImageBitmap())
            }.getOrNull()
        } ?: value
    }

    // Gradación: brillo, saturación y tinte por clima; de noche, oscuro y frío ("noche americana")
    val g = gradeFor(ambience)
    val bright by animateFloatAsState(g[0], tween(2500), label = "bright")
    val sat by animateFloatAsState(g[1], tween(2500), label = "sat")
    val tr by animateFloatAsState(g[2], tween(2500), label = "tr")
    val tg by animateFloatAsState(g[3], tween(2500), label = "tg")
    val tb by animateFloatAsState(g[4], tween(2500), label = "tb")
    val filter = remember(bright, sat, tr, tg, tb) {
        ColorFilter.colorMatrix(ColorMatrix(gradeColorMatrix(floatArrayOf(bright, sat, tr, tg, tb))))
    }

    Crossfade(loaded, animationSpec = tween(1200), modifier = modifier, label = "scenery") { sc ->
        if (sc == null) return@Crossfade
        Canvas(Modifier.fillMaxSize()) {
            val info = sc.info
            val img = sc.image
            val f = (size.height / 2f) / (12f / HiluxScene.FOCAL_MM)          // focal en px (sensor de 24 mm)
            val k = img.width / info.width.toFloat()                           // foto reducida (calidad media/baja)
            val fp = info.fp * k
            val s = f / fp                                                     // px de pantalla por px de la foto
            val cx = img.width / 2f + yaw() * fp                               // columna de la foto en el centro
            val cy = info.r0 * k + f * (tan(pitch()) - tan(Math.toRadians(info.pitchDeg.toDouble()).toFloat())) / s
            val srcW = size.width / s
            val srcH = (size.height / s).coerceAtMost(img.height.toFloat())
            val top = (cy - size.height / 2f / s).coerceIn(0f, img.height - srcH)
            val dstTop = ((top - (cy - size.height / 2f / s)) * s)
            var left = (cx - srcW / 2f) % img.width
            if (left < 0f) left += img.width
            var dstX = 0f
            var remaining = srcW
            var guard = 0
            while (remaining > 0.5f && guard++ < 3) {                          // el panorama da la vuelta
                val x0 = floor(left).toInt().coerceIn(0, img.width - 1)
                val w = minOf(remaining, img.width - left).coerceAtLeast(1f)
                val sw = w.roundToInt().coerceIn(1, img.width - x0)
                drawImage(
                    img,
                    srcOffset = IntOffset(x0, top.toInt()),
                    srcSize = IntSize(sw, srcH.toInt().coerceAtLeast(1)),
                    dstOffset = IntOffset(dstX.roundToInt(), dstTop.roundToInt()),
                    dstSize = IntSize((sw * s).roundToInt() + 1, (srcH * s).roundToInt()),
                    colorFilter = filter,
                    filterQuality = FilterQuality.Low,
                )
                dstX += sw * s
                remaining -= sw
                left = 0f
            }
        }
    }
}

/** Matriz de color 4×5 (formato de ColorMatrix) para una gradación [brillo, saturación, tinte R, G, B]. */
internal fun gradeColorMatrix(g: FloatArray): FloatArray {
    val m = android.graphics.ColorMatrix().apply { setSaturation(g[1]) }
    m.postConcat(android.graphics.ColorMatrix(floatArrayOf(
        g[2] * g[0], 0f, 0f, 0f, 0f,
        0f, g[3] * g[0], 0f, 0f, 0f,
        0f, 0f, g[4] * g[0], 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )))
    return m.array
}

/** brillo, saturación, tinte R, G, B */
internal fun gradeFor(a: Ambience): FloatArray {
    val d = when (a.kind) {
        WeatherKind.CLEAR -> floatArrayOf(1f, 1.05f, 1f, 1f, 1f)
        WeatherKind.CLOUDY -> floatArrayOf(0.82f, 0.62f, 0.97f, 0.99f, 1.04f)
        WeatherKind.RAIN -> floatArrayOf(0.6f, 0.48f, 0.92f, 0.97f, 1.06f)
        WeatherKind.STORM -> floatArrayOf(0.45f, 0.4f, 0.9f, 0.95f, 1.1f)
        WeatherKind.SNOW -> floatArrayOf(0.98f, 0.35f, 0.97f, 1f, 1.06f)
    }
    if (!a.night) return d
    return floatArrayOf(d[0] * 0.2f, d[1] * 0.45f, 0.72f, 0.86f, 1.25f)
}
