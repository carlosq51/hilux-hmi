package pe.hilux.hmi.ui

import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import pe.hilux.hmi.scene.CinePlayer
import pe.hilux.hmi.ui.theme.Hmi

/**
 * Prueba del modo cine (Diagnóstico): reproduce cada video pre-renderizado sobre un fondo neutro, sin la escena 3D.
 * Sirve para ver en el radio que el decodificador y la transparencia funcionan.
 */
@Composable
fun CineTestScreen(onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val holder = remember { arrayOfNulls<CinePlayer>(1) }
    var night by remember { mutableStateOf(false) }
    var clip by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF59616E), Color(0xFF2B3038))))) {
        AndroidView(factory = { ctx -> TextureView(ctx).also { holder[0] = CinePlayer(ctx, it) } }, modifier = Modifier.fillMaxSize())
        DisposableEffect(Unit) { onDispose { holder[0]?.release() } }

        LaunchedEffect(Unit) {
            var last = 0L
            while (true) {
                val now = withFrameNanos { it }
                val dt = if (last == 0L) 0f else (now - last) / 1e9f
                last = now
                val p = holder[0] ?: continue
                p.night = night
                val c = clip
                p.show(if (c == null) CinePlayer.Shot.Rest else CinePlayer.Shot.Video(c, restBehind = true))
                p.tick(dt)
                val pos = c?.let { p.position(it) }
                status = when {
                    !p.available -> "Sin modo cine (faltan los videos o falló OpenGL)"
                    p.failedClip != null -> "Falló: ${p.failedClip}"
                    c == null -> "Reposo ${if (night) "noche" else "día"}"
                    pos == null -> "$c: cargando…"
                    else -> "$c  %.2f s".format(pos)
                }
            }
        }

        Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Pill(if (night) "Noche" else "Día") { night = !night }
            for ((label, name) in listOf("Reposo" to null, "Entrada" to "intro", "Vuelta" to "showcase", "Trompo" to "donut",
                "Saltito" to "hop", "Saludo" to "salute")) {
                Pill(label) { clip = name?.let { it + if (night) "_night" else "_day" } }
            }
            Pill("✕", onClick = onClose)
        }
        Text(status, color = Hmi.Text, fontSize = 14.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp))
    }
}

@Composable
private fun Pill(label: String, onClick: () -> Unit) {
    Text(label, color = Hmi.Text, fontSize = 15.sp,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x99101418))
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp))
}
