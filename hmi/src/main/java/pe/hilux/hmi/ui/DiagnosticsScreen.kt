package pe.hilux.hmi.ui

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pe.hilux.hmi.ui.theme.Hmi
import pe.hilux.update.UpdateCard
import pe.hilux.update.Updater
import java.io.File

/** Diagnóstico del radio sin ADB: versión real, RAM, CPU, pantalla y apps relevantes. */
@Composable
fun DiagnosticsScreen(updater: Updater?, appVersion: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var report by remember { mutableStateOf("Leyendo…") }
    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { report = withContext(Dispatchers.IO) { buildReport(context) } }
    var cineTest by remember { mutableStateOf(false) }
    if (cineTest) { CineTestScreen { cineTest = false }; return }

    Column(Modifier.fillMaxSize().background(Hmi.Background).padding(24.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("DIAGNÓSTICO", color = Hmi.TextDim, fontSize = 14.sp, letterSpacing = 4.sp)
            Text("✕", color = Hmi.Text, fontSize = 28.sp,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClose).padding(8.dp))
        }
        if (updater != null) UpdateCard(
            updater, appVersion, Modifier.fillMaxWidth().padding(top = 8.dp),
            background = Hmi.Panel, text = Hmi.Text, dim = Hmi.TextDim, accent = Hmi.AccentCool,
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ActionButton("Abrir opciones de desarrollador") { openDeveloperOptions(context) }
            ActionButton("Ajustes del sistema") { context.tryStart(Intent(Settings.ACTION_SETTINGS)) }
            ActionButton("Probar modo cine") { cineTest = true }
            var sound by remember { mutableStateOf(pe.hilux.hmi.IntroSound.isEnabled(context)) }
            ActionButton(if (sound) "Sonidos: SÍ" else "Sonidos: NO") {
                sound = !sound
                pe.hilux.hmi.IntroSound.setEnabled(context, sound)
                if (sound) pe.hilux.hmi.IntroSound.play(context)
            }
        }
        // Analizador de la radio de fábrica (solo lectura): el resultado reemplaza el informe de abajo
        Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var analyzing by remember { mutableStateOf<String?>(null) }
            var analysis by remember { mutableStateOf<String?>(null) }
            var uploaded by remember { mutableStateOf<String?>(null) }
            ActionButton(analyzing ?: "Analizar radio de fábrica") {
                if (analyzing != null) return@ActionButton
                analyzing = "Analizando…"
                scope.launch {
                    val text = pe.hilux.hmi.radio.RadioAnalyzer.run(context) { analyzing = it }
                    runCatching { File(context.getExternalFilesDir(null), "analisis_radio.txt").writeText(text) }
                    analysis = text; report = text
                    // se sube solo a internet: no depende de Hilux Link (solo de que el radio tenga internet)
                    analyzing = "Subiendo…"
                    uploaded = pe.hilux.hmi.radio.ReportUpload.upload(text).fold(
                        { codes -> "CÓDIGO: " + codes.joinToString("  ·  ") },
                        { e -> "No se pudo subir (${e.message}). Revisa el internet del radio y vuelve a analizar." },
                    )
                    analyzing = null
                }
            }
            analysis?.let { text ->
                ActionButton("Enviar al celular (Hilux Link)") {
                    val ok = pe.hilux.hmi.media.PhoneMedia.sendReport(text)
                    Toast.makeText(context, if (ok) "Enviado: ábrelo en Hilux Link y toca Compartir" else "El celular no está conectado (abre Hilux Link)",
                        Toast.LENGTH_LONG).show()
                }
                Text("${text.length / 1024} KB", color = Hmi.TextDim, fontSize = 12.sp)
            }
            uploaded?.let {
                Text(it, color = if (it.startsWith("CÓDIGO")) Hmi.Ok else Hmi.Warn, fontSize = if (it.startsWith("CÓDIGO")) 26.sp else 13.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, letterSpacing = 2.sp)
            }
        }
        // Créditos de los modelos 3D (requisito de la licencia CC BY 4.0)
        Text(
            "Modelos 3D (CC BY 4.0): \"Toyota Hilux Revo Prerunner 2021\" por Asadawut.Kaewma · " +
                "\"TOYOTA HILUX 2026\" por GARAGISTA (Sketchfab). Sonidos de motor: Joseph Sardin; derrapes: Dorian Clair (BigSoundBank, CC0). Paisajes: HDRIs de Poly Haven (CC0) por Dario Barresi, Greg Zaal, Dimitrios Savva, Alexander Scholten, Adrian Kubasa y Jarod Guest. Clima: Open-Meteo.",
            color = Hmi.TextDim, fontSize = 11.sp, modifier = Modifier.padding(bottom = 8.dp),
        )
        SelectionContainer {
            Text(report, color = Hmi.Text, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.verticalScroll(rememberScrollState()))
        }
    }
}

