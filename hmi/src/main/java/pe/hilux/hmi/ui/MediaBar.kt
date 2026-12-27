package pe.hilux.hmi.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import pe.hilux.hmi.media.MediaCommand
import pe.hilux.hmi.media.NowPlaying
import pe.hilux.hmi.ui.theme.Hmi

/**
 * Barra de música al estilo Android Auto: carátula, canción, artista, avance, anterior / pausa / siguiente, y el
 * botón del asistente de Google. Funciona con la música del radio o con la del celular (Spotify en Android Auto),
 * que llega por Hilux Link.
 */
@Composable
fun MediaBar(
    now: NowPlaying?,
    onCommand: (NowPlaying, MediaCommand) -> Unit,
    onOpenPlayer: () -> Unit,
    hint: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // reloj de 1 s solo mientras suena (la barra de avance)
    var tick by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(now?.playing, now?.positionAt) {
        while (now?.playing == true) { tick = android.os.SystemClock.elapsedRealtime(); delay(1000) }
        tick = android.os.SystemClock.elapsedRealtime()
    }

    GlassPanel(modifier.height(74.dp)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            // carátula + textos: tocar abre el reproductor
            Row(Modifier.weight(1f).fillMaxHeight().clickable(onClick = onOpenPlayer), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x22FFFFFF)), contentAlignment = Alignment.Center) {
                    Crossfade(now?.art, label = "art") { art ->
                        if (art != null) Image(art.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Icon(Icons.Rounded.MusicNote, null, tint = Hmi.TextDim, modifier = Modifier.size(26.dp))
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(now?.title ?: "Sin música", color = Hmi.Text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        now?.artist?.takeIf { it.isNotBlank() } ?: hint ?: "Toca para abrir la música",
                        color = Hmi.TextDim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (now != null && now.durationMs > 0) {
                        val pos = now.positionNow(tick)
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Canvas(Modifier.weight(1f).height(3.dp)) {
                                val f = (pos.toFloat() / now.durationMs).coerceIn(0f, 1f)
                                drawRoundRect(Color(0x33FFFFFF), cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f))
                                drawRoundRect(Hmi.AccentCool, size = size.copy(width = size.width * f),
                                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2f))
                            }
                            Text("  ${clock(pos)} / ${clock(now.durationMs)}", color = Hmi.TextDim, fontSize = 10.sp)
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (now != null) {
                RoundButton(Icons.Rounded.SkipPrevious, 44) { onCommand(now, MediaCommand.PREVIOUS) }
                RoundButton(if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, 52, filled = true) {
                    onCommand(now, MediaCommand.PLAY_PAUSE)
                }
                RoundButton(Icons.Rounded.SkipNext, 44) { onCommand(now, MediaCommand.NEXT) }
            }
            // separador y asistente de Google
            Box(Modifier.padding(horizontal = 8.dp).width(1.dp).height(36.dp).background(Color(0x22FFFFFF)))
            RoundButton(Icons.Rounded.Mic, 48) { context.launchAssistant() }
        }
    }
}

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
