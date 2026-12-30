package pe.hilux.hmi.scene

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.Matrix
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.TextureView
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Renderer
import com.google.android.filament.Texture
import com.google.android.filament.View
import com.google.android.filament.android.UiHelper
import com.google.android.filament.utils.Manipulator
import com.google.android.filament.utils.ModelViewer
import com.google.android.filament.utils.Utils
import pe.hilux.hmi.GraphicsQuality
import pe.hilux.hmi.Quality
import pe.hilux.hmi.Sfx
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.WeatherKind
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Escena 3D de la Hilux con Filament, sobre un fondo fotográfico (PhotoBackdrop) que se dibuja detrás.
 * Modelos en assets/models (ver tools/blender/convert_model.py y CREDITS.md). Convenciones: metros, frente +X, arriba +Y,
 * ruedas wheel_FL/FR/RL/RR con el origen en el eje, materiales "Headlight" y "Taillight" emisivos.
 * La luz ambiente y el sol salen del mismo panorama que el fondo (Scenery), así la pintura refleja el paisaje.
 */
class HiluxScene(
    context: Context,
    private val textureView: TextureView,
    private val modelAsset: String = DEFAULT_MODEL,
    private val quality: Quality = Quality.ALTA,
) : Choreographer.FrameCallback {

    private val appContext = context.applicationContext

    // ---- Entradas que la interfaz actualiza ----
    @Volatile var speedKmh = 0f
    @Volatile var pitchDeg = 0f
    @Volatile var rollDeg = 0f
    @Volatile var lightsOn = true
    @Volatile var ambience = Ambience()
    /** Escenario fotográfico (nombre en assets/scenery); se carga en el siguiente cuadro. */
    @Volatile var scenery: String? = null

    /** false si la GPU no soporta GLES 3: la escena queda vacía (no se renderiza). */
    var supported = true
        private set

    /** Se llama (en el hilo principal) cuando empieza la animación de entrada: ahí suena la intro. */
    var onIntroStart: (() -> Unit)? = null
    /** Efecto de sonido de un movimiento (en el hilo principal): acelerón, saludo, faros. */
    var onSound: ((Sfx) -> Unit)? = null

    /**
     * Modo Cine (Hilux 2026): las animaciones se ven pre-renderizadas en video y la pose quieta como foto; el 3D
     * en vivo solo se dibuja al girarla con el dedo, al inclinarse, al andar o si falta un video. null: siempre 3D.
     */
    var cine: CinePlayer? = null
    /** Toques que recibe una vista encima (la del cine, del mismo tamaño): se pasan al 3D para girarla. */
    fun dispatchTouch(e: MotionEvent): Boolean = textureView.dispatchTouchEvent(e)

    /** Cuánto tapa el cine al 3D (0..1): la interfaz oculta sus sombras dibujadas (el video trae las suyas). */
    val cineCoverage get() = cine?.coverage ?: 0f

    /** Sube cada vez que se dibuja un cuadro nuevo: la interfaz redibuja brillos y sombras solo entonces. */
    @Volatile var frameVersion = 0
        private set

    /**
     * Posición en pantalla (px de la vista) de las luces, para dibujar brillos y haces encima/debajo del 3D.
     * [0..11]: faro izq, faro der, stop izq, stop der → (x, y, visibilidad 0..1) del centro.
     * [12..19]: haz de cada faro sobre el piso → (x, y) del borde izquierdo y derecho a lo lejos.
     * [20..35]: forma de cada luz (mismo orden) → (x, y) de un extremo y del otro: el brillo sigue al faro real.
     */
    val lampScreen = FloatArray(36)
    /** Contacto de cada rueda con el piso en pantalla (FL, FR, RL, RR → x, y), para el humo al frenar. */
    val wheelScreen = FloatArray(8)
    /** Humo de las llantas (0..1): el derrape al frenar en la llegada. */
    var smokeLevel = 0f
        private set
    /** Intensidad de faros (0 apagados, ~0.3 diurnas, 1 encendidos; más en el destello del saludo). */
    var headLevel = 0f
        private set
    /** Intensidad de los haces sobre el piso (solo de noche). */
    var beamLevel = 0f
        private set

    /** Sombra de contacto: huella de la camioneta en el piso (4 puntos x, y en px). */
    val footprint = FloatArray(8)
    /** Sombra del sol: polígono convexo en px (x, y) con [sunShadowCount] puntos, y su fuerza (0 nublado/noche). */
    val sunShadow = FloatArray(16)
    var sunShadowCount = 0
        private set
    var sunShadowStrength = 0f
        private set
    /** true cuando ya hay al menos un cuadro con las sombras calculadas. */
    var shadowsReady = false
        private set

    /** Orientación de la cámara respecto de la vista inicial (rad): giro a la derecha + y cabeceo hacia abajo +. */
    @Volatile var cameraYaw = 0f
        private set
    @Volatile var cameraPitch = HOME_PITCH
        private set

    /** Movimientos: la camioneta gira sobre sí misma como en una tornamesa de showroom, y saludo de luces. */
    enum class Trick(val seconds: Float) { SHOWCASE(18f), SALUTE(2.6f), DONUT(4.2f), HOP(2.4f) }

    /** Lanza un movimiento (giro de showroom si [kind] es null). Se ignora durante la entrada o si ya hay uno en curso. */
    fun playTrick(kind: Trick? = null) {
        // doble toque: vuelta → trompo → saltito → vuelta…
        requestedTrick = kind ?: when (lastDoubleTap) {
            Trick.SHOWCASE -> Trick.DONUT
            Trick.DONUT -> Trick.HOP
            else -> Trick.SHOWCASE
        }.also { lastDoubleTap = it }
    }
    @Volatile private var requestedTrick: Trick? = null

    /** Relámpago: destello de luz que se apaga en ~0.3 s. */
    fun lightning() { flash = 1f }
    @Volatile private var flash = 0f

    private val engine = Engine.create()
    private val uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply { isOpaque = false }
    private val manipulator = Manipulator.Builder()
        .targetPosition(TARGET[0], TARGET[1], TARGET[2])
        .orbitHomePosition(EYE[0], EYE[1], EYE[2])   // 3/4 delantero derecho, a la altura de una persona (~1.8 m)
        .zoomSpeed(0.05f)
        .orbitSpeed(ORBIT_SPEED, ORBIT_SPEED)
        .viewport(max(1, textureView.width), max(1, textureView.height))
        .build(Manipulator.Mode.ORBIT)
    private val viewer = ModelViewer(textureView, engine, uiHelper, manipulator)
    private val choreographer = Choreographer.getInstance()

    private var center = floatArrayOf(0f, 0f, 0f)
    private var half = floatArrayOf(2.6f, 0.9f, 1f)
    private var groundY = 0f
    private val wheels = mutableListOf<Pair<Int, FloatArray>>()   // instancia de transform + matriz base
    private val lamps = LAMPS[modelAsset] ?: LAMPS.getValue(DEFAULT_MODEL)
    private val headlights = mutableListOf<MaterialInstance>()
    private val taillights = mutableListOf<MaterialInstance>()
    private val paint = mutableListOf<MaterialInstance>()
    private lateinit var indirect: IndirectLight
    private var reflections: Texture? = null
    private var loadedScenery: String? = null
    /** Escala de la luz ambiente del escenario (iguala el brillo medio al del estudio con que se ajustó todo). */
    private var iblScale = 1f
    private val sunDir = floatArrayOf(0.35f, 0.8f, 0.45f).also { normalize(it) }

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
        viewer.cameraFocalLength = FOCAL_MM
        viewer.view.blendMode = View.BlendMode.TRANSLUCENT
        tuneForRadio()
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

    /**
     * Arrastrar gira la camioneta sobre sí misma (la cámara y el paisaje quedan quietos: girar los dos a la vez
     * se veía mal). Al soltar sigue girando un poco por inercia. Doble toque: giro completo de showroom.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun enableTouchOrbit() {
        val taps = GestureDetector(textureView.context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean { playTrick(); return true }
        })
        var lastX = 0f
        var lastT = 0L
        textureView.setOnTouchListener { _, e ->
            taps.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { endShowcase(); dragging = true; yawVel = 0f; lastX = e.x; lastT = e.eventTime }
                MotionEvent.ACTION_MOVE -> {
                    val d = (e.x - lastX) * DRAG_DEG_PER_PX
                    carYaw += d
                    val dt = ((e.eventTime - lastT) / 1000f).coerceAtLeast(0.008f)
                    yawVel = yawVel * 0.6f + (d / dt) * 0.4f
                    lastX = e.x; lastT = e.eventTime
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    if (e.eventTime - lastT > 80) yawVel = 0f            // se detuvo antes de soltar
                }
            }
            true
        }
    }

    /** Giro propio de la camioneta (grados) y su velocidad por inercia. */
    @Volatile private var carYaw = 0f
    @Volatile private var yawVel = 0f
    @Volatile private var dragging = false

    private var running = false

    fun start(resetIntro: Boolean) {
        if (!supported) return
        if (resetIntro) startNanos = 0L
        if (running) return
        running = true
        lastNanos = 0L
        lastSig.fill(Float.NaN)                // al volver, dibuja aunque nada se haya movido
        cine?.resume()
        choreographer.postFrameCallback(this)
    }

    fun stop() {
        running = false
        choreographer.removeFrameCallback(this)
        cine?.pause()
        endShowcase()
        yawVel = 0f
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
        // Máximo 30 cuadros por segundo: el Mali-G31 los sostiene parejos (mejor que 60 a saltos) y gasta la mitad.
        if (lastNanos != 0L && startNanos != 0L && frameTimeNanos - lastNanos < minFrameNanos) return
        if (startNanos == 0L) {
            startNanos = frameTimeNanos
            endShowcase()
            trick = null; requestedTrick = null
            nextTrickAt = INTRO_SECONDS + 40f       // la primera vuelta llega pronto, luego cada pocos minutos
            lastLightsOn = lightsOn                 // al arrancar de noche no suena el relé (suena la intro)
            introSoundPending = true; smokeLevel = 0f
            cineOffset = 0f; cineHold = 0f; cineIntroOff = false; cineIntroClip = null
        }
        if (lastNanos == 0L) lastNanos = frameTimeNanos
        val dt = ((frameTimeNanos - lastNanos) / 1e9f).coerceIn(0f, 0.1f)
        val t = cineFrame((frameTimeNanos - startNanos) / 1e9f, dt)
        // el sonido de la entrada (motor, derrape y frenada en una sola pista) arranca cuando la camioneta se mueve:
        // en modo cine eso es cuando empieza el video, no antes
        if (introSoundPending && t > 0f) { introSoundPending = false; onIntroStart?.invoke() }
        lastNanos = frameTimeNanos

        // Modo cine: la camioneta se ilumina siempre con la luz de los videos (cielo neutro y el mismo sol), sea cual sea
        // el paisaje de fondo; así al girarla en 3D se ve igual que el video (y no se tiñe de verde en la selva).
        val light = if (cine?.available == true) CINE_LIGHT else scenery
        if (light != loadedScenery) applyScenery(light)
        updateRoot(t, dt)
        updateWheels(dt)
        updateAmbience(dt)
        updateLights(dt)
        if (t > INTRO_SECONDS && lightsOn != lastLightsOn) {
            if (lightsOn) onSound?.invoke(Sfx.LIGHTS)
            lastLightsOn = lightsOn
        }
        // Cine: si el video o la foto tapan todo, el 3D no se dibuja (la vista 3D queda oculta debajo).
        val cover = cine?.let { it.tick(dt); it.coverage } ?: 0f
        if (cover != lastCover) {
            textureView.alpha = 1f - cover
            if (cover < 1f && renderSkipped) { lastSig.fill(Float.NaN); renderSkipped = false }   // vuelve el 3D: cuadro fresco
            lastCover = cover
        }
        val skip3d = cover >= 0.999f
        // Sin cambios (estacionado, sin tocar, clima estable) no se dibuja: la vista conserva el último cuadro.
        if (changedSinceLastFrame()) idleFrames = 0 else idleFrames++
        if (idleFrames < SETTLE_FRAMES) {
            if (skip3d && frameVersion > 0) renderSkipped = true else viewer.render(frameTimeNanos)
            updateScreenData()
            frameVersion++
        }
    }

    // ---------------- Rendimiento (radio RK3326 / Mali-G31, 2 GB) ----------------

    private var lastLightsOn = false
    private var idleFrames = 0
    private val sig = FloatArray(40)
    private val lastSig = FloatArray(40) { Float.NaN }
    private val eye = FloatArray(3)
    private val look = FloatArray(3)
    private val up = FloatArray(3)

    /**
     * Ajustes para una GPU de gama baja. ModelViewer viene configurado para celulares potentes (bloom, SSAO, FXAA y MSAA
     * a la vez). Bloom sobra (el brillo de los faros se dibuja en la interfaz), el SSAO casi no se nota sin piso 3D y el
     * FXAA es otra pasada completa: queda solo MSAA 4x, casi gratis en GPUs por mosaicos como Mali.
     */
    private val minFrameNanos = if (quality == Quality.BAJA) 40_000_000L else MIN_FRAME_NANOS   // BAJA: 20 fps

    private fun tuneForRadio() {
        val v = viewer.view
        v.antiAliasing = View.AntiAliasing.NONE
        v.multiSampleAntiAliasingOptions = v.multiSampleAntiAliasingOptions.apply {
            enabled = true; sampleCount = if (quality == Quality.BAJA) 2 else 4
        }
        v.bloomOptions = v.bloomOptions.apply { enabled = false }
        v.ambientOcclusionOptions = v.ambientOcclusionOptions.apply { enabled = false }
        v.renderQuality = v.renderQuality.apply { hdrColorBuffer = View.QualityLevel.LOW }
        // Resolución interna: ALTA dinámica (baja hasta 70 % si un cuadro tarda); MEDIA 75 % y BAJA 60 % fijas.
        val (minS, maxS) = when (quality) {
            Quality.ALTA -> 0.7f to 1f
            Quality.MEDIA -> 0.75f to 0.75f
            else -> 0.6f to 0.6f
        }
        v.dynamicResolutionOptions = v.dynamicResolutionOptions.apply {
            enabled = true; minScale = minS; maxScale = maxS; quality = View.QualityLevel.LOW
        }
        v.setShadowingEnabled(quality == Quality.ALTA)     // la sombra en el piso la dibuja la interfaz igual
        viewer.renderer.setFrameRateOptions(Renderer.FrameRateOptions().apply {
            interval = if (quality == Quality.BAJA) 3f else 2f
        })
    }

    /** true si algo de lo que se ve cambió desde el cuadro anterior (modelo, ruedas, cámara, luces, clima, tamaño). */
    private fun changedSinceLastFrame(): Boolean {
        var n = 0
        for (v in root) sig[n++] = v
        sig[n++] = ((wheelAngle + introRollDeg) % 360f) / 360f
        sig[n++] = cur.sun / 110_000f; sig[n++] = cur.ibl / 30_000f; sig[n++] = cur.roughness; sig[n++] = cur.lamps
        for (c in cur.sunColor) sig[n++] = c
        sig[n++] = headLevel; sig[n++] = beamLevel; sig[n++] = flash; sig[n++] = iblScale; sig[n++] = smokeLevel
        manipulator.getLookAt(eye, look, up)
        for (i in 0..2) { sig[n++] = eye[i]; sig[n++] = look[i] }
        sig[n++] = textureView.width.toFloat(); sig[n++] = textureView.height.toFloat()
        sig[n++] = if (uiHelper.isReadyToRender) 1f else 0f
        sig[n++] = viewer.progress                                   // texturas que aún se cargan
        sig[n++] = (loadedScenery?.hashCode() ?: 0).toFloat()
        var changed = false
        for (i in 0 until n) {
            val a = sig[i]; val b = lastSig[i]
            if (b.isNaN() || abs(a - b) > 1e-4f * max(1f, abs(a))) { changed = true; break }
        }
        if (changed) sig.copyInto(lastSig, 0, 0, n)
        return changed
    }

    // ---------------- Modelo ----------------

    private fun loadModel(context: Context) {
        // ALTA usa el modelo completo si ya se descargó; si no (o en las otras calidades), el liviano que trae la app
        val bytes = GraphicsQuality.fullModelFile(context, modelAsset)?.takeIf { quality == Quality.ALTA }
            ?.let { f -> runCatching { f.readBytes() }.getOrNull() }
            ?: context.assets.open(GraphicsQuality.liteModel(modelAsset)).use { it.readBytes() }
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
        viewer.loadModelGlb(buffer)
        val asset = viewer.asset ?: return

        val box = asset.boundingBox
        center = box.center.copyOf()
        half = box.halfExtent.copyOf()
        groundY = -box.halfExtent[1]  // tras centrar, el suelo queda en -halfExtentY

        val tm = engine.transformManager
        for (name in listOf("wheel_FL", "wheel_FR", "wheel_RL", "wheel_RR")) {
            val entity = asset.getFirstEntityByName(name)
            if (entity == 0) continue
            val inst = tm.getInstance(entity)
            val m = tm.getTransform(inst, FloatArray(16))
            wheels += inst to m
        }

        val rm = engine.renderableManager
        for (entity in asset.renderableEntities) {
            val ri = rm.getInstance(entity)
            for (p in 0 until rm.getPrimitiveCount(ri)) {
                val mi = rm.getMaterialInstanceAt(ri, p)
                when (mi.name) {
                    "Headlight" -> headlights += mi
                    "Taillight" -> {
                        taillights += mi
                        // Mica de la Hilux apagada: rojo rubí oscuro (sRGB #8F0B0B → lineal 0.275, 0.0034, 0.0034)
                        runCatching { mi.setParameter("baseColorFactor", 0.275f, 0.0034f, 0.0034f, 1f) }
                        runCatching { mi.setParameter("metallicFactor", 0f) }
                        runCatching { mi.setParameter("roughnessFactor", 0.35f) }
                    }
                    "Paint" -> paint += mi
                }
            }
        }
    }

    // ---------------- Escenario fotográfico ----------------

    /** Cambia la luz ambiente (reflejos del paisaje) y la dirección del sol al escenario pedido. */
    private fun applyScenery(name: String?) {
        loadedScenery = name
        val info = name?.let { Scenery.load(appContext, it) } ?: return
        val light = runCatching { buildSceneryLight(info) }.getOrNull() ?: return
        val old = indirect
        val oldTex = reflections
        indirect = light.first
        reflections = light.second
        viewer.scene.indirectLight = indirect
        runCatching { engine.destroyIndirectLight(old) }
        oldTex?.let { runCatching { engine.destroyTexture(it) } }
        // brillo difuso medio comparable al del estudio original (irradiancia 0.55 × 28 000)
        val sh0 = 0.2126f * info.sh[0] + 0.7152f * info.sh[1] + 0.0722f * info.sh[2]
        iblScale = (0.55f / sh0.coerceAtLeast(0.05f)).coerceIn(0.2f, 3f)
        (if (name == CINE_LIGHT) CINE_SUN else info.sunDir).copyInto(sunDir); normalize(sunDir)
        if (sunDir[1] < 0.2f) { sunDir[1] = 0.2f; normalize(sunDir) }      // sol muy bajo: sombras interminables
        indirect.intensity = cur.ibl * iblScale
    }

    private fun buildSceneryLight(info: Scenery): Pair<IndirectLight, Texture?> {
        val builder = IndirectLight.Builder().irradiance(3, info.sh).intensity(cur.ibl)
        val format = listOf(Texture.InternalFormat.R11F_G11F_B10F, Texture.InternalFormat.RGB16F, Texture.InternalFormat.RGBA16F)
            .firstOrNull { Texture.isTextureFormatSupported(engine, it) }
        var texture: Texture? = null
        if (format != null) {
            val bytes = appContext.assets.open(info.ibl).use { it.readBytes() }
            val count = bytes.size / 2
            val size = sqrt(count / 18.0).toInt()                       // 6 caras × N × N × RGB
            val halves = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            val buffer = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder())
            val fb = buffer.asFloatBuffer()
            for (i in 0 until count) fb.put(halfToFloat(halves.get(i)))
            texture = Texture.Builder()
                .width(size).height(size).levels(8)
                .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
                .format(format)
                .build(engine)
            val faceBytes = size * size * 3 * 4
            val pbd = Texture.PixelBufferDescriptor(buffer, Texture.Format.RGB, Texture.Type.FLOAT)
            texture.generatePrefilterMipmap(engine, pbd, IntArray(6) { it * faceBytes }, Texture.PrefilterOptions())
            builder.reflections(texture)
        }
        return builder.build(engine) to texture
    }

    private fun halfToFloat(h: Short): Float {
        val bits = h.toInt() and 0xFFFF
        val sign = bits and 0x8000
        val exp = (bits ushr 10) and 0x1F
        val mant = bits and 0x3FF
        val f = when (exp) {
            0 -> if (mant == 0) 0f else mant / 1024f * 6.1035156e-5f     // subnormal
            31 -> 65504f
            else -> java.lang.Float.intBitsToFloat(((exp - 15 + 127) shl 23) or (mant shl 13))
        }
        return if (sign != 0) -f else f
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
        // derrape al frenar: la cola se abre unos grados y vuelve (la nariz gira de más hacia la llegada)
        // entra derrapando (de lado, con humo) y se endereza; vuelve a derrapar al frenar
        val brake = smoothstep(0.5f, 1f, u)
        val entry = 1f - smoothstep(0f, 0.35f, u)
        val drift = DRIFT_DEG * (sin(PI.toFloat() * brake) + 1.4f * entry)
        val yaw = Math.toDegrees(atan2(-tz, tx).toDouble()).toFloat() + drift   // frente +X girado hacia la tangente
        if (t == 0f || u <= 0f) { lastPx = px; lastPz = pz; introRollDeg = 0f }
        introRollDeg += sqrt((px - lastPx) * (px - lastPx) + (pz - lastPz) * (pz - lastPz)) /
            (PI.toFloat() * WHEEL_DIAMETER) * 360f
        lastPx = px; lastPz = pz
        val after = t - INTRO_SECONDS
        val brakeDip = if (after < 0f) -BRAKE_DIP * smoothstep(0.55f, 1f, u)   // nariz abajo al frenar
        else -BRAKE_DIP * exp(-after * 4f) * cos(after * 9f)                 // rebote amortiguado

        // humo de las llantas mientras derrapa; se disipa al detenerse
        val introSmoke = max(brake * (1f - 0.3f * brake), entry * 0.9f)

        updateTrick(t, dt, u >= 1f)
        smokeLevel = if (u < 1f) introSmoke else max(trickSmoke, smokeLevel - dt * 2.5f)
        // giro propio: inercia al soltar el dedo (se frena sola en ~1 s)
        if (!dragging && yawVel != 0f) {
            carYaw += yawVel * dt
            yawVel *= exp(-dt * 3.5f)
            if (abs(yawVel) < 2f) yawVel = 0f
        }

        // modo cine: soltada y quieta unos segundos, vuelve sola a su pose (y a la foto, que no gasta GPU)
        if (cine?.available == true && !dragging && yawVel == 0f && carYaw != 0f) {
            homeIdle += dt
            if (homeIdle > HOME_RETURN_SECONDS) {
                val home = Math.round(carYaw / 360f) * 360f
                carYaw += (home - carYaw) * (1f - exp(-dt * 2.5f))
                if (abs(home - carYaw) < 0.3f) carYaw = 0f
            }
        } else homeIdle = 0f

        val k = 1f - exp(-dt * 6f)  // suavizado
        // inclinación en pasos de 0.5°: el temblor del sensor del celular no obliga a redibujar sin parar
        smoothPitch += (quantize(pitchDeg.coerceIn(-35f, 35f)) - smoothPitch) * k
        smoothRoll += (quantize(rollDeg.coerceIn(-35f, 35f)) - smoothRoll) * k

        Matrix.setIdentityM(root, 0)
        Matrix.translateM(root, 0, px, 0f, pz)                // posición en el camino de entrada
        Matrix.translateM(root, 0, 0f, groundY + tLift, 0f)  // pivote en el suelo (+ salto)
        Matrix.rotateM(root, 0, yaw + carYaw + tYaw, 0f, 1f, 0f)   // rumbo en la curva (0 al llegar) + giro de showroom
        if (tDonut != 0f) {                                  // trompo: gira sobre el eje delantero, la cola barre
            Matrix.translateM(root, 0, frontAxle, 0f, 0f)
            Matrix.rotateM(root, 0, tDonut, 0f, 1f, 0f)
            Matrix.translateM(root, 0, -frontAxle, 0f, 0f)
        }
        Matrix.rotateM(root, 0, smoothPitch + brakeDip + tPitch, 0f, 0f, 1f)   // nariz arriba = +Z
        Matrix.rotateM(root, 0, smoothRoll, 1f, 0f, 0f)      // lado derecho abajo = +X
        Matrix.translateM(root, 0, 0f, -groundY, 0f)
        Matrix.translateM(root, 0, -center[0], -center[1], -center[2])

        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), root)
    }

    // ---------------- Modo cine ----------------

    private var cineOffset = 0f          // segundos que la entrada esperó al video (el tiempo de la escena se corre)
    private var cineHold = 0f            // cuánto lleva esperando que arranque el video pedido
    private var cineIntroOff = false     // esta entrada sigue en 3D (se tocó, cambió la luz o el video falló)
    private var cineIntroClip: String? = null
    private var cineTrickFor: Trick? = null
    private var cineTrickOff = false
    private var cineTrickClip: String? = null
    private var lastCover = 0f
    private var renderSkipped = false
    private var homeIdle = 0f

    /** El 3D en vivo hace falta: se la gira, se inclina, anda (ruedas) o no está en su pose de siempre. */
    private fun cineLive(): Boolean {
        val y = ((carYaw % 360f) + 360f) % 360f
        return dragging || yawVel != 0f || min(y, 360f - y) > 0.3f || abs(smoothPitch) > 1.5f ||
            abs(smoothRoll) > 1.5f || speedKmh >= 1f
    }

    /** Elige qué muestra el cine y devuelve el tiempo de la escena (la entrada espera al video y lo sigue). */
    private fun cineFrame(rawT: Float, dt: Float): Float {
        val c = cine?.takeIf { it.available } ?: return rawT
        var t = rawT - cineOffset
        val variant = if (lightsOn) "night" else "day"
        val live = cineLive()
        val tr = trick
        if (tr != cineTrickFor) { cineTrickFor = tr; cineTrickOff = false; cineHold = 0f; cineTrickClip = null }
        val intro = t < INTRO_SECONDS + INTRO_TAIL
        val shot: CinePlayer.Shot? = when {
            intro -> {
                val clip = "intro_$variant"
                if (live || cineIntroOff || !c.has(clip) || c.failedClip == clip || (cineIntroClip ?: clip) != clip) {
                    cineIntroOff = true; null
                } else { cineIntroClip = clip; CinePlayer.Shot.Video(clip, restBehind = false) }
            }
            tr != null -> {
                val clip = tr.name.lowercase() + "_" + variant
                if (live || cineTrickOff || !c.has(clip) || c.failedClip == clip || (cineTrickClip ?: clip) != clip ||
                    (tr == Trick.SHOWCASE && !showcaseGrab)) {
                    cineTrickOff = true; cineTrickClip = null; null
                } else { cineTrickClip = clip; CinePlayer.Shot.Video(clip, restBehind = true) }
            }
            live -> null
            else -> CinePlayer.Shot.Rest
        }
        c.night = lightsOn
        c.show(shot)
        if (intro && shot != null) {
            val pos = c.position(cineIntroClip!!)
            when {
                pos != null -> { cineHold = 0f; if (abs(t - pos) > 0.05f) { cineOffset = rawT - pos; t = pos } }
                cineHold < CINE_WAIT -> { cineHold += dt; cineOffset = rawT; t = 0f }       // espera al video, quieta
                else -> { cineIntroOff = true; c.show(null) }
            }
        }
        return t
    }

    /** Segundo del movimiento según su video (o 0 mientras arranca); null si va en 3D. */
    private fun cineTrickTime(dt: Float): Float? {
        val c = cine ?: return null
        val clip = cineTrickClip ?: return null
        c.position(clip)?.let { cineHold = 0f; return it }
        if (cineHold < CINE_WAIT) { cineHold += dt; return 0f }
        cineTrickOff = true; cineTrickClip = null
        return null
    }

    // ---------------- Movimientos ----------------

    private var trick: Trick? = null
    private var trickT = 0f
    private var nextTrickAt = Float.MAX_VALUE
    private var tPitch = 0f
    private var tYaw = 0f
    private var tDonut = 0f
    private var tLift = 0f
    private var trickSmoke = 0f
    private var introSoundPending = false
    private var lastDoubleTap: Trick = Trick.DONUT
    /** Eje delantero respecto del centro de la camioneta (m, glTF x), pivote del trompo. */
    private val frontAxle by lazy {
        val f = wheels.take(2).map { it.second[12] }
        if (f.isEmpty()) 1.5f else f.average().toFloat() - center[0]
    }
    private var lampBoost = 0f
    private var showcaseGrab = false

    private fun updateTrick(t: Float, dt: Float, introDone: Boolean) {
        tPitch = 0f; lampBoost = 0f; tYaw = 0f; tDonut = 0f; trickSmoke = 0f; tLift = 0f
        if (!introDone) return
        if (trick == null) {
            val req = requestedTrick
            val auto = t > nextTrickAt && speedKmh < 5f        // solo estacionado
            if (req != null || auto) {
                // de noche, a veces saluda con las luces; si no, la cámara da una vuelta lenta
                // automático: de noche a veces saluda; si no, giro de showroom y a veces un trompo con humo.
                // Doble toque: alterna giro y trompo.
                trick = req ?: when {
                    lightsOn && Random.nextFloat() < 0.35f -> Trick.SALUTE
                    Random.nextFloat() < 0.3f -> Trick.DONUT
                    Random.nextFloat() < 0.25f -> Trick.HOP
                    else -> Trick.SHOWCASE
                }
                requestedTrick = null; trickT = 0f; showcaseGrab = trick == Trick.SHOWCASE
                when (trick) {
                    Trick.SALUTE -> onSound?.invoke(Sfx.SALUTE)
                    Trick.DONUT -> { onSound?.invoke(Sfx.REV); onSound?.invoke(Sfx.SKID_LONG) }
                    Trick.HOP -> onSound?.invoke(Sfx.REV)
                    else -> onSound?.invoke(Sfx.REV)
                }
            } else return
        }
        val tr = trick ?: return
        trickT += dt
        cineTrickTime(dt)?.let { trickT = it }                 // modo cine: el video manda el tiempo
        val p = (trickT / tr.seconds).coerceIn(0f, 1f)
        val pi = PI.toFloat()
        when (tr) {
            Trick.SHOWCASE -> {                                // la camioneta da una vuelta completa sobre sí misma
                if (showcaseGrab) tYaw = 360f * easeInOutSine(p)
                else trickT = tr.seconds                        // el usuario la interrumpió con el dedo
            }
            Trick.DONUT -> {                                   // trompo: una vuelta rápida con humo de las ruedas traseras
                tDonut = 360f * easeInOutSine(p)
                trickSmoke = sin(pi * p).coerceAtLeast(0f)
                tPitch = 0.8f * sin(pi * p)                      // la cola se asienta al acelerar
            }
            Trick.HOP -> {                                     // saltito: despega, cae y rebota en la suspensión
                val air = 0.42f
                if (p < air) {
                    val q = p / air
                    tLift = 0.38f * sin(pi * q)
                    tPitch = 3f * sin(pi * q) - 2f * q
                } else {
                    val a = (p - air) * tr.seconds
                    tLift = -0.06f * exp(-a * 6f) * cos(a * 16f)
                    tPitch = -2.5f * exp(-a * 5f) * cos(a * 11f)
                }
            }
            Trick.SALUTE -> {                                  // dos cambios de luces y un cabeceo leve
                val f = (p * 4f).toInt()
                lampBoost = if (p < 0.62f && f % 2 == 0) 1.5f else 0f
                tPitch = -1.2f * sin(2f * pi * 2f * p) * sin(pi * p)
            }
        }
        if (p >= 1f || trickT >= tr.seconds) {
            showcaseGrab = false; tYaw = 0f                    // 360° = la misma pose: sin salto
            trick = null
            nextTrickAt = t + 120f + Random.nextFloat() * 120f
        }
    }

    /** El dedo interrumpe el giro de showroom: la camioneta queda donde iba. */
    private fun endShowcase() {
        if (showcaseGrab) {
            carYaw = (carYaw + tYaw) % 360f
            tYaw = 0f
            showcaseGrab = false
        }
    }

    private fun easeInOutSine(x: Float) = (1f - cos(PI.toFloat() * x)) / 2f
    private fun quantize(deg: Float) = Math.round(deg * 2f) / 2f

    // ---------------- Datos en pantalla: luces, sombras, cámara ----------------

    private val viewM = DoubleArray(16)
    private val projM = DoubleArray(16)
    private val camPos = FloatArray(3)
    private val vin = FloatArray(4)
    private val vout = FloatArray(4)
    private val tmp2 = FloatArray(2)

    /** Proyecta un punto del modelo (coordenadas glTF) a px de la vista; devuelve false si queda detrás de la cámara. */
    private fun project(x: Float, y: Float, z: Float, out: FloatArray, o: Int): Boolean {
        vin[0] = x; vin[1] = y; vin[2] = z; vin[3] = 1f
        Matrix.multiplyMV(vout, 0, root, 0, vin, 0)
        return projectWorld(vout[0], vout[1], vout[2], out, o)
    }

    /** Proyecta un punto del mundo a px de la vista. */
    private fun projectWorld(wxf: Float, wyf: Float, wzf: Float, out: FloatArray, o: Int): Boolean {
        val wx = wxf.toDouble(); val wy = wyf.toDouble(); val wz = wzf.toDouble()
        val ex = viewM[0] * wx + viewM[4] * wy + viewM[8] * wz + viewM[12]
        val ey = viewM[1] * wx + viewM[5] * wy + viewM[9] * wz + viewM[13]
        val ez = viewM[2] * wx + viewM[6] * wy + viewM[10] * wz + viewM[14]
        val cx = projM[0] * ex + projM[4] * ey + projM[8] * ez + projM[12]
        val cy = projM[1] * ex + projM[5] * ey + projM[9] * ez + projM[13]
        val cw = projM[3] * ex + projM[7] * ey + projM[11] * ez + projM[15]
        if (cw <= 1e-4) return false
        out[o] = ((cx / cw * 0.5 + 0.5) * textureView.width).toFloat()
        out[o + 1] = ((1.0 - (cy / cw * 0.5 + 0.5)) * textureView.height).toFloat()
        return true
    }

    /** Qué tanto mira la luz (normal ±X del modelo) hacia la cámara: 0 de espaldas, 1 de frente. */
    private fun facing(x: Float, y: Float, z: Float, nx: Float): Float {
        vin[0] = x; vin[1] = y; vin[2] = z; vin[3] = 1f
        Matrix.multiplyMV(vout, 0, root, 0, vin, 0)
        val px = vout[0]; val py = vout[1]; val pz = vout[2]
        vin[0] = nx; vin[1] = 0f; vin[2] = 0f; vin[3] = 0f
        Matrix.multiplyMV(vout, 0, root, 0, vin, 0)
        val dx = camPos[0] - px; val dy = camPos[1] - py; val dz = camPos[2] - pz
        val len = sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(1e-3f)
        val d = (vout[0] * dx + vout[1] * dy + vout[2] * dz) / len
        return smoothstep(0.05f, 0.45f, d)
    }

    private fun updateScreenData() {
        val cam = viewer.camera
        cam.getViewMatrix(viewM)
        cam.getProjectionMatrix(projM)
        cam.getPosition(camPos)

        // orientación de la cámara para encajar el fondo
        val fx = TARGET[0] - camPos[0]; val fy = TARGET[1] - camPos[1]; val fz = TARGET[2] - camPos[2]
        val hor = sqrt(fx * fx + fz * fz).coerceAtLeast(1e-4f)
        cameraYaw = atan2(fx * HOME_RIGHT[0] + fz * HOME_RIGHT[2], fx * HOME_FWD[0] + fz * HOME_FWD[2])
        cameraPitch = atan2(-fy, hor)

        // luces: l = faro (extremo interior xyz, exterior xyz), stop (extremo A xyz, B xyz), en glTF con |z|
        val l = lamps
        val out = lampScreen
        for ((i, side) in listOf(-1f, 1f).withIndex()) {
            val hx = (l[0] + l[3]) / 2; val hy = (l[1] + l[4]) / 2; val hz = (l[2] + l[5]) / 2 * side
            out[i * 3 + 2] = if (project(hx, hy, hz, out, i * 3)) facing(hx, hy, hz, 1f) else 0f
            project(l[0], l[1], l[2] * side, out, 20 + i * 4)
            project(l[3], l[4], l[5] * side, out, 20 + i * 4 + 2)
            val tx = (l[6] + l[9]) / 2; val ty = (l[7] + l[10]) / 2; val tz = (l[8] + l[11]) / 2 * side
            out[6 + i * 3 + 2] = if (project(tx, ty, tz, out, 6 + i * 3)) facing(tx, ty, tz, -1f) else 0f
            project(l[6], l[7], l[8] * side, out, 28 + i * 4)
            project(l[9], l[10], l[11] * side, out, 28 + i * 4 + 2)
            // haz: 7 m adelante, abriéndose hacia afuera, sobre el piso (y = 0 del modelo)
            project(hx + 7f, 0f, hz * 2.2f - 1.3f, out, 12 + i * 4)
            project(hx + 7f, 0f, hz * 2.2f + 1.3f, out, 12 + i * 4 + 2)
        }
        // ruedas: punto de contacto con el piso
        val bottom = center[1] - half[1]
        for ((k, w) in wheels.withIndex()) {
            if (k >= 4) break
            project(w.second[12], bottom, w.second[14], wheelScreen, k * 2)
        }
        updateShadows()
    }

    private val hullIn = FloatArray(16)
    private val corner = FloatArray(4)

    /** Huella (sombra de contacto) y sombra del sol proyectada en el piso, como polígonos en pantalla. */
    private fun updateShadows() {
        val bottom = center[1] - half[1]
        val hx = half[0] * 0.94f; val hz = half[2] * 0.86f      // sin espejos ni el borde de la caja
        var ok = true
        var k = 0
        for (sx in floatArrayOf(-1f, 1f)) for (sz in floatArrayOf(-1f, 1f)) {
            val zz = if (sx > 0) sz else -sz                      // orden en anillo: (-,+) (-,-) (+,-) (+,+)
            ok = ok && project(center[0] + sx * hx, bottom, center[2] + zz * hz, footprint, k * 2)
            k++
        }
        // sombra del sol: esquinas de la carrocería (desde ~30 cm del piso) llevadas al piso en la dirección del sol
        var n = 0
        val sy = sunDir[1].coerceAtLeast(0.15f)
        for (cx in floatArrayOf(-1f, 1f)) for (cy in floatArrayOf(0.32f, 1.85f)) for (cz in floatArrayOf(-1f, 1f)) {
            corner[0] = center[0] + cx * hx; corner[1] = bottom + cy * half[1]; corner[2] = center[2] + cz * hz; corner[3] = 1f
            Matrix.multiplyMV(vout, 0, root, 0, corner, 0)
            val drop = (vout[1] - groundY) / sy
            if (projectWorld(vout[0] - sunDir[0] * drop, groundY, vout[2] - sunDir[2] * drop, tmp2, 0)) {
                hullIn[n * 2] = tmp2[0]; hullIn[n * 2 + 1] = tmp2[1]; n++
            }
        }
        sunShadowCount = convexHull(hullIn, n, sunShadow)
        val sunny = (cur.sun / 110_000f).coerceIn(0f, 1f)
        sunShadowStrength = if (lightsOn) 0f else sunny
        shadowsReady = ok
    }

    /** Envolvente convexa (cadena monótona) de [n] puntos; devuelve cuántos quedaron en [out]. */
    private fun convexHull(p: FloatArray, n: Int, out: FloatArray): Int {
        if (n < 3) return 0
        val idx = (0 until n).sortedWith(compareBy({ p[it * 2] }, { p[it * 2 + 1] }))
        val h = IntArray(2 * n)
        var m = 0
        fun cross(o: Int, a: Int, b: Int) =
            (p[a * 2] - p[o * 2]) * (p[b * 2 + 1] - p[o * 2 + 1]) - (p[a * 2 + 1] - p[o * 2 + 1]) * (p[b * 2] - p[o * 2])
        for (i in idx) { while (m >= 2 && cross(h[m - 2], h[m - 1], i) <= 0f) m--; h[m++] = i }
        val lower = m + 1
        for (j in idx.indices.reversed().drop(1)) {
            val i = idx[j]
            while (m >= lower && cross(h[m - 2], h[m - 1], i) <= 0f) m--; h[m++] = i
        }
        val count = min(m - 1, out.size / 2)
        for (i in 0 until count) { out[i * 2] = p[h[i] * 2]; out[i * 2 + 1] = p[h[i] * 2 + 1] }
        return count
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
        return Lighting(2_500f, floatArrayOf(0.6f, 0.7f, 1f), day.ibl * 0.18f, day.roughness, 3f)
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
            lm.setDirection(li, -sunDir[0], -sunDir[1], -sunDir[2])
        }
        indirect.intensity = cur.ibl * iblScale + flash * 140_000f
        paint.forEach { runCatching { it.setParameter("roughnessFactor", cur.roughness) } }
    }

    private var beam = 0f

    private fun updateLights(dt: Float) {
        // de día quedan como luces diurnas; de noche (lightsOn) se encienden completas
        val target = if (lightsOn) 1f else 0.28f
        lightLevel += (target - lightLevel) * (1f - exp(-dt * 4f))
        beam += ((if (lightsOn) 1f else 0f) - beam) * (1f - exp(-dt * 3f))
        headLevel = lightLevel + lampBoost
        beamLevel = beam + lampBoost * 0.5f
        val h = headLevel * 40f * cur.lamps
        // Rojo de stop: intensidad baja a propósito. Con mucha emisión el mapeo de tonos (ACES) corre el rojo
        // hacia naranja; el brillo "encendido" lo pone el halo rojo que se dibuja encima del 3D.
        val r = 0.9f + 1.6f * lightLevel
        headlights.forEach { runCatching { it.setParameter("emissiveFactor", h * 0.9f, h * 0.95f, h) } }
        // LED de stop: rojo puro (~625 nm ≈ sRGB #FF1400 → lineal 1, 0.007, 0), sin azul (el azul lo vuelve rosado)
        taillights.forEach { runCatching { it.setParameter("emissiveFactor", r, r * 0.007f, 0f) } }
    }

    // ---------------- Iluminación de estudio procedural (hasta que carga el escenario) ----------------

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
                reflections = texture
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

    private fun normalize(v: FloatArray) {
        val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).coerceAtLeast(1e-6f)
        v[0] /= l; v[1] /= l; v[2] /= l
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

        /** Lente de la cámara (mm, sensor de 24 mm de alto): el fondo fotográfico usa el mismo campo de visión. */
        const val FOCAL_MM = 28f
        /** Cámara inicial: ojo y objetivo (el modelo queda centrado en el origen, piso en ≈ -0.92 m). */
        private val EYE = floatArrayOf(7.6f, 0.9f, 6.9f)
        private val TARGET = floatArrayOf(0f, 0.2f, 0f)
        private val HOME_FWD = floatArrayOf(-7.6f, 0f, -6.9f).also {
            val l = sqrt(it[0] * it[0] + it[2] * it[2]); it[0] /= l; it[2] /= l
        }
        private val HOME_RIGHT = floatArrayOf(-HOME_FWD[2], 0f, HOME_FWD[0])
        val HOME_PITCH = atan2(EYE[1] - TARGET[1], sqrt(EYE[0] * EYE[0] + EYE[2] * EYE[2]))
        private const val ORBIT_SPEED = 0.004f     // rad por px de arrastre
        private const val DRAG_DEG_PER_PX = 0.3f   // giro de la camioneta al arrastrar
        private const val DRIFT_DEG = 13f          // cuánto se abre la cola al derrapar en la llegada

        /**
         * Luces de cada modelo en coordenadas glTF (m, |z|): faro (extremo interior x, y, z; exterior x, y, z) y
         * stop (extremo A x, y, z; B x, y, z). Medidas sobre los vértices de los materiales Headlight/Taillight
         * (Blender), apenas por delante del vidrio. El faro de la 2026 es una franja diagonal delgada.
         */
        private val LAMPS = mapOf(
            "models/hilux_2021.glb" to floatArrayOf(
                2.45f, 1.04f, 0.51f, 2.28f, 1.045f, 0.73f,
                -2.60f, 1.15f, 0.78f, -2.60f, 0.88f, 0.80f,
            ),
            "models/hilux_2026.glb" to floatArrayOf(
                2.47f, 1.085f, 0.50f, 2.06f, 1.13f, 0.78f,
                -2.61f, 1.20f, 0.50f, -2.40f, 1.17f, 0.81f,
            ),
        )

        // Entrada
        private const val INTRO_SECONDS = 3.6f      // duración de la llegada
        // Inicio: 22 m detrás del punto de llegada en la línea de la cámara (orbitHome 7.6, 6.9 en x, z).
        private const val P0X = -16.3f
        private const val P0Z = -14.8f
        // Control de la curva: hace que llegue de frente a la cámara y luego gire a 3/4 (tangente final +X).
        private const val P1X = -6.0f
        private const val P1Z = 0f
        private const val BRAKE_DIP = 1.6f          // grados que se hunde la nariz al frenar
        /** Rebote tras detenerse que también trae el video de la entrada (tools/blender/render_cine.py). */
        private const val INTRO_TAIL = 1.2f
        /** Cuánto se espera a que arranque un video antes de seguir en 3D. */
        private const val CINE_WAIT = 0.8f
        /** Luz de los videos del modo cine (tools/blender/make_scenery.py con el HDRI de render_cine.py, yaw0 0.11732). */
        const val CINE_LIGHT = "cine"
        /** Sol de render_cine.py (igual al sol por defecto de la app). */
        val CINE_SUN = floatArrayOf(0.35f, 0.8f, 0.45f)

        /** Modo cine: segundos quieta tras girarla con el dedo antes de volver sola a su pose. */
        private const val HOME_RETURN_SECONDS = 4f
        private const val WHEEL_DIAMETER = 0.77f    // 265/65R17 ≈ 0.77 m

        // Rendimiento
        private const val MIN_FRAME_NANOS = 25_000_000L   // a 60 Hz: uno de cada dos cuadros (30 fps)
        private const val SETTLE_FRAMES = 3               // cuadros extra tras el último cambio (Filament va 1-2 atrasado)
    }
}
