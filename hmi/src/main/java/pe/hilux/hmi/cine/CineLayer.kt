package pe.hilux.hmi.cine

import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.view.View
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import pe.hilux.hmi.IntroSound
import pe.hilux.hmi.Sfx
import pe.hilux.hmi.ui.gradeColorMatrix
import pe.hilux.hmi.ui.gradeFor
import pe.hilux.hmi.vehicle.Ambience
import java.io.File
import kotlin.random.Random

/**
 * Modo Cine: la camioneta en video pre-renderizado. En reposo se ve una imagen fija (la vista inicial); la llegada
 * y la vuelta de cámara son videos que decodifica el hardware del radio (casi sin gasto de CPU/GPU).
 * El clima se aplica como gradación de color sobre la imagen y el video (la noche ya viene renderizada de noche).
 */
@Composable
fun CineLayer(
    model: String,
    landscape: String,
    ambience: Ambience,
    revealed: Boolean,
    speedKmh: Float,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val night = ambience.night
    val folder = remember(model, landscape, night) { CineLibrary.folder(model, landscape, night) } ?: return
    val speed by rememberUpdatedState(speedKmh)

    val still by produceState<ImageBitmap?>(null, folder) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val opts = BitmapFactory.Options().apply {
                    if (android.os.Build.VERSION.SDK_INT >= 26) inPreferredConfig = android.graphics.Bitmap.Config.HARDWARE
                }
                BitmapFactory.decodeFile(File(folder, "still.jpg").path, opts)?.asImageBitmap()
            }.getOrNull()
        } ?: value
    }

    // gradación del clima (sin la parte de noche: el video nocturno ya es de noche)
    val g = gradeFor(ambience.copy(night = false))
    val b by animateFloatAsState(g[0], tween(2500), label = "cb")
    val s by animateFloatAsState(g[1], tween(2500), label = "cs")
    val r by animateFloatAsState(g[2], tween(2500), label = "cr")
    val gg by animateFloatAsState(g[3], tween(2500), label = "cg")
    val bb by animateFloatAsState(g[4], tween(2500), label = "cbb")
    val matrix = gradeColorMatrix(floatArrayOf(b, s, r, gg, bb))
    val composeFilter = remember(b, s, r, gg, bb) { ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(matrix)) }
    val layerPaint = remember(b, s, r, gg, bb) {
        android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(matrix) }
    }

    var introDone by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf<String?>(null) }     // "intro" | "orbit"
    var videoOnScreen by remember { mutableStateOf(false) }

    LaunchedEffect(revealed) { if (revealed && !introDone && playing == null) playing = "intro" }

    // Vuelta de cámara automática estacionado: la primera a los 40 s, luego cada 2-4 minutos
    LaunchedEffect(introDone) {
        if (!introDone) return@LaunchedEffect
        delay(40_000)
        while (true) {
            if (speed < 5f && playing == null) { playing = "orbit"; Sfx.play(context, Sfx.REV) }
            delay(Random.nextLong(120_000, 240_000))
        }
    }

    // En segundo plano no se reproduce nada
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP && playing != null) {
                if (playing == "intro") introDone = true
                playing = null; videoOnScreen = false
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    Box(
        modifier.pointerInput(introDone) {
            detectTapGestures(onDoubleTap = {
                if (introDone && playing == null) { playing = "orbit"; Sfx.play(context, Sfx.REV) }
            })
        },
    ) {
        // imagen fija debajo del video (es su último cuadro): al terminar el video no se nota el cambio
        val showStill = introDone || (playing == "intro" && videoOnScreen)
        if (showStill) Crossfade(still, animationSpec = tween(1200), label = "still") { bmp ->
            if (bmp != null) Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, colorFilter = composeFilter)
        }
        val clip = playing
        if (clip != null) {
            CineVideo(
                file = File(folder, "$clip.mp4"),
                layerPaint = layerPaint,
                visible = videoOnScreen,
                onStarted = {
                    videoOnScreen = true
                    if (clip == "intro") IntroSound.play(context)
                },
                onDone = {
                    if (clip == "intro") introDone = true
                    playing = null; videoOnScreen = false
                },
            )
        }
    }
}

/** Un video a pantalla completa (recorte centrado) en un TextureView, con la gradación como pintura de la capa. */
@Composable
private fun CineVideo(file: File, layerPaint: android.graphics.Paint, visible: Boolean, onStarted: () -> Unit, onDone: () -> Unit) {
    val started by rememberUpdatedState(onStarted)
    val done by rememberUpdatedState(onDone)
    val holder = remember { arrayOfNulls<MediaPlayer>(1) }
    DisposableEffect(file) { onDispose { holder[0]?.release(); holder[0] = null } }
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        val tv = this@apply
                        holder[0] = runCatching {
                            MediaPlayer().apply {
                                setSurface(Surface(st))
                                setDataSource(file.path)
                                setOnVideoSizeChangedListener { _, vw, vh -> centerCrop(tv, vw, vh) }
                                setOnInfoListener { _, what, _ ->
                                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) started(); false
                                }
                                setOnCompletionListener { done() }
                                setOnErrorListener { _, _, _ -> done(); true }
                                setOnPreparedListener { it.start() }
                                prepareAsync()
                            }
                        }.getOrElse { done(); null }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        holder[0]?.release(); holder[0] = null; return true
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        },
        update = { it.setLayerType(View.LAYER_TYPE_HARDWARE, layerPaint) },
        modifier = Modifier.fillMaxSize().alpha(if (visible) 1f else 0f),
    )
}

/** Escala el video para llenar la vista sin deformarse (recorta lo que sobra), como ContentScale.Crop. */
private fun centerCrop(tv: TextureView, vw: Int, vh: Int) {
    if (vw <= 0 || vh <= 0 || tv.width <= 0 || tv.height <= 0) return
    val sx = tv.width.toFloat() / vw; val sy = tv.height.toFloat() / vh
    val s = maxOf(sx, sy)
    val m = android.graphics.Matrix()
    m.setScale(vw * s / tv.width, vh * s / tv.height, tv.width / 2f, tv.height / 2f)
    tv.setTransform(m)
}
