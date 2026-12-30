package pe.hilux.hmi.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pe.hilux.hmi.ui.theme.Hmi
import pe.hilux.hmi.vehicle.DataOrigin
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// ---------------- Contenedores ----------------

@Composable
fun GlassPanel(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier
            .clip(shape)
            // vidrio ahumado: se lee sobre la foto del paisaje, de día o de noche
            .background(Brush.verticalGradient(listOf(Color(0xB30D131A), Color(0x99080C11))))
            .border(1.dp, Brush.verticalGradient(listOf(Hmi.GlassBorder, Color.Transparent)), shape),
        content = content,
    )
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, color = Hmi.TextDim, fontSize = 13.sp, letterSpacing = 2.5.sp, modifier = modifier)

/** Etiqueta con el origen del dato: GPS / CELULAR / OBD / SIM / SIN SEÑAL. */
@Composable
fun OriginChip(origin: DataOrigin) {
    val (text, color) = when (origin) {
        DataOrigin.GPS -> "GPS" to Hmi.Ok
        DataOrigin.PHONE -> "CELULAR" to Hmi.Ok
        DataOrigin.OBD -> "OBD" to Hmi.Ok
        DataOrigin.SIM -> "SIN OBD" to Hmi.TextFaint   // sin OBD no se muestran datos inventados
        DataOrigin.NONE -> "SIN SEÑAL" to Hmi.TextFaint
    }
    Text(
        text, color = color, fontSize = 12.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.12f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

// ---------------- Velocímetro ----------------

@Composable
fun SpeedDial(speed: Float, origin: DataOrigin, modifier: Modifier = Modifier) {
    val animated by animateFloatAsState(speed.coerceIn(0f, 180f), tween(400), label = "speed")
    val max = 180f
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(8.dp)) {
            val stroke = 5.dp.toPx()
            val d = size.minDimension - stroke * 4
            val tl = Offset((size.width - d) / 2, (size.height - d) / 2)
            val arc = Size(d, d)
            drawArc(Hmi.Track, 135f, 270f, false, tl, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            val sweep = 270f * animated / max
            if (sweep > 0.5f) {
                // resplandor + arco
                drawArc(Hmi.AccentCool.copy(alpha = 0.18f), 135f, sweep, false, tl, arc, style = Stroke(stroke * 4, cap = StrokeCap.Round))
                drawArc(
                    Brush.sweepGradient(0f to Hmi.AccentCool.copy(alpha = 0.3f), 0.75f to Hmi.AccentCool, center = center),
                    135f, sweep, false, tl, arc, style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            // marcas cada 20 km/h
            val r = d / 2
            for (i in 0..9) {
                val a = Math.toRadians(135.0 + 270.0 * i / 9)
                val major = i % 2 == 0
                val r0 = r - stroke * (if (major) 3.2f else 2.6f)
                val r1 = r - stroke * 2f
                drawLine(
                    if (i * 20 <= animated) Hmi.AccentCool else Hmi.TextFaint,
                    Offset(center.x + (cos(a) * r0).toFloat(), center.y + (sin(a) * r0).toFloat()),
                    Offset(center.x + (cos(a) * r1).toFloat(), center.y + (sin(a) * r1).toFloat()),
                    strokeWidth = (if (major) 2.dp else 1.dp).toPx(),
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(animated.roundToInt().toString(), color = Hmi.Text, fontSize = 76.sp, fontWeight = FontWeight.Thin)
            Text("km/h", color = Hmi.TextDim, fontSize = 13.sp, letterSpacing = 2.sp)
            Spacer(Modifier.height(8.dp))
            OriginChip(origin)
        }
    }
}

// ---------------- RPM (barra segmentada) ----------------

@Composable
fun RpmBar(rpm: Float, modifier: Modifier = Modifier) {
    val animated by animateFloatAsState(rpm.coerceIn(0f, 5000f), tween(200), label = "rpm")
    Canvas(modifier.fillMaxWidth().height(14.dp)) {
        val segs = 25
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (segs - 1)) / segs
        val lit = (animated / 5000f * segs).roundToInt()
        for (i in 0 until segs) {
            val red = i >= 20
            val color = when {
                i < lit && red -> Hmi.Accent
                i < lit -> Hmi.AccentCool.copy(alpha = 0.5f + 0.5f * i / segs)
                red -> Hmi.Accent.copy(alpha = 0.18f)
                else -> Hmi.Track
            }
            drawRoundRect(color, Offset(i * (w + gap), 0f), Size(w, size.height),
                androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
        }
    }
}

// ---------------- Barra de fluido ----------------

@Composable
fun FluidBar(label: String, fraction: Float, value: String, color: Color) {
    val animated by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(600), label = "fluid")
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
            SectionLabel(label)
            Text(value, color = Hmi.Text, fontSize = 15.sp, fontWeight = FontWeight.Light)
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Hmi.Track)) {
            Box(
                Modifier.fillMaxWidth(animated).fillMaxHeight()
                    .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.4f), color)))
            )
        }
    }
}

// ---------------- Inclinómetros con silueta ----------------

