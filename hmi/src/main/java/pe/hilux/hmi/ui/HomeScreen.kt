package pe.hilux.hmi.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.WbSunny
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.Landscape
import pe.hilux.hmi.vehicle.LandscapeMode
import androidx.compose.material.icons.rounded.Landscape
import pe.hilux.hmi.vehicle.WeatherKind
import pe.hilux.hmi.vehicle.WeatherMode
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pe.hilux.hmi.ui.theme.Hmi
import pe.hilux.hmi.vehicle.DataOrigin
import pe.hilux.hmi.vehicle.VehicleState
import pe.hilux.hmi.media.MediaCommand
import pe.hilux.hmi.media.NowPlaying
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun HomeScreen(
    state: VehicleState,
    revealed: Boolean,
    updateVersion: String?,
    weather: WeatherUi,
    onOpenDrawer: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSettings: () -> Unit = { },
    nowPlaying: NowPlaying? = null,
    mediaHint: String? = null,
    onMediaCommand: (NowPlaying, MediaCommand) -> Unit = { _, _ -> },
    musicSource: MusicSource = MusicSource.SPOTIFY,
    onPickSource: (MusicSource) -> Unit = { },
    onOpenRadio: () -> Unit = { },
    onUpdate: () -> Unit = onOpenDiagnostics,
) {
    val context = LocalContext.current
    Box(
        Modifier.fillMaxSize().background(Hmi.Background)
    ) {
        // Estilo Jetour: la Hilux en su paisaje real ocupa toda la pantalla; los paneles flotan encima
        VehicleStage(
            state, revealed, weather.ambience, weather.landscape ?: Landscape.HILLS,
            selectorBottom = 200.dp, modifier = Modifier.fillMaxSize(),
        )
        // velos arriba y abajo para que se lean la barra y el dock sobre cielos claros
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.verticalGradient(listOf(Color(0xC0000000), Color(0x55000000), Color.Transparent), endY = size.height * 0.2f))
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color(0x88000000)), startY = size.height * 0.78f))
        }

        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 10.dp)) {
            TopBar(state, updateVersion, onUpdate, weather)
            Spacer(Modifier.height(10.dp))
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                DriveColumn(state, Modifier.width(270.dp).fillMaxHeight())
                // aquí se ve la camioneta (los toques pasan a la vista 3D); abajo, la barra de música
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
                    // primero se elige la fuente (Radio | Spotify); debajo, su tarjeta
                    // el selector va dentro de la tarjeta (abajo a la derecha) para no tapar la camioneta
                    val switch: @Composable () -> Unit = { SourceSwitch(musicSource, onPickSource) }
                    Column(Modifier.fillMaxWidth()) {
                        if (musicSource == MusicSource.RADIO) {
                            RadioBar(onOpen = onOpenRadio, modifier = Modifier.fillMaxWidth(), trailing = switch)
                        } else MediaBar(
                            trailing = switch,
                            now = nowPlaying, onCommand = onMediaCommand, hint = mediaHint,
                            onOpenPlayer = {
                                val pkg = nowPlaying?.takeIf { !it.fromPhone }?.packageName
                                val opened = pkg != null && context.packageManager.getLaunchIntentForPackage(pkg)
                                    ?.let { context.launchFirst(listOf(it)) } == true
                                if (!opened && !context.launchFirst(Apps.androidAuto)) context.launchFirst(Apps.music)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                OffroadColumn(state, Modifier.width(270.dp).fillMaxHeight())
            }
            Spacer(Modifier.height(12.dp))
            Dock(
                items = listOf(
                    DockEntry("Inicio", Icons.Rounded.Home, active = true) {},
                    DockEntry("Mapa", Icons.Rounded.Map) { context.launchFirst(Apps.navigation) },
                    DockEntry("Música", Icons.Rounded.MusicNote) { context.launchFirst(Apps.music) },
                    DockEntry("Android Auto", Icons.Rounded.DirectionsCar) { if (!context.launchFirst(Apps.androidAuto)) onOpenDrawer() },
                    DockEntry("Radio", Icons.Rounded.Radio) { context.launchFirst(Apps.radio) },
                    DockEntry("Teléfono", Icons.Rounded.Call) { context.launchFirst(Apps.phone) },
                    DockEntry("Apps", Icons.Rounded.Apps, onClick = onOpenDrawer),
                    DockEntry("Ajustes", Icons.Rounded.Settings, onClick = onOpenSettings),
                    DockEntry("Diagnóstico", Icons.Rounded.Info, onClick = onOpenDiagnostics),
                ),
            )
        }
    }
}

// ---------------- Barra superior ----------------

