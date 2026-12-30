package pe.hilux.hmi.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.PI
import kotlin.math.sin
import pe.hilux.hmi.media.MediaCommand
import pe.hilux.hmi.media.NowPlaying
import pe.hilux.hmi.ui.theme.Hmi

/**
 * Barra de música al estilo Android Auto: carátula, canción, artista, avance, anterior / pausa / siguiente, y el
 * botón del asistente de Google. Funciona con la música del radio o con la del celular (Spotify en Android Auto),
 * que llega por Hilux Link.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaBar(
    now: NowPlaying?,
    onCommand: (NowPlaying, MediaCommand) -> Unit,
    onOpenPlayer: () -> Unit,
    hint: String?,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    // reloj de medio segundo solo mientras suena: la onda se va dibujando
    var tick by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(now?.playing, now?.positionAt) {
        while (now?.playing == true) { tick = android.os.SystemClock.elapsedRealtime(); delay(500) }
        tick = android.os.SystemClock.elapsedRealtime()
    }
    // tinte del botón de pausa: el color de la carátula, aclarado (como Android Auto)
    val tint = remember(now?.art) { now?.art?.let { averageColor(it) } ?: Color(0xFF9EC9E8) }

    // Mismo formato que la tarjeta de radio: carátula · canción / artista · álbum · controles; abajo el avance.
    // Los textos que no caben se desplazan solos (antes se cortaban con "…" y la carátula quedaba recortada).
    GlassPanel(modifier.height(128.dp)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(onClick = onOpenPlayer), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x22FFFFFF)), contentAlignment = Alignment.Center) {
                        Crossfade(now?.art, label = "art") { art ->
                            if (art != null) Image(art.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else Icon(Icons.Rounded.MusicNote, null, tint = Hmi.TextDim, modifier = Modifier.size(26.dp))
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(now?.title ?: "Sin música", color = Hmi.Text, fontSize = 20.sp, maxLines = 1,
                            modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, repeatDelayMillis = 2500))
                        val sub = now?.let { listOf(it.artist, it.album).filter { t -> t.isNotBlank() }.distinct().joinToString(" · ") }
                            ?.takeIf { it.isNotBlank() } ?: hint ?: "Toca para abrir la música"
                        Text(sub, color = Hmi.TextDim, fontSize = 14.sp, maxLines = 1,
                            modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, repeatDelayMillis = 2500))
                    }
                }
                if (now != null) {
                    Spacer(Modifier.width(8.dp))
                    RoundButton(Icons.Rounded.SkipPrevious, 48) { onCommand(now, MediaCommand.PREVIOUS) }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier.width(72.dp).height(46.dp).clip(RoundedCornerShape(23.dp)).background(tint)
                            .clickable { onCommand(now, MediaCommand.PLAY_PAUSE) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null,
                            tint = Color(0xFF0B1620), modifier = Modifier.size(28.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    RoundButton(Icons.Rounded.SkipNext, 48) { onCommand(now, MediaCommand.NEXT) }
                }
            }
            Spacer(Modifier.height(6.dp))
            // avance (tiempo · onda · duración), el asistente y el selector Radio | Spotify
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (now != null && now.durationMs > 0) {
                    val pos = now.positionNow(tick)
                    Text(clock(pos), color = Hmi.TextDim, fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    WavyProgress(pos.toFloat() / now.durationMs, Modifier.weight(1f).height(14.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(clock(now.durationMs), color = Hmi.TextDim, fontSize = 13.sp)
                } else Spacer(Modifier.weight(1f))
                Spacer(Modifier.width(10.dp))
                RoundButton(Icons.Rounded.Mic, 40) { context.launchAssistant() }
                Spacer(Modifier.width(10.dp))
                trailing()
            }
        }
    }
}

/** Color medio de la carátula, aclarado para el botón (como el tinte de Android Auto). */
private fun averageColor(b: android.graphics.Bitmap): Color = runCatching {
    val src = if (b.config == android.graphics.Bitmap.Config.HARDWARE) b.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else b
    val px = android.graphics.Bitmap.createScaledBitmap(src, 1, 1, true).getPixel(0, 0)
    val c = Color(px)
    Color(0.45f + 0.55f * c.red, 0.45f + 0.55f * c.green, 0.45f + 0.55f * c.blue)
}.getOrDefault(Color(0xFF9EC9E8))

@Composable
private fun RoundButton(icon: ImageVector, sizeDp: Int, filled: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(sizeDp.dp).clip(CircleShape)
            .background(if (filled) Color(0xFFEEF2F6) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = if (filled) Color(0xFF06090D) else Hmi.Text, modifier = Modifier.size((sizeDp * 0.58f).dp))
    }
}

/**
 * Barra de avance como Spotify en Android Auto: lo escuchado es una onda blanca quieta que se va dibujando a medida
 * que avanza la canción; lo que falta, una línea fina recta. Termina en una marca vertical.
 */
@Composable
private fun WavyProgress(fraction: Float, modifier: Modifier) {
    val path = remember { Path() }
    Canvas(modifier) {
        val f = fraction.coerceIn(0f, 1f)
        val cy = size.height / 2
        val x1 = size.width * f
        val waveLen = 48.dp.toPx()   // ondas largas y pocas, como en Android Auto
        val a = 3.dp.toPx()
        drawLine(Color(0x66FFFFFF), Offset(x1, cy), Offset(size.width, cy), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
        path.reset()
        path.moveTo(0f, cy)
        var x = 0f
        val step = 1.5.dp.toPx()
        while (x < x1) {
            x = minOf(x + step, x1)
            path.lineTo(x, cy - a * sin(2f * PI.toFloat() * x / waveLen))
        }
        drawPath(path, Color.White, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))
        drawRoundRect(Color.White, topLeft = Offset(x1 - 1.5.dp.toPx(), cy - 7.dp.toPx()),
            size = androidx.compose.ui.geometry.Size(3.dp.toPx(), 14.dp.toPx()),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/**
 * Abre el asistente de Google (o Gemini) del radio. Si no está instalado, abre la Play Store en la app de Google.
 */
fun Context.launchAssistant() {
    val pm = packageManager
    val candidates = listOfNotNull(
        Intent(Intent.ACTION_VOICE_COMMAND),
        Intent("android.intent.action.VOICE_ASSIST"),
        Intent(Intent.ACTION_ASSIST),
        pm.getLaunchIntentForPackage("com.google.android.apps.bard"),               // Gemini
        pm.getLaunchIntentForPackage("com.google.android.googlequicksearchbox"),    // app de Google
    )
    for (i in candidates) {
        try {
            if (i.resolveActivity(pm) == null) continue
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
    runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.googlequicksearchbox"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        android.widget.Toast.makeText(this, "El asistente de Google no está instalado en el radio", android.widget.Toast.LENGTH_LONG).show()
    }
}
