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
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pe.hilux.hmi.GraphicsQuality
import pe.hilux.hmi.IntroSound
import pe.hilux.hmi.Quality
import pe.hilux.hmi.restartCurrentScreen
import pe.hilux.hmi.ui.theme.Hmi

/** Ajustes del HMI: calidad gráfica (como en los videojuegos), sonidos y acceso a los ajustes de Android. */
@Composable
fun SettingsScreen(onClose: () -> Unit, onOpenDiagnostics: () -> Unit = {}) {
    val context = LocalContext.current
    BackHandler(onBack = onClose)
    val current3d = remember { GraphicsQuality.load3d(context) }
    val currentBg = remember { GraphicsQuality.loadBackground(context) }
    val recommended = remember { GraphicsQuality.default(context) }
    var restarting by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(Hmi.Background).padding(24.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("AJUSTES", color = Hmi.TextDim, fontSize = 14.sp, letterSpacing = 4.sp)
            Text("✕", color = Hmi.Text, fontSize = 28.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClose).padding(8.dp))
        }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        QualityRow("CALIDAD DEL 3D (CAMIONETA)", current3d, recommended, GraphicsQuality.details3d, restarting == null) { q ->
            val needsDownload = q == Quality.ALTA && pe.hilux.hmi.scene.HiluxScene.MODELS.values.any { GraphicsQuality.fullModelFile(context, it) == null }
            if (!needsDownload) { GraphicsQuality.save3d(context, q); restarting = "3D ${q.label}"; context.restartCurrentScreen() }
            else {
                // el modelo completo se descarga una sola vez (~18 MB); mientras, se avisa el avance
                restarting = "modelo completo: descargando…"
                scope.launch {
                    val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        GraphicsQuality.downloadFullModels(context) { f ->
                            scope.launch { restarting = "modelo completo: descargando ${(f * 100).toInt()} %" }
                        }
                    }
                    if (ok) { GraphicsQuality.save3d(context, q); restarting = "3D ${q.label}"; context.restartCurrentScreen() }
                    else {
                        restarting = null
                        android.widget.Toast.makeText(context, "No se pudo descargar el modelo completo. Revisa el internet.", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        QualityRow("CALIDAD DEL FONDO (PAISAJE)", currentBg, recommended, GraphicsQuality.detailsBg, restarting == null) { q ->
            GraphicsQuality.saveBackground(context, q); restarting = "fondo ${q.label}"; context.restartCurrentScreen()
        }
        Text(
            "Cambiar la calidad reinicia la pantalla. Si el radio va lento, baja primero el 3D (es lo que más gasta). " +
                "Modo cine (Hilux 2026): las animaciones se ven en video de cine y el 3D se usa solo al girarla con el dedo.",
            color = Hmi.TextDim, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp),
        )

        // Modelo de la camioneta (antes estaba en la pantalla principal)
        Text("MODELO", color = Hmi.TextDim, fontSize = 13.sp, letterSpacing = 2.5.sp, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val prefs = remember { context.getSharedPreferences("hmi", android.content.Context.MODE_PRIVATE) }
            val model = remember { prefs.getString("model", null)?.takeIf { it in pe.hilux.hmi.scene.HiluxScene.MODELS } ?: "2021" }
            pe.hilux.hmi.scene.HiluxScene.MODELS.keys.forEach { year ->
                SettingButton(if (year == model) "Hilux $year ✓" else "Hilux $year") {
                    if (year != model) {
                        prefs.edit().putString("model", year).commit()   // commit: antes de reiniciar
                        restarting = "Hilux $year"
                        context.restartCurrentScreen()
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            var sound by remember { mutableStateOf(IntroSound.isEnabled(context)) }
            SettingButton(if (sound) "Sonidos: SÍ" else "Sonidos: NO") {
                sound = !sound
                IntroSound.setEnabled(context, sound)
                if (sound) IntroSound.play(context)
            }
            var cine by remember { mutableStateOf(GraphicsQuality.loadCine(context)) }
            SettingButton(if (cine) "Modo cine (2026): SÍ" else "Modo cine (2026): NO") {
                cine = !cine
                GraphicsQuality.saveCine(context, cine)
                restarting = if (cine) "modo cine" else "3D en vivo"
                context.restartCurrentScreen()
            }
            SettingButton("Música del radio: permitir") {
                runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            SettingButton("Diagnóstico", onClick = onOpenDiagnostics)
            SettingButton("Ajustes de Android") {
                runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }
    restarting?.let {
        Box(Modifier.fillMaxSize().background(Color(0xCC05080C)), contentAlignment = Alignment.Center) {
            Text(if (it.startsWith("modelo")) it.replaceFirstChar { c -> c.uppercase() } else "Cambiando a $it…", color = Hmi.Text, fontSize = 16.sp, letterSpacing = 2.sp)
        }
    }
}

@Composable
private fun SettingButton(label: String, onClick: () -> Unit) {
    Text(label, color = Hmi.Text, fontSize = 15.sp,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Hmi.Panel)
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp))
}

@Composable
private fun QualityRow(
    title: String, current: Quality, recommended: Quality, details: Map<Quality, String>, enabled: Boolean,
    onPick: (Quality) -> Unit,
) {
    Text(title, color = Hmi.TextDim, fontSize = 12.sp, letterSpacing = 3.sp, modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
    Row(Modifier.fillMaxWidth().height(118.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Quality.entries.forEach { q ->
            val on = q == current
            Column(
                Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp))
                    .background(if (on) Color(0x3329B6F6) else Hmi.Panel)
                    .border(1.dp, if (on) Hmi.AccentCool else Color.Transparent, RoundedCornerShape(14.dp))
                    .clickable(enabled = !on && enabled) { onPick(q) }
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(q.label.uppercase(), color = if (on) Hmi.AccentCool else Hmi.Text, fontSize = 16.sp,
                        fontWeight = FontWeight.Light, letterSpacing = 3.sp)
                    if (q == recommended) Text("  recomendada", color = Hmi.TextDim, fontSize = 10.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text(details[q] ?: "", color = Hmi.TextDim, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
    }
}

/** Se muestra una sola vez: Android necesita permiso para que el HMI instale sus propias actualizaciones. */
@Composable
fun UpdatePermissionCard(version: String, onAllow: () -> Unit, onLater: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0xB305080C)).clickable(onClick = onLater), contentAlignment = Alignment.Center) {
        Column(
            Modifier.clip(RoundedCornerShape(22.dp)).background(Hmi.Panel).clickable(enabled = false) {}.padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("NUEVA VERSIÓN $version LISTA", color = Hmi.AccentCool, fontSize = 13.sp, letterSpacing = 3.sp)
            Text("Para que el HMI se actualice solo, Android pide un permiso una única vez.",
                color = Hmi.Text, fontSize = 18.sp)
            Text("Toca \"Dar permiso\", activa \"Permitir de esta fuente\" y vuelve con Atrás. Se instala enseguida.",
                color = Hmi.TextDim, fontSize = 14.sp)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Dar permiso", color = Color(0xFF06090D), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Hmi.AccentCool)
                        .clickable(onClick = onAllow).padding(horizontal = 20.dp, vertical = 12.dp))
                Text("Después", color = Hmi.Text, fontSize = 16.sp,
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0x14FFFFFF))
                        .clickable(onClick = onLater).padding(horizontal = 20.dp, vertical = 12.dp))
            }
        }
    }
}