@Composable
private fun TopBar(state: VehicleState, updateVersion: String?, onUpdate: () -> Unit, weather: WeatherUi) {
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000) } }
    Box(Modifier.fillMaxWidth().height(40.dp)) {
        Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            Text("HILUX", color = Hmi.Text, fontSize = 17.sp, letterSpacing = 6.sp, fontWeight = FontWeight.Light)
            Spacer(Modifier.width(8.dp))
            Text("SRV 4×4", color = Hmi.Accent, fontSize = 11.sp, letterSpacing = 2.sp)
            Spacer(Modifier.width(20.dp))
            WeatherChip(weather)
            Spacer(Modifier.width(8.dp))
            LandscapeChip(weather)
        }
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(SimpleDateFormat("HH:mm", Locale.getDefault()).format(now), color = Hmi.Text, fontSize = 24.sp, fontWeight = FontWeight.Light)
        }
        Row(Modifier.align(Alignment.CenterEnd), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (updateVersion != null) {
                Text(
                    "↑ Actualizar a $updateVersion", color = Hmi.AccentCool, fontSize = 12.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Hmi.AccentCool.copy(alpha = 0.12f))
                        .clickable(onClick = onUpdate).padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            StatusDot("GPS ${if (state.gpsSatellites > 0) state.gpsSatellites else ""}".trim(), state.gpsFix)
            StatusDot("CELULAR", state.phoneConnected)
            StatusDot("OBD", state.engineOrigin == DataOrigin.OBD)
            Text(
                SimpleDateFormat("EEE d MMM", Locale("es")).format(now).replaceFirstChar { it.uppercase() },
                color = Hmi.TextDim, fontSize = 13.sp,
            )
        }
    }
}

/** Estado del clima para la interfaz. */
class WeatherUi(
    val ambience: Ambience,
    val mode: WeatherMode,
    val temperatureC: Float?,
    val hasReport: Boolean,
    val onCycle: () -> Unit,
    val landscape: Landscape? = null,
    val landscapeMode: LandscapeMode = LandscapeMode.AUTO,
    val onCycleLandscape: () -> Unit = {},
)

private fun kindLabel(k: WeatherKind) = when (k) {
    WeatherKind.CLEAR -> "Despejado"; WeatherKind.CLOUDY -> "Nublado"; WeatherKind.RAIN -> "Lluvia"
    WeatherKind.STORM -> "Tormenta"; WeatherKind.SNOW -> "Nieve"
}

/** Chip del clima: ícono + temperatura + modo. Tocar = siguiente modo (Auto, Sol, Nublado, …). */
@Composable
private fun WeatherChip(w: WeatherUi) {
    val icon = when {
        w.ambience.night && w.ambience.kind == WeatherKind.CLEAR -> Icons.Rounded.NightsStay
        w.ambience.kind == WeatherKind.CLEAR -> Icons.Rounded.WbSunny
        w.ambience.kind == WeatherKind.CLOUDY -> Icons.Rounded.Cloud
        w.ambience.kind == WeatherKind.RAIN -> Icons.Rounded.WaterDrop
        w.ambience.kind == WeatherKind.STORM -> Icons.Rounded.FlashOn
        else -> Icons.Rounded.AcUnit
    }
    Row(
        Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x14FFFFFF)).clickable(onClick = w.onCycle)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Hmi.Text, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        if (w.temperatureC != null && !w.temperatureC.isNaN()) {
            Text("${w.temperatureC.roundToInt()}°", color = Hmi.Text, fontSize = 13.sp)
            Spacer(Modifier.width(6.dp))
        }
        // En Auto se dice qué clima real se está mostrando (o que aún no hay datos).
        val label = if (w.mode == WeatherMode.AUTO) {
            if (w.hasReport) "Auto · ${kindLabel(w.ambience.kind)}" else "Auto · sin datos"
        } else w.mode.label
        Text(label.uppercase(), color = if (w.mode == WeatherMode.AUTO) Hmi.TextDim else Hmi.AccentCool,
            fontSize = 10.sp, letterSpacing = 1.5.sp)
    }
}

/** Chip del paisaje: tocar = siguiente (Auto, Costa, Valle andino, Puna, Selva, Campo). */
@Composable
private fun LandscapeChip(w: WeatherUi) {
    val auto = w.landscapeMode == LandscapeMode.AUTO
    val label = if (auto) "Auto · ${w.landscape?.label ?: "sin datos"}" else w.landscapeMode.label
    Row(
        Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x14FFFFFF)).clickable(onClick = w.onCycleLandscape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Landscape, contentDescription = null, tint = Hmi.Text, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label.uppercase(), color = if (auto) Hmi.TextDim else Hmi.AccentCool, fontSize = 10.sp, letterSpacing = 1.5.sp)
    }
}

