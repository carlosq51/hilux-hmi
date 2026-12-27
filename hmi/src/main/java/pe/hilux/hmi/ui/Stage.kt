package pe.hilux.hmi.ui

import android.graphics.BlurMaskFilter
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pe.hilux.hmi.GraphicsQuality
import pe.hilux.hmi.IntroSound
import pe.hilux.hmi.cine.CineLayer
import pe.hilux.hmi.cine.CineLibrary
import pe.hilux.hmi.Sfx
import pe.hilux.hmi.restartCurrentScreen
import pe.hilux.hmi.scene.HiluxScene
import pe.hilux.hmi.scene.Scenery
import pe.hilux.hmi.ui.theme.Hmi
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.Landscape
import pe.hilux.hmi.vehicle.VehicleState
import pe.hilux.hmi.vehicle.WeatherKind
import kotlin.math.abs
import kotlin.random.Random

/**
 * Escenario a pantalla completa, estilo Jetour: foto panorámica real del paisaje + Hilux 3D (Filament) con la luz
 * y el sol de esa misma foto, sombra en el piso, y paneles encima. Se gira con el dedo; el paisaje gira con ella.
 */
@Composable
fun VehicleStage(
    state: VehicleState,
    revealed: Boolean,
    ambience: Ambience,
    landscape: Landscape,
    selectorBottom: Dp,
    modifier: Modifier = Modifier,
) {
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
    val flash = remember { Animatable(0f) }
    val sceneryName = Scenery.nameFor(landscape)

    // Calidad gráfica (Ajustes). En Cine, mientras no estén los videos de este paisaje, se ve el 3D en BAJA.
    val quality = remember { GraphicsQuality.load(context) }
    val cine = quality == GraphicsQuality.CINE && CineLibrary.available
    val cineStatus by remember(model, sceneryName) { CineLibrary.status(model, sceneryName) }.collectAsState()
    if (cine) LaunchedEffect(model, sceneryName) { CineLibrary.ensure(model, sceneryName) }
    val cineReady = cine && cineStatus is CineLibrary.Status.Ready
    val quality3d = if (quality == GraphicsQuality.CINE) GraphicsQuality.BAJA else quality
    remember { Sfx.load(context.applicationContext) }
    val speedNow by rememberUpdatedState(state.speedKmh)

    // Tormenta: relámpagos cada 5-14 s (a veces dobles) y su trueno, que llega después según la distancia
    LaunchedEffect(ambience.kind) {
        while (ambience.kind == WeatherKind.STORM) {
            delay(Random.nextLong(5_000, 14_000))
            val near = Random.nextFloat() < 0.4f
            launch {
                delay(if (near) Random.nextLong(250, 700) else Random.nextLong(1_200, 3_000))
                if (speedNow < 5f) Sfx.play(context, if (near) Sfx.THUNDER_NEAR else Sfx.THUNDER_FAR)   // manejando, sin truenos
            }
            repeat(if (near || Random.nextFloat() < 0.3f) 2 else 1) {
                scene?.lightning()
                flash.snapTo(if (near) 1f else 0.6f)
                flash.animateTo(0f, tween(350))
            }
        }
    }

    // Hacia dónde mira la cámara (el fondo se redibuja solo si cambia) y cuándo hay un cuadro 3D nuevo
    // (brillos y sombras se redibujan solo entonces; estacionado, la pantalla queda quieta y sin gasto).
    var camYaw by remember { mutableFloatStateOf(0f) }
    var camPitch by remember { mutableFloatStateOf(HiluxScene.HOME_PITCH) }
    val frame = remember { mutableIntStateOf(0) }
    LaunchedEffect(scene) {
        val s = scene ?: return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            if (s.frameVersion != frame.intValue) {
                frame.intValue = s.frameVersion
                if (abs(s.cameraYaw - camYaw) > 0.0003f) camYaw = s.cameraYaw
                if (abs(s.cameraPitch - camPitch) > 0.0003f) camPitch = s.cameraPitch
            }
        }
    }
    val clock = { frame.intValue }

    Box(modifier) {
        PhotoBackdrop(sceneryName, ambience, { if (cineReady) 0f else camYaw }, { if (cineReady) HiluxScene.HOME_PITCH else camPitch }, Modifier.fillMaxSize())

        if (cineReady) {
            CineLayer(model, sceneryName, ambience, revealed, state.speedKmh, Modifier.fillMaxSize())
        } else {

            // Sombras en el piso (debajo del 3D): contacto bajo la camioneta + sombra del sol
            val shadows = remember { SoftShadows() }
            Canvas(Modifier.fillMaxSize()) {
                clock()
                val s = scene ?: return@Canvas
                if (!s.shadowsReady) return@Canvas
                val night = ambience.night
                shadows.draw(this, s.sunShadow, s.sunShadowCount, 0.55f * s.sunShadowStrength, size.minDimension * 0.012f)
                shadows.draw(this, s.footprint, 4, if (night) 0.75f else 0.6f, size.minDimension * 0.03f)
                shadows.draw(this, s.footprint, 4, 0.5f, size.minDimension * 0.008f, shrink = 0.9f)
            }

            // Haces de los faros sobre el piso (debajo del 3D: la camioneta los tapa donde corresponde)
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
                    drawPath(beam, Brush.linearGradient(listOf(Color(0xFFFFF4E0).copy(alpha = 0.20f * level), Color.Transparent),
                        start = Offset(hx, hy), end = Offset(cx, cy)))
                    val r = kotlin.math.hypot(rx - lx, ry - ly) * 0.55f
                    val pool = Offset(hx + (cx - hx) * 0.45f, hy + (cy - hy) * 0.45f)
                    scale(1f, 0.35f, pivot = pool) {
                        drawCircle(Brush.radialGradient(listOf(Color(0xFFFFF0DA).copy(alpha = 0.16f * level), Color.Transparent), pool, r), r, pool)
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
                                val s = HiluxScene(ctx, tv, HiluxScene.MODELS[model] ?: HiluxScene.DEFAULT_MODEL, quality3d)
                                s.enableTouchOrbit()
                                s.onIntroStart = { IntroSound.play(ctx) }
                                s.onSound = { Sfx.play(ctx, it) }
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
                    // de día casi nada (el sol manda); de noche, halo de lente
                    val k = vis * if (isHead) (0.08f + 0.92f * night) * head.coerceAtMost(2.5f) else (0.15f + 0.85f * night)
                    if (k < 0.02f) continue
                    val col = if (isHead) Color(0xFFF4F7FF) else Color(0xFFFF1400)   // rojo LED de stop (~625 nm), sin azul
                    val r = size.minDimension * (if (isHead) 0.045f else 0.03f) * (0.6f + 0.4f * k)
                    drawCircle(Brush.radialGradient(listOf(col.copy(alpha = (0.5f * k).coerceAtMost(0.85f)), Color.Transparent), c, r), r, c)
                    drawCircle(col.copy(alpha = (0.85f * k).coerceAtMost(1f)), r * 0.1f, c)
                }
            }
        }

        WeatherParticles(ambience, flash.value, Modifier.fillMaxSize())

        // Selector de modelo: 2021 | 2026
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = selectorBottom)
                .clip(RoundedCornerShape(10.dp)).background(Color(0x66080C12)).padding(3.dp),
        ) {
            HiluxScene.MODELS.keys.forEach { year ->
                val on = year == model
                Text(
                    year, color = if (on) Hmi.Text else Hmi.TextDim, fontSize = 11.sp, letterSpacing = 1.5.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .background(if (on) Color(0x33FFFFFF) else Color.Transparent)
                        .clickable(enabled = !on && switchingTo == null) {
                            prefs.edit().putString("model", year).commit()   // commit: antes de reiniciar
                            switchingTo = year
                        }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }

        // Modo Cine: progreso de la descarga de los videos de este paisaje
        if (cine && !cineReady) {
            val msg = when (val st = cineStatus) {
                is CineLibrary.Status.Downloading -> "Descargando modo Cine… ${(st.progress * 100).toInt()} %"
                is CineLibrary.Status.Failed -> "Modo Cine: sin conexión, se reintenta al cambiar de paisaje"
                else -> "Preparando modo Cine…"
            }
            Text(
                msg, color = Hmi.TextDim, fontSize = 11.sp, letterSpacing = 1.sp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = selectorBottom + 34.dp)
                    .clip(RoundedCornerShape(10.dp)).background(Color(0x99080C12)).padding(horizontal = 12.dp, vertical = 5.dp),
            )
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
        if (!revealed || cineReady) return@LaunchedEffect          // en Cine suena con el video de llegada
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
        scenery = sceneryName
    }
}

