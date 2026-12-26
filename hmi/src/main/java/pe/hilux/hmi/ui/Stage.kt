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
import pe.hilux.hmi.IntroSound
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

        // Haces de los faros sobre el piso (debajo del 3D: la camioneta los tapa donde corresponde)
        val clock = rememberClock()
        Canvas(Modifier.fillMaxSize()) {
            clock()
            val s = scene ?: return@Canvas
            val level = s.beamLevel.coerceIn(0f, 1.5f)
            if (level < 0.02f) return@Canvas
            val p = s.lampScreen
            for (i in 0..1) {
                val hx = p[i * 3]; val hy = p[i * 3 + 1]
                val lx = p[12 + i * 4]; val ly = p[12 + i * 4 + 1]
                val rx = p[12 + i * 4 + 2]; val ry = p[12 + i * 4 + 3]
                val cx = (lx + rx) / 2; val cy = (ly + ry) / 2
                val beam = androidx.compose.ui.graphics.Path().apply { moveTo(hx, hy); lineTo(lx, ly); lineTo(rx, ry); close() }
                drawPath(beam, Brush.linearGradient(listOf(Color(0xFFEAF2FF).copy(alpha = 0.22f * level), Color.Transparent),
                    start = Offset(hx, hy), end = Offset(cx, cy)))
                // charco de luz en el piso
                val r = kotlin.math.hypot(rx - lx, ry - ly) * 0.55f
                val pool = Offset(hx + (cx - hx) * 0.45f, hy + (cy - hy) * 0.45f)
                scale(1f, 0.35f, pivot = pool) {
                    drawCircle(Brush.radialGradient(listOf(Color(0xFFDDE8FF).copy(alpha = 0.18f * level), Color.Transparent), pool, r), r, pool)
                }
            }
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
                            s.onIntroStart = { pe.hilux.hmi.IntroSound.play(ctx) }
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

        // Brillo de los faros y de las luces traseras encima del 3D (solo si miran a la cámara)
        Canvas(Modifier.fillMaxSize()) {
            clock()
            val s = scene ?: return@Canvas
            val head = s.headLevel
            val p = s.lampScreen
            val night = s.beamLevel.coerceIn(0f, 1f)
            for (i in 0..3) {
                val vis = p[i * 3 + 2]
                if (vis < 0.02f) continue
                val c = Offset(p[i * 3], p[i * 3 + 1])
                val isHead = i < 2
                val k = vis * if (isHead) (0.25f + 0.75f * night) * head.coerceAtMost(2.5f) else (0.3f + 0.7f * night)
                if (k < 0.02f) continue
                val col = if (isHead) Color(0xFFF2F6FF) else Color(0xFFFF1400)   // rojo LED de stop (~625 nm), sin azul
                val r = size.minDimension * (if (isHead) 0.05f else 0.035f) * (0.6f + 0.4f * k)
                drawCircle(Brush.radialGradient(listOf(col.copy(alpha = (0.55f * k).coerceAtMost(0.9f)), Color.Transparent), c, r), r, c)
                drawCircle(col.copy(alpha = (0.9f * k).coerceAtMost(1f)), r * 0.12f, c)
                if (isHead && night > 0.3f) {      // destello horizontal tipo lente
                    drawLine(Brush.horizontalGradient(listOf(Color.Transparent, col.copy(alpha = 0.35f * k), Color.Transparent),
                        startX = c.x - r * 2.2f, endX = c.x + r * 2.2f), Offset(c.x - r * 2.2f, c.y), Offset(c.x + r * 2.2f, c.y), 1.5f)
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
    LaunchedEffect(revealed, scene) {
        if (!revealed) return@LaunchedEffect
        val s = scene
        if (s != null && s.supported) s.start(resetIntro = true)      // el sonido lo dispara la propia escena
        else IntroSound.play(context)                                  // sin 3D: suena igual con la bienvenida
    }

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
        lightsOn = ambience.night        // de día luces diurnas; de noche faros encendidos
        this.ambience = ambience
    }
}