@Composable
private fun StatusDot(label: String, on: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(if (on) Hmi.Ok else Hmi.TextFaint))
        Spacer(Modifier.width(5.dp))
        Text(label, color = if (on) Hmi.TextDim else Hmi.TextFaint, fontSize = 11.sp, letterSpacing = 1.sp)
    }
}

// ---------------- Columna izquierda: conducción ----------------

@Composable
private fun DriveColumn(state: VehicleState, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        GlassPanel(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                SpeedDial(state.speedKmh, state.speedOrigin, Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    HeadingStrip(state.headingDeg, state.gpsFix)
                    VerticalDivider()
                    Stat("ALTITUD", if (state.altitudeM != 0f) "${state.altitudeM.roundToInt()} m" else "--")
                }
            }
        }
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("RPM")
                    OriginChip(state.engineOrigin)
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("${(state.rpm / 10).roundToInt() * 10}", color = Hmi.Text, fontSize = 30.sp, fontWeight = FontWeight.Light)
                    Spacer(Modifier.width(6.dp))
                    Text("rpm", color = Hmi.TextDim, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
                }
                Spacer(Modifier.height(8.dp))
                RpmBar(state.rpm)
            }
        }
    }
}

// ---------------- Columna derecha: todoterreno ----------------

@Composable
private fun OffroadColumn(state: VehicleState, modifier: Modifier) {
    val tilt = state.tiltOrigin != DataOrigin.NONE
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        GlassPanel(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("TODOTERRENO")
                    OriginChip(state.tiltOrigin)
                }
                Column(Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TiltGauge(state.pitchDeg, side = true, label = "CABECEO", active = tilt, modifier = Modifier.weight(1f).fillMaxWidth())
                    TiltGauge(state.rollDeg, side = false, label = "LATERAL", active = tilt, modifier = Modifier.weight(1f).fillMaxWidth())
                }
                if (!tilt) {
                    Text("Abre Hilux Link en el celular", color = Hmi.TextFaint, fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.CenterHorizontally))
                }
            }
        }
        GlassPanel(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("MOTOR")
                    OriginChip(state.engineOrigin)
                }
                FluidBar("COMBUSTIBLE", state.fuelPercent / 100f, "${state.fuelPercent.roundToInt()} %",
                    if (state.fuelPercent < 15) Hmi.Warn else Hmi.Ok)
                FluidBar("TEMPERATURA", ((state.coolantC - 40f) / 80f), "${state.coolantC.roundToInt()} °C",
                    if (state.coolantC > 105) Hmi.Accent else Hmi.AccentCool)
            }
        }
    }
}

// ---------------- Dock ----------------

private class DockEntry(val label: String, val icon: ImageVector, val active: Boolean = false, val onClick: () -> Unit)

@Composable
private fun Dock(items: List<DockEntry>) {
    GlassPanel(Modifier.fillMaxWidth().height(80.dp)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            items.forEach { DockItem(it) }
        }
    }
}

@Composable
private fun RowScope.DockItem(entry: DockEntry) {
    Column(
        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(16.dp))
            .background(if (entry.active) Hmi.AccentCool.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = entry.onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(entry.icon, contentDescription = entry.label, tint = if (entry.active) Hmi.AccentCool else Hmi.Text, modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(4.dp))
        Text(entry.label, color = if (entry.active) Hmi.AccentCool else Hmi.TextDim, fontSize = 11.sp)
    }
}

// ---------------- Apps del radio ----------------

/**
 * Apps del radio (firmware iMotor, RK3326, Android 11), identificadas por ADB el 2026-12-25.
 * La cámara de reversa la abre sola el servicio del sistema com.imotor.backcar/.RVCService.
 */
private object Apps {
    private fun cmp(pkg: String, cls: String) = Intent(Intent.ACTION_MAIN).setClassName(pkg, cls)
    private fun pkg(p: String) = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(p)

    val navigation = listOf(pkg("com.waze"), cmp("com.imotor.navigation", "com.imotor.navigation.MainActivity"))
    val music = listOf(cmp("com.imotor.music", "com.imotor.music.ui.MainActivity"))
    val androidAuto = listOf(cmp("com.imotor.phoneconnect", "com.imotor.phoneconnect.AndroidAuto"))
    val radio = listOf(cmp("com.imotor.fmam", "com.imotor.fmam.view.MainActivity"))
    val phone = listOf(pkg("com.imotor.dialer"), Intent(Intent.ACTION_DIAL))
}

private fun Context.launchFirst(intents: List<Intent>): Boolean {
    for (intent in intents) {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
    return false
}
