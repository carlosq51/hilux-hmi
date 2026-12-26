package pe.hilux.hmi.scene

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.Matrix
import android.view.Choreographer
import android.view.TextureView
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.android.UiHelper
import com.google.android.filament.utils.Manipulator
import com.google.android.filament.utils.ModelViewer
import com.google.android.filament.utils.Utils
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.WeatherKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Escena 3D de la Hilux con Filament.
 * Modelos en assets/models (ver tools/blender/convert_model.py y CREDITS.md). Convenciones: metros, frente +X, arriba +Y,
 * ruedas wheel_FL/FR/RL/RR con el origen en el eje, materiales "Headlight" y "Taillight" emisivos.
 */
class HiluxScene(
    context: Context,
    private val textureView: TextureView,
    private val modelAsset: String = DEFAULT_MODEL,
) : Choreographer.FrameCallback {

    // ---- Entradas que la interfaz actualiza ----
    @Volatile var speedKmh = 0f
    @Volatile var pitchDeg = 0f
    @Volatile var rollDeg = 0f
    @Volatile var lightsOn = true
    @Volatile var ambience = Ambience()

    /** false si la GPU no soporta GLES 3: la escena queda vacía (no se renderiza). */
    var supported = true
        private set

    /** Relámpago: destello de luz que se apaga en ~0.3 s. */
    fun lightning() { flash = 1f }
    @Volatile private var flash = 0f

    private val engine = Engine.create()
    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply { isOpaque = false }
    private val manipulator = Manipulator.Builder()
        .targetPosition(0f, 0.2f, 0f)
        .orbitHomePosition(7.6f, 2.7f, 6.9f)   // 3/4 delantero derecho, como en la referencia
        .zoomSpeed(0.05f)
        .orbitSpeed(0.004f, 0.004f)
        .viewport(max(1, textureView.width), max(1, textureView.height))
        .build(Manipulator.Mode.ORBIT)
    private val viewer = ModelViewer(textureView, engine, uiHelper, manipulator)
    private val choreographer = Choreographer.getInstance()

    private var center = floatArrayOf(0f, 0f, 0f)
    private var groundY = 0f
    private val wheels = mutableListOf<Pair<Int, FloatArray>>()   // instancia de transform + matriz base
    private val headlights = mutableListOf<MaterialInstance>()
    private val taillights = mutableListOf<MaterialInstance>()
    private val paint = mutableListOf<MaterialInstance>()
    private lateinit var indirect: IndirectLight

    /** Iluminación actual (se interpola hacia la del clima elegido). */
    private val cur = Lighting(110_000f, floatArrayOf(1f, 0.96f, 0.9f), 28_000f, 0.22f, 1f)

    private var startNanos = 0L
    private var lastNanos = 0L
    private var wheelAngle = 0f
    private var smoothPitch = 0f
    private var smoothRoll = 0f
    private var lightLevel = 0f

    init {
        textureView.isOpaque = false
        viewer.cameraFocalLength = 38f
        viewer.view.blendMode = View.BlendMode.TRANSLUCENT
        viewer.view.antiAliasing = View.AntiAliasing.FXAA
        viewer.renderer.clearOptions = viewer.renderer.clearOptions.apply {
            clear = true
            clearColor = floatArrayOf(0f, 0f, 0f, 0f)
        }
        indirect = buildStudioLight()
        viewer.scene.indirectLight = indirect
        // Los materiales glTF necesitan GLES 3 (nivel 1). En GPUs más viejas se omite el 3D en vez de cerrarse.
        supported = engine.activeFeatureLevel != Engine.FeatureLevel.FEATURE_LEVEL_0
        if (supported) loadModel(context)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun enableTouchOrbit() = textureView.setOnTouchListener(viewer)

    private var running = false

    fun start(resetIntro: Boolean) {
        if (!supported) return
        if (resetIntro) startNanos = 0L
        if (running) return
        running = true
        lastNanos = 0L
        choreographer.postFrameCallback(this)
    }

    fun stop() {
        running = false
        choreographer.removeFrameCallback(this)
    }

    fun destroy() {
        stop()
        runCatching {
            viewer.destroyModel()
            uiHelper.detach()
            engine.destroy()
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        choreographer.postFrameCallback(this)
        if (startNanos == 0L) startNanos = frameTimeNanos
        if (lastNanos == 0L) lastNanos = frameTimeNanos
        val dt = ((frameTimeNanos - lastNanos) / 1e9f).coerceIn(0f, 0.1f)
        val t = (frameTimeNanos - startNanos) / 1e9f
        lastNanos = frameTimeNanos

        updateRoot(t, dt)
        updateWheels(dt)
        updateAmbience(dt)
        updateLights(dt)
        viewer.render(frameTimeNanos)
    }

    // ---------------- Modelo ----------------

    private fun loadModel(context: Context) {
        val bytes = context.assets.open(modelAsset).use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
        viewer.loadModelGlb(buffer)
        val asset = viewer.asset ?: return

        val box = asset.boundingBox
        center = box.center.copyOf()
        groundY = -box.halfExtent[1]  // tras centrar, el suelo queda en -halfExtentY

        val tm = engine.transformManager
        for (name in listOf("wheel_FL", "wheel_FR", "wheel_RL", "wheel_RR")) {
            val entity = asset.getFirstEntityByName(name)
            if (entity == 0) continue
            val inst = tm.getInstance(entity)
            wheels += inst to tm.getTransform(inst, FloatArray(16))
        }

        val rm = engine.renderableManager
        for (entity in asset.renderableEntities) {
            val ri = rm.getInstance(entity)
            for (p in 0 until rm.getPrimitiveCount(ri)) {
                val mi = rm.getMaterialInstanceAt(ri, p)
                when (mi.name) {
                    "Headlight" -> headlights += mi
                    "Taillight" -> taillights += mi
                    "Paint" -> paint += mi
                }
            }
        }
    }

    private val root = FloatArray(16)

    /** Vueltas de rueda que suma la entrada (grados) y última posición, para rodar según lo recorrido. */
    private var introRollDeg = 0f
    private var lastPx = 0f
    private var lastPz = 0f

    /**
     * Entrada tipo VW: la camioneta aparece lejos, al fondo de la escena (detrás del punto de llegada, vista
     * desde la cámara), viene hacia la cámara por una curva, gira hasta quedar en 3/4, frena suave y, al
     * detenerse, la nariz se hunde un poco y rebota (transferencia de peso). Luego, inclinación real.
     *
     * Camino: curva de Bézier en el piso (x, z) de P0 (lejos) a P1 (control) a P2 = (0, 0); al final la
     * tangente apunta a +X, así que termina mirando hacia donde mira siempre.
     */
    private fun updateRoot(t: Float, dt: Float) {
        val asset = viewer.asset ?: return
        val u = min(1f, t / INTRO_SECONDS)
        val b = easeOutQuart(u)                                         // 0 → 1, frenado progresivo
        val ib = 1f - b
        val px = ib * ib * P0X + 2f * ib * b * P1X                      // P2 = (0, 0)
        val pz = ib * ib * P0Z + 2f * ib * b * P1Z
        val tx = 2f * ib * (P1X - P0X) + 2f * b * (0f - P1X)             // tangente = dirección de avance
        val tz = 2f * ib * (P1Z - P0Z) + 2f * b * (0f - P1Z)
        val yaw = Math.toDegrees(atan2(-tz, tx).toDouble()).toFloat()   // frente +X girado hacia la tangente
        if (t == 0f || u <= 0f) { lastPx = px; lastPz = pz; introRollDeg = 0f }
        introRollDeg += sqrt((px - lastPx) * (px - lastPx) + (pz - lastPz) * (pz - lastPz)) /
            (PI.toFloat() * WHEEL_DIAMETER) * 360f
        lastPx = px; lastPz = pz
        val after = t - INTRO_SECONDS
        val brakeDip = if (after < 0f) -BRAKE_DIP * smoothstep(0.55f, 1f, u)   // nariz abajo al frenar
        else -BRAKE_DIP * exp(-after * 4f) * cos(after * 9f)                 // rebote amortiguado

        val k = 1f - exp(-dt * 6f)  // suavizado
        smoothPitch += (pitchDeg.coerceIn(-35f, 35f) - smoothPitch) * k
        smoothRoll += (rollDeg.coerceIn(-35f, 35f) - smoothRoll) * k

        Matrix.setIdentityM(root, 0)
        Matrix.translateM(root, 0, px, 0f, pz)                // posición en el camino de entrada
        Matrix.translateM(root, 0, 0f, groundY, 0f)          // pivote en el suelo
        Matrix.rotateM(root, 0, yaw, 0f, 1f, 0f)              // rumbo en la curva (0 al llegar)
        Matrix.rotateM(root, 0, smoothPitch + brakeDip, 0f, 0f, 1f)   // nariz arriba = +Z
        Matrix.rotateM(root, 0, smoothRoll, 1f, 0f, 0f)       // lado derecho abajo = +X
        Matrix.translateM(root, 0, 0f, -groundY, 0f)
        Matrix.translateM(root, 0, -center[0], -center[1], -center[2])

        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), root)
    }

    private val wheelTmp = FloatArray(16)

    private fun updateWheels(dt: Float) {
        // rueda 265/65R17 ≈ 0.77 m de diámetro
        val degPerSec = (speedKmh / 3.6f) / (PI.toFloat() * WHEEL_DIAMETER) * 360f
        wheelAngle = (wheelAngle + degPerSec * dt) % 360f
        val angle = (wheelAngle + introRollDeg) % 360f
        val tm = engine.transformManager
        for ((inst, base) in wheels) {
            Matrix.rotateM(wheelTmp, 0, base, 0, -angle, 0f, 0f, 1f)
            tm.setTransform(inst, wheelTmp)
        }
    }

    // ---------------- Clima ----------------

    private class Lighting(
        var sun: Float, val sunColor: FloatArray, var ibl: Float, var roughness: Float, var lamps: Float,
    )

    /** Valores de luz por clima (lux para el sol y el ambiente; la cámara está fija en "día soleado"). */
    private fun targetFor(a: Ambience): Lighting {
        val day = when (a.kind) {
            WeatherKind.CLEAR -> Lighting(110_000f, floatArrayOf(1f, 0.95f, 0.86f), 28_000f, 0.22f, 1f)
            WeatherKind.CLOUDY -> Lighting(22_000f, floatArrayOf(0.95f, 0.97f, 1f), 30_000f, 0.25f, 1.3f)
            WeatherKind.RAIN -> Lighting(8_000f, floatArrayOf(0.85f, 0.9f, 1f), 19_000f, 0.05f, 1.8f)   // pintura mojada
            WeatherKind.STORM -> Lighting(4_000f, floatArrayOf(0.8f, 0.85f, 1f), 13_000f, 0.04f, 2.2f)
            WeatherKind.SNOW -> Lighting(30_000f, floatArrayOf(0.92f, 0.96f, 1f), 42_000f, 0.3f, 1.4f)
        }
        if (!a.night) return day
        // Noche: luz de luna fría, ambiente bajo y faros protagonistas
        return Lighting(2_500f, floatArrayOf(0.6f, 0.7f, 1f), day.ibl * 0.22f, day.roughness, 3f)
    }

    private fun updateAmbience(dt: Float) {
        val target = targetFor(ambience)
        val k = 1f - exp(-dt * 1.5f)   // transición de ~2 s
        cur.sun += (target.sun - cur.sun) * k
        cur.ibl += (target.ibl - cur.ibl) * k
        cur.roughness += (target.roughness - cur.roughness) * k
        cur.lamps += (target.lamps - cur.lamps) * k
        for (i in 0..2) cur.sunColor[i] += (target.sunColor[i] - cur.sunColor[i]) * k
        flash = max(0f, flash - dt * 3.5f)

        val lm = engine.lightManager
        val li = lm.getInstance(viewer.light)
        if (li != 0) {
            lm.setIntensity(li, cur.sun)
            lm.setColor(li, cur.sunColor[0], cur.sunColor[1], cur.sunColor[2])
        }
        indirect.intensity = cur.ibl + flash * 140_000f
        paint.forEach { runCatching { it.setParameter("roughnessFactor", cur.roughness) } }
    }

    private fun updateLights(dt: Float) {
        val target = if (lightsOn) 1f else 0f
        lightLevel += (target - lightLevel) * (1f - exp(-dt * 4f))
        val h = lightLevel * 40f * cur.lamps
        val r = lightLevel * 30f * cur.lamps
        headlights.forEach { runCatching { it.setParameter("emissiveFactor", h * 0.9f, h * 0.95f, h) } }
        taillights.forEach { runCatching { it.setParameter("emissiveFactor", r, r * 0.04f, r * 0.03f) } }
    }

    // ---------------- Iluminación de estudio procedural ----------------

    /**
     * Entorno tipo estudio generado en código (sin archivos): cielo gris azulado, franja
     * brillante en el horizonte (el reflejo largo sobre la pintura) y dos softboxes.
     */
    private fun buildStudioLight(): IndirectLight {
        val size = 64
        val levels = 7
        val faceBytes = size * size * 3 * 4
        val buffer = ByteBuffer.allocateDirect(faceBytes * 6).order(ByteOrder.nativeOrder())
        val fb = buffer.asFloatBuffer()
        for (face in 0 until 6) {
            for (y in 0 until size) for (x in 0 until size) {
                val u = 2f * (x + 0.5f) / size - 1f
                val v = 2f * (y + 0.5f) / size - 1f
                val d = when (face) {
                    0 -> floatArrayOf(1f, -v, -u)
                    1 -> floatArrayOf(-1f, -v, u)
                    2 -> floatArrayOf(u, 1f, v)
                    3 -> floatArrayOf(u, -1f, -v)
                    4 -> floatArrayOf(u, -v, 1f)
                    else -> floatArrayOf(-u, -v, -1f)
                }
                val c = studio(d)
                fb.put(c[0]); fb.put(c[1]); fb.put(c[2])
            }
        }
        val builder = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(0.55f, 0.58f, 0.62f))
            .intensity(28_000f)

        // No todas las GPU soportan texturas flotantes (p. ej. emuladores GLES 2): sin reflejos antes que cerrarse.
        val format = listOf(Texture.InternalFormat.R11F_G11F_B10F, Texture.InternalFormat.RGB16F, Texture.InternalFormat.RGBA16F)
            .firstOrNull { Texture.isTextureFormatSupported(engine, it) }
        if (format != null) {
            runCatching {
                val texture = Texture.Builder()
                    .width(size).height(size).levels(levels)
                    .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
                    .format(format)
                    .build(engine)
                val pbd = Texture.PixelBufferDescriptor(buffer, Texture.Format.RGB, Texture.Type.FLOAT)
                val offsets = IntArray(6) { it * faceBytes }
                texture.generatePrefilterMipmap(engine, pbd, offsets, Texture.PrefilterOptions())
                builder.reflections(texture)
            }
        }
        return builder.build(engine)
    }

    private fun studio(dir: FloatArray): FloatArray {
        val len = sqrt(dir[0] * dir[0] + dir[1] * dir[1] + dir[2] * dir[2])
        val x = dir[0] / len; val y = dir[1] / len; val z = dir[2] / len
        var r: Float; var g: Float; var b: Float
        if (y >= 0f) {
            r = lerp(0.55f, 0.22f, y); g = lerp(0.58f, 0.25f, y); b = lerp(0.62f, 0.30f, y)
        } else {
            r = 0.035f; g = 0.037f; b = 0.04f
        }
        val band = 1.4f * exp(-(y / 0.05f) * (y / 0.05f))
        r += band; g += band; b += band
        if (y > 0.88f) { r += 2.2f; g += 2.2f; b += 2.3f }                       // panel cenital
        val key = x * 0.55f + y * 0.45f + z * 0.70f
        if (key > 0.96f) { r += 5f; g += 5f; b += 5f }                          // softbox principal
        val rim = -x * 0.70f + y * 0.30f - z * 0.65f
        if (rim > 0.97f) { r += 2.5f; g += 2.8f; b += 3.2f }                    // contraluz frío
        return floatArrayOf(r, g, b)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun easeOutQuart(t: Float): Float { val v = 1f - t; return 1f - v * v * v * v }
    private fun smoothstep(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    companion object {
        init { Utils.init() }

        /** Modelos disponibles: año -> archivo en assets. */
        val MODELS = linkedMapOf("2021" to "models/hilux_2021.glb", "2026" to "models/hilux_2026.glb")
        const val DEFAULT_MODEL = "models/hilux_2021.glb"

        // Entrada
        private const val INTRO_SECONDS = 3.6f      // duración de la llegada
        // Inicio: 22 m detrás del punto de llegada en la línea de la cámara (orbitHome 7.6, 6.9 en x, z).
        private const val P0X = -16.3f
        private const val P0Z = -14.8f
        // Control de la curva: hace que llegue de frente a la cámara y luego gire a 3/4 (tangente final +X).
        private const val P1X = -6.0f
        private const val P1Z = 0f
        private const val BRAKE_DIP = 1.6f          // grados que se hunde la nariz al frenar
        private const val WHEEL_DIAMETER = 0.77f    // 265/65R17 ≈ 0.77 m
    }
}
