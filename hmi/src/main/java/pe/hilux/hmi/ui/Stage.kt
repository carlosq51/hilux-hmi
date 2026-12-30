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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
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
import pe.hilux.hmi.Quality
import pe.hilux.hmi.Sfx
import pe.hilux.hmi.restartCurrentScreen
import pe.hilux.hmi.scene.CinePlayer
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

    // Calidad gráfica (Ajustes): por separado para el fondo y para el 3D
    val quality3d = remember { GraphicsQuality.load3d(context) }
    val qualityBg = remember { GraphicsQuality.loadBackground(context) }
    val show3d = quality3d != Quality.APAGADO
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
        PhotoBackdrop(sceneryName, ambience, { camYaw }, { camPitch }, Modifier.fillMaxSize(), qualityBg)

        if (show3d) {

            // Sombras en el piso (debajo del 3D): contacto bajo la camioneta + sombra del sol
            val shadows = remember { SoftShadows() }
            Canvas(Modifier.fillMaxSize()) {
                clock()
                val s = scene ?: return@Canvas
                if (!s.shadowsReady) return@Canvas
                val night = ambience.night
                val k = 1f - s.cineCoverage                    // el video del modo cine trae su propia sombra
                if (k < 0.01f) return@Canvas
                shadows.draw(this, s.sunShadow, s.sunShadowCount, 0.55f * s.sunShadowStrength * k, size.minDimension * 0.012f)
                shadows.draw(this, s.footprint, 4, (if (night) 0.75f else 0.6f) * k, size.minDimension * 0.03f)
                shadows.draw(this, s.footprint, 4, 0.5f * k, size.minDimension * 0.008f, shrink = 0.9f)
            }

            // Haces de los faros sobre el piso (debajo del 3D: la camioneta los tapa donde corresponde)
            Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }) {
                clock()
                val s = scene ?: return@Canvas
                val level = s.beamLevel.coerceIn(0f, 1.5f)
                if (level < 0.02f) return@Canvas
                val p = s.lampScreen
                // Solo en el centro: antes los haces cruzaban por debajo del panel TODOTERRENO (paneles de 270 dp + márgenes)
                val side = 300.dp.toPx().coerceAtMost(size.width * 0.3f)
                clipRect(left = side, right = size.width - side) {
                for (i in 0..1) {
                    val hx = p[i * 3]; val hy = p[i * 3 + 1]
                    // haz más corto (70 %): se apaga antes de llegar a los paneles
                    val lx = hx + (p[12 + i * 4] - hx) * 0.7f; val ly = hy + (p[12 + i * 4 + 1] - hy) * 0.7f
                    val rx = hx + (p[12 + i * 4 + 2] - hx) * 0.7f; val ry = hy + (p[12 + i * 4 + 3] - hy) * 0.7f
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
                // se desvanecen suave antes de los paneles (sin el corte recto)
                val fade = 90.dp.toPx()
                drawRect(Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - side - fade, endX = size.width - side),
                    topLeft = Offset(size.width - side - fade, 0f), size = androidx.compose.ui.geometry.Size(fade, size.height),
                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
                drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = side, endX = side + fade),
                    topLeft = Offset(side, 0f), size = androidx.compose.ui.geometry.Size(fade, size.height),
                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            }

            // En el emulador con GPU del PC (-gpu host) se fuerza con: adb shell touch /data/local/tmp/hmi_force3d
            val gl3dOk = remember { android.os.Build.HARDWARE != "ranchu" || java.io.File("/data/local/tmp/hmi_force3d").exists() }
            // Al cambiar de modelo se recrea la vista 3D (y se libera la anterior).
            key(model) {
                val holder = remember { arrayOfNulls<HiluxScene>(1) }
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).also { tv ->
                            // El GL del emulador de Android (ranchu) se cae con los shaders de Filament: ahí se omite el 3D.
                            if (gl3dOk) {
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

            // Modo cine (Hilux 2026): videos pre-renderizados encima del 3D, en su propia vista transparente
            if (model == "2026" && remember { GraphicsQuality.loadCine(context) } && gl3dOk) {
                key(model) {
                    val cineHolder = remember { arrayOfNulls<CinePlayer>(1) }
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).also { tv ->
                                cineHolder[0] = CinePlayer(ctx, tv)
                                @Suppress("ClickableViewAccessibility")
                                tv.setOnTouchListener { _, e -> scene?.dispatchTouch(e) ?: false }   // girar con el dedo
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                    LaunchedEffect(scene) { scene?.cine = cineHolder[0] }
                    DisposableEffect(Unit) {
                        onDispose { scene?.cine = null; cineHolder[0]?.release() }
                    }
                }
            }

            // Humo de las llantas al derrapar (llegada y trompo), encima del 3D
            TireSmoke(scene, clock, ambience.night, Modifier.fillMaxSize())

            // Brillo de los faros y de las luces traseras encima del 3D (solo si miran a la cámara). Sigue la forma
            // real de cada luz en perspectiva (la franja del faro, el bloque del stop), no un círculo plano.
            Canvas(Modifier.fillMaxSize()) {
                clock()
                val s = scene ?: return@Canvas
                val head = s.headLevel
                val p = s.lampScreen
                val night = s.beamLevel.coerceIn(0f, 1f)
                for (i in 0..3) {
                    val vis = p[i * 3 + 2]
                    if (vis < 0.02f) continue
                    val isHead = i < 2
                    // de día casi nada (el sol manda); de noche, halo de lente
                    val k = vis * if (isHead) (0.08f + 0.92f * night) * head.coerceAtMost(2.5f) else (0.15f + 0.85f * night)
                    if (k < 0.02f) continue
                    val col = if (isHead) Color(0xFFF4F7FF) else Color(0xFFFF1400)   // rojo LED de stop (~625 nm), sin azul
                    val a = Offset(p[20 + i * 4], p[20 + i * 4 + 1])
                    val b = Offset(p[20 + i * 4 + 2], p[20 + i * 4 + 3])
                    drawLampGlow(a, b, col, k, size.minDimension * (if (isHead) 0.03f else 0.022f))
                }
            }
        }

        WeatherParticles(ambience, flash.value, Modifier.fillMaxSize())

        // El modelo (2021 | 2026) se elige en Ajustes: se cambia una sola vez y así no ocupa la pantalla principal.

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

/**
 * Brillo de una luz con su forma: una cápsula difusa del extremo [a] al [b] (la luz proyectada en perspectiva),
 * con un núcleo nítido sobre la mica. Al girar la camioneta se acorta, se alarga y se inclina como el faro real.
 */
private fun DrawScope.drawLampGlow(a: Offset, b: Offset, col: Color, k: Float, radius: Float) {
    val len = (b - a).getDistance()
    val r = radius * (0.6f + 0.4f * k)
    val steps = (len / (r * 0.35f)).toInt().coerceIn(1, 10)
    val alpha = (0.42f * k / kotlin.math.sqrt(steps.toFloat())).coerceAtMost(0.7f)
    for (j in 0..steps) {
        val c = a + (b - a) * (j / steps.toFloat())
        drawCircle(Brush.radialGradient(listOf(col.copy(alpha = alpha), Color.Transparent), c, r), r, c)
    }
    drawLine(col.copy(alpha = (0.9f * k).coerceAtMost(1f)), a, b, strokeWidth = (r * 0.16f).coerceAtLeast(1.5f),
        cap = androidx.compose.ui.graphics.StrokeCap.Round)
}

private class Puff(var x: Float, var y: Float, var vx: Float, var vy: Float, var age: Float, val life: Float, val size: Float)

/**
 * Humo de las llantas: bocanadas que salen del contacto de cada rueda trasera (y algo de las delanteras), crecen,
 * suben y se disipan. El tamaño sigue a la escala de la camioneta en pantalla (lejos, humo chico).
 */
@Composable
private fun TireSmoke(scene: HiluxScene?, frame: () -> Int, night: Boolean, modifier: Modifier) {
    val puffs = remember { ArrayList<Puff>() }
    val tick = remember { mutableIntStateOf(0) }
    val active = remember { mutableStateOf(false) }
    LaunchedEffect(scene) {
        val s = scene ?: return@LaunchedEffect
        var last = 0L
        var spawn = 0f
        while (true) {
            val now = withFrameNanos { it }
            val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.05f)
            last = now
            val level = s.smokeLevel
            if (level <= 0.01f && puffs.isEmpty()) { active.value = false; delay(120); last = 0L; continue }
            active.value = true
            val w = s.wheelScreen
            val scale = kotlin.math.hypot(w[4] - w[0], w[5] - w[1]).coerceAtLeast(20f) / 260f   // largo entre ejes en px
            spawn += dt * 36f * level
            while (spawn >= 1f && puffs.size < 90) {
                spawn -= 1f
                val wheel = if (Random.nextFloat() < 0.8f) 2 + Random.nextInt(2) else Random.nextInt(2)
                puffs += Puff(
                    w[wheel * 2] + (Random.nextFloat() - 0.5f) * 14f * scale, w[wheel * 2 + 1] - 4f * scale,
                    (Random.nextFloat() - 0.5f) * 90f * scale, -(20f + Random.nextFloat() * 40f) * scale,
                    0f, 1.8f + Random.nextFloat() * 1.4f, (28f + Random.nextFloat() * 26f) * scale,
                )
            }
            val it = puffs.iterator()
            while (it.hasNext()) {
                val p = it.next()
                p.age += dt
                if (p.age >= p.life) { it.remove(); continue }
                p.x += p.vx * dt; p.y += p.vy * dt
                p.vx *= 0.97f; p.vy *= 0.985f
            }
            tick.intValue++
        }
    }
    if (!active.value) return
    Canvas(modifier) {
        tick.intValue; frame()
        val base = if (night) Color(0xFF9AA3AE) else Color(0xFFE4E4E2)
        for (p in puffs) {
            val f = p.age / p.life
            val r = p.size * (0.5f + 2.2f * f)
            val alpha = 0.32f * (1f - f) * (1f - f) * kotlin.math.min(1f, p.age * 6f)
            val c = Offset(p.x, p.y)
            drawCircle(Brush.radialGradient(listOf(base.copy(alpha = alpha), base.copy(alpha = alpha * 0.4f), Color.Transparent), c, r), r, c)
        }
    }
}
