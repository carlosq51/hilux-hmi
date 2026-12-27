package pe.hilux.hmi.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pe.hilux.hmi.GraphicsQuality
import pe.hilux.hmi.IntroSound
import pe.hilux.hmi.restartCurrentScreen
import pe.hilux.hmi.ui.theme.Hmi

/** Ajustes del HMI: calidad gráfica (como en los videojuegos), sonidos y acceso a los ajustes de Android. */
@Composable
fun SettingsScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    BackHandler(onBack = onClose)
    val current = remember { GraphicsQuality.load(context) }
    var restarting by remember { mutableStateOf<GraphicsQuality?>(null) }

    Column(Modifier.fillMaxSize().background(Hmi.Background).padding(24.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("AJUSTES", color = Hmi.TextDim, fontSize = 14.sp, letterSpacing = 4.sp)
            Text("✕", color = Hmi.Text, fontSize = 28.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClose).padding(8.dp))
        }
        Text("CALIDAD GRÁFICA", color = Hmi.TextDim, fontSize = 12.sp, letterSpacing = 3.sp, modifier = Modifier.padding(top = 8.dp, bottom = 10.dp))
        Row(Modifier.fillMaxWidth().height(170.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GraphicsQuality.entries.forEach { q ->
                val on = q == current
                Column(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp))
                        .background(if (on) Color(0x3329B6F6) else Hmi.Panel)
                        .border(1.dp, if (on) Hmi.AccentCool else Color.Transparent, RoundedCornerShape(14.dp))
                        .clickable(enabled = !on && restarting == null) {
                            GraphicsQuality.save(context, q)
                            restarting = q
                            context.restartCurrentScreen()
                        }
                        .padding(14.dp),
                ) {
                    Text(q.label.uppercase(), color = if (on) Hmi.AccentCool else Hmi.Text, fontSize = 18.sp,
                        fontWeight = FontWeight.Light, letterSpacing = 3.sp)
                    if (q == GraphicsQuality.defaultFor(context)) Text("recomendada para este equipo", color = Hmi.TextDim, fontSize = 10.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(q.detail, color = Hmi.TextDim, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
        }
        Text(
            "Cambiar la calidad reinicia la pantalla. Si el radio va lento, prueba Cine o Baja.",
            color = Hmi.TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp),
        )

        Row(Modifier.fillMaxWidth().padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            var sound by remember { mutableStateOf(IntroSound.isEnabled(context)) }
            SettingButton(if (sound) "Sonidos: SÍ" else "Sonidos: NO") {
                sound = !sound
                IntroSound.setEnabled(context, sound)
                if (sound) IntroSound.play(context)
            }
            SettingButton("Ajustes de Android") {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }
    restarting?.let {
        Box(Modifier.fillMaxSize().background(Color(0xCC05080C)), contentAlignment = Alignment.Center) {
            Text("Cambiando a calidad ${it.label}…", color = Hmi.Text, fontSize = 16.sp, letterSpacing = 2.sp)
        }
    }
}

@Composable
private fun SettingButton(label: String, onClick: () -> Unit) {
    Text(label, color = Hmi.Text, fontSize = 15.sp,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Hmi.Panel)
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp))
}