@Composable
private fun ActionButton(label: String, onClick: () -> Unit) {
    Text(label, color = Hmi.Text, fontSize = 15.sp,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Hmi.Panel)
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp))
}

private fun Context.tryStart(intent: Intent): Boolean = try {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
} catch (_: Exception) { false }

/** Intenta abrir las Opciones de desarrollador saltando la pantalla con contraseña del fabricante. */
private fun openDeveloperOptions(context: Context) {
    val candidates = listOf(
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$DevelopmentSettingsDashboardActivity")),
        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.DevelopmentSettings")),
        Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$DevelopmentSettingsActivity")),
    )
    if (candidates.none { context.tryStart(it) }) {
        Toast.makeText(context, "El fabricante bloqueó el acceso directo", Toast.LENGTH_LONG).show()
    }
}

private fun buildReport(context: Context): String = buildString {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    val dm = context.resources.displayMetrics
    val cpuInfo = runCatching { File("/proc/cpuinfo").readLines() }.getOrDefault(emptyList())
    val memInfo = runCatching { File("/proc/meminfo").readLines().first() }.getOrDefault("?")

    appendLine("== SISTEMA ==")
    appendLine("Android ${Build.VERSION.RELEASE}  (API ${Build.VERSION.SDK_INT})")
    appendLine("Fabricante/Modelo: ${Build.MANUFACTURER} / ${Build.MODEL}")
    appendLine("Placa/Hardware: ${Build.BOARD} / ${Build.HARDWARE}")
    appendLine("Build: ${Build.DISPLAY}")
    appendLine("Fingerprint: ${Build.FINGERPRINT}")
    appendLine("ABIs: ${Build.SUPPORTED_ABIS.joinToString()}")
    appendLine()
    appendLine("== MEMORIA REAL ==")
    appendLine("RAM total (ActivityManager): ${"%.2f".format(mem.totalMem / 1024.0 / 1024 / 1024)} GB")
    appendLine("RAM libre: ${"%.2f".format(mem.availMem / 1024.0 / 1024 / 1024)} GB")
    appendLine("/proc/meminfo: $memInfo")
    appendLine("Límite por app: ${am.memoryClass} MB (large: ${am.largeMemoryClass} MB)")
    appendLine()
    appendLine("== CPU / PANTALLA ==")
    appendLine("Núcleos: ${Runtime.getRuntime().availableProcessors()}")
    cpuInfo.filter { it.startsWith("Hardware") || it.startsWith("CPU part") }.distinct().forEach { appendLine(it) }
    appendLine("Pantalla: ${dm.widthPixels}×${dm.heightPixels}  densidad ${dm.densityDpi} dpi (×${dm.density})")
    appendLine("OpenGL ES: ${am.deviceConfigurationInfo.glEsVersion}")
    appendLine()
    append(pe.hilux.hmi.radio.FactoryRadio(context).probe())
    appendLine("== APPS DE INTERÉS ==")
    val keywords = listOf("camera", "cam", "avm", "reverse", "back", "zlink", "carlink", "autokit", "carplay", "auto",
        "can", "car", "mcu", "radio", "bt", "music", "launcher", "settings", "factory", "nav")
    val pkgs = context.packageManager.getInstalledApplications(0).map { it.packageName }.sorted()
    pkgs.filter { p -> keywords.any { p.contains(it, ignoreCase = true) } }.forEach { appendLine("  $it") }
    appendLine()
    appendLine("== TODAS LAS APPS (${pkgs.size}) ==")
    pkgs.forEach { appendLine("  $it") }
}