/**
 * Polígonos negros difuminados (sombras suaves) con blur nativo (acelerado por hardware desde Android 9).
 * Los filtros de blur se guardan por radio: crear uno por cuadro llenaba la memoria de objetos.
 */
private class SoftShadows {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    private val filters = HashMap<Int, BlurMaskFilter>()

    fun draw(scope: DrawScope, pts: FloatArray, n: Int, alpha: Float, blur: Float, shrink: Float = 1f) {
        if (n < 3 || alpha < 0.01f) return
        var cx = 0f; var cy = 0f
        for (i in 0 until n) { cx += pts[i * 2]; cy += pts[i * 2 + 1] }
        cx /= n; cy /= n
        path.reset()
        for (i in 0 until n) {
            val x = cx + (pts[i * 2] - cx) * shrink
            val y = cy + (pts[i * 2 + 1] - cy) * shrink
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        paint.color = Color.Black.copy(alpha = alpha.coerceIn(0f, 1f)).toArgb()
        val r = blur.toInt()
        paint.maskFilter = if (r > 0) filters.getOrPut(r) { BlurMaskFilter(r.toFloat(), BlurMaskFilter.Blur.NORMAL) } else null
        scope.drawIntoCanvas { it.nativeCanvas.drawPath(path, paint) }
    }
}
