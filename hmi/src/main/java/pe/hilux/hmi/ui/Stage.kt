package pe.hilux.hmi.ui

import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import pe.hilux.hmi.restartCurrentScreen
import pe.hilux.hmi.scene.HiluxScene
import pe.hilux.hmi.ui.theme.Hmi
import pe.hilux.hmi.vehicle.VehicleState
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.WeatherKind
import androidx.compose.animation.core.Animatable
import kotlinx.coroutines.delay
import kotlin.random.Random

/** Escenario central: piso iluminado + Hilux 3D (Filament) que se puede girar con el dedo. */
@Composable
fun VehicleStage(state: VehicleState, revealed: Boolean, ambience: Ambience, modifier: Modifier = Modifier) {
    var scene by remember { mutableStateOf<HiluxScene?>(null) }
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("hmi", android.content.Context.MODE_PRIVATE)
    // El modelo se lee una vez; cambiarlo guarda la elección y reinicia la pantalla (motor 3D limpio).
    val model = remember { prefs.getString("model", null)?.takeIf { it in HiluxScene.MODELS } ?: "2021" }
    var switchingTo by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(switchingTo) {
        if (switchingTo != null) {
            scene?.stop()
            delay(300)                      // deja ver el aviso
            context.restartCurrentScreen()
        }
    }
    val floor by animateFloatAsState(if (revealed) 1f else 0f, tween(1800), label = "floor")
    val flash = remember { Animatable(0f) }

    // Tormenta: relámpagos cada 5-14 s (a veces dobles)
    LaunchedEffect(ambience.kind) {
        while (ambience.kind == WeatherKind.STORM) {
            delay(Random.nextLong(5_000, 14_000))
            repeat(if (Random.nextFloat() < 0.4f) 2 else 1) {
                scene?.lightning()
                flash.snapTo(1f)
                flash.animateTo(0f, tween(350))
            }
        }
    }

    Box(modifier) {
        // Piso: halo elíptico + línea de luz, da sensación de "showroom"
        Canvas(Modifier.fillMaxSize()) {
            val cy = size.height * 0.70f
            scale(1f, 0.22f, pivot = Offset(size.width / 2, cy)) {
                drawCircle(
                    Brush.radialGradient(
                        listOf(Hmi.AccentCool.copy(alpha = 0.22f * floor), Color.Transparent),
                        center = Offset(size.width / 2, cy), radius = size.width * 0.48f,
                    ),
                    radius = size.width * 0.48f, center = Offset(size.width / 2, cy),
                )
            }
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, Hmi.AccentCool.copy(alpha = 0.5f * floor), Color.Transparent)),
                topLeft = Offset(size.width * 0.1f, cy + size.height * 0.11f),
                size = Size(size.width * 0.8f, 1.5f),
            )
        }

        // Al cambiar de modelo se recrea la vista 3D (y se libera la anterior).
        key(model) {
            val holder = remember { arrayOfNulls<HiluxScene>(1) }
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).also { tv ->
                        // El GL del emulador de Android (ranchu) se cae con los shaders de Filament: ahí se omite el 3D.
                        if (android.os.Build.HARDWARE != "ranchu") {
                            val s = HiluxScene(ctx, tv, HiluxScene.MODELS[model] ?: HiluxScene.DEFAULT_MODEL)
                            s.enableTouchOrbit()
                            holder[0] = s
                            scene = s
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            DisposableEffect(Unit) {
                onDispose {
                    holder[0]?.destroy()
                    if (scene === holder[0]) scene = null
                }
            }
        }

        WeatherParticles(ambience, flash.value, Modifier.fillMaxSize())

        // Selector de modelo: 2021 | 2026
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)
                .clip(RoundedCornerShape(10.dp)).background(Color(0x14FFFFFF)).padding(3.dp),
        ) {
            HiluxScene.MODELS.keys.forEach { year ->
                val on = year == model
                Text(
                    year, color = if (on) Hmi.Text else Hmi.TextDim, fontSize = 11.sp, letterSpacing = 1.5.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .background(if (on) Hmi.AccentCool.copy(alpha = 0.18f) else Color.Transparent)
                        .clickable(enabled = !on && switchingTo == null) {
                            prefs.edit().putString("model", year).commit()   // commit: antes de reiniciar
                            switchingTo = year
                        }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }

        // Aviso mientras se reinicia
        switchingTo?.let { year ->
            Box(Modifier.fillMaxSize().background(Color(0xCC05080C)), contentAlignment = Alignment.Center) {
                Text("Cambiando a Hilux $year…", color = Hmi.Text, fontSize = 16.sp, letterSpacing = 2.sp)
            }
        }
    }

    // Arranca la animación de entrada cuando termina la bienvenida.
    LaunchedEffect(revealed, scene) { if (revealed) scene?.start(resetIntro = true) }

    // Sin renderizar mientras el launcher está en segundo plano (ahorra GPU para Waze, etc.).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, scene) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_PAUSE -> scene?.stop()
                Lifecycle.Event.ON_RESUME -> if (revealed) scene?.start(resetIntro = false)
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    scene?.apply {
        speedKmh = state.speedKmh
        pitchDeg = state.pitchDeg
        rollDeg = state.rollDeg
        lightsOn = state.headlightsOn
        this.ambience = ambience
    }
}