/** Vista lateral (cabeceo) o trasera (inclinación lateral) de la Hilux, girada según el ángulo. */
@Composable
fun TiltGauge(deg: Float, side: Boolean, label: String, active: Boolean, modifier: Modifier = Modifier) {
    val animated by animateFloatAsState(if (active) deg else 0f, tween(250), label = "tilt")
    val severity = abs(animated)
    val color by animateColorAsState(
        when {
            !active -> Hmi.TextFaint
            severity > 30 -> Hmi.Accent
            severity > 20 -> Hmi.Warn
            else -> Hmi.AccentCool
        }, label = "tiltColor",
    )
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.weight(1f).fillMaxWidth()) {
            val r = size.minDimension * 0.46f
            // escala ±45°
            for (i in -9..9) {
                val a = Math.toRadians(-90.0 + i * 5.0)
                val major = i % 3 == 0
                val r0 = r * (if (major) 0.86f else 0.91f)
                drawLine(
                    if (abs(i * 5) > 30) Hmi.Accent.copy(alpha = 0.5f) else Hmi.TextFaint,
                    Offset(center.x + (cos(a) * r0).toFloat(), center.y + (sin(a) * r0).toFloat()),
                    Offset(center.x + (cos(a) * r).toFloat(), center.y + (sin(a) * r).toFloat()),
                    strokeWidth = (if (major) 2.dp else 1.dp).toPx(),
                )
            }
            // horizonte
            drawLine(Hmi.Track, Offset(center.x - r, center.y + r * 0.32f), Offset(center.x + r, center.y + r * 0.32f), 1.dp.toPx())
            // nariz arriba = rotación antihoraria en la vista lateral (frente a la derecha)
            rotate(if (side) -animated else animated, pivot = Offset(center.x, center.y + r * 0.32f)) {
                if (side) drawSideSilhouette(color, r) else drawRearSilhouette(color, r)
            }
            // aguja superior
            rotate(if (side) -animated else animated, pivot = center) {
                drawLine(color, Offset(center.x, center.y - r * 1.0f), Offset(center.x, center.y - r * 0.78f), 3.dp.toPx(), StrokeCap.Round)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(label)
            Spacer(Modifier.width(10.dp))
            Text(
                if (active) "${if (animated >= 0.5f) "+" else ""}${animated.roundToInt()}°" else "--",
                color = if (active) color else Hmi.TextFaint, fontSize = 22.sp, fontWeight = FontWeight.Light,
            )
        }
    }
}

private fun DrawScope.drawSideSilhouette(color: Color, r: Float) {
    val w = r * 1.5f; val h = w * 0.36f
    val ox = center.x - w / 2; val base = center.y + r * 0.32f
    fun p(x: Float, y: Float) = Offset(ox + x * w, base - (1f - y) * h)
    val pts = listOf(0.02f to 0.70f, 0.04f to 0.45f, 0.30f to 0.40f, 0.42f to 0.06f, 0.64f to 0.04f, 0.70f to 0.40f,
        0.98f to 0.40f, 0.99f to 0.70f, 0.94f to 0.80f, 0.06f to 0.80f)
    val path = Path().apply {
        p(pts[0].first, pts[0].second).let { moveTo(it.x, it.y) }
        pts.drop(1).forEach { (x, y) -> p(x, y).let { lineTo(it.x, it.y) } }
        close()
    }
    drawPath(path, color.copy(alpha = 0.15f))
    drawPath(path, color, style = Stroke(1.6.dp.toPx()))
    listOf(0.20f, 0.80f).forEach { x -> drawCircle(color, h * 0.2f, p(x, 0.82f), style = Stroke(1.6.dp.toPx())) }
}

private fun DrawScope.drawRearSilhouette(color: Color, r: Float) {
    val w = r * 0.95f; val h = w * 0.95f
    val ox = center.x - w / 2; val base = center.y + r * 0.32f
    fun p(x: Float, y: Float) = Offset(ox + x * w, base - (1f - y) * h)
    val body = Path().apply {
        val pts = listOf(0.03f to 0.82f, 0.0f to 0.45f, 0.14f to 0.42f, 0.22f to 0.08f, 0.78f to 0.08f, 0.86f to 0.42f,
            1f to 0.45f, 0.97f to 0.82f)
        p(pts[0].first, pts[0].second).let { moveTo(it.x, it.y) }
        pts.drop(1).forEach { (x, y) -> p(x, y).let { lineTo(it.x, it.y) } }
        close()
    }
    drawPath(body, color.copy(alpha = 0.15f))
    drawPath(body, color, style = Stroke(1.6.dp.toPx()))
    listOf(0.13f, 0.87f).forEach { x ->
        drawRoundRect(color, p(x - 0.08f, 0.80f), Size(w * 0.16f, h * 0.2f),
            androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
    }
}

// ---------------- Brújula lineal ----------------

private val cardinal = listOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")

@Composable
fun HeadingStrip(heading: Float, active: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.size(22.dp)) {
            rotate(if (active) heading else 0f) {
                val path = Path().apply {
                    moveTo(center.x, 0f); lineTo(size.width * 0.8f, size.height); lineTo(center.x, size.height * 0.72f)
                    lineTo(size.width * 0.2f, size.height); close()
                }
                drawPath(path, if (active) Hmi.AccentCool else Hmi.TextFaint)
            }
        }
        Text(
            if (active) "${cardinal[((heading + 22.5f) / 45f).toInt().mod(8)]}  ${heading.roundToInt()}°" else "--",
            color = Hmi.Text, fontSize = 15.sp,
        )
    }
}

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        SectionLabel(label)
        Spacer(Modifier.height(2.dp))
        Text(value, color = Hmi.Text, fontSize = 20.sp, fontWeight = FontWeight.Light)
    }
}

@Composable
fun VerticalDivider() = Box(Modifier.width(1.dp).height(36.dp).background(Hmi.Track))
