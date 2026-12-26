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
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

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

    /** Se llama (en el hilo principal) cuando empieza la animación de entrada: ahí suena la intro. */
    var onIntroStart: (() -> Unit)? = null

    /**
     * Posición en pantalla (px de la vista) de las luces, para dibujar brillos y haces encima/debajo del 3D.
     * [0..11]: faro izq, faro der, stop izq, stop der → (x, y, visibilidad 0..1).
     * [12..19]: haz de cada faro sobre el piso → (x, y) del borde izquierdo y derecho a lo lejos.
     */
    val lampScreen = FloatArray(20)
    /** Intensidad de faros (0 apagados, ~0.3 diurnas, 1 encendidos; más en el destello del saludo). */
    var headLevel = 0f
        private set
    /** Intensidad de los haces sobre el piso (solo de noche). */
    var beamLevel = 0f
        private set

    /** Piruetas que hace la camioneta de vez en cuando (también con doble toque). */
    enum class Trick(val seconds: Float) { SPIN(4.6f), FLEX(4.2f), HOP(2.4f), SALUTE(2.6f), WHEELIE(3.2f) }

    /** Lanza una pirueta (al azar si [kind] es null). Se ignora durante la entrada o si ya hay una en curso. */
    fun playTrick(kind: Trick? = null) { requestedTrick = kind ?: randomTrick() }
    @Volatile private var requestedTrick: Trick? = null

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
    private val lamps = LAMPS[modelAsset] ?: LAMPS.getValue(DEFAULT_MODEL)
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
    fun enableTouchOrbit() {
        val taps = GestureDetector(textureView.context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean { playTrick(); return true }
        })
        textureView.setOnTouchListener { v, e -> taps.onTouchEvent(e); viewer.onTouch(v, e) }
    }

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
        if (startNanos == 0L) {
            startNanos = frameTimeNanos
            trick = null; requestedTrick = null
            nextTrickAt = INTRO_SECONDS + 25f       // la primera pirueta llega pronto, luego cada 1-2 min
            onIntroStart?.invoke()
        }
        if (lastNanos == 0L) lastNanos = frameTimeNanos
        val dt = ((frameTimeNanos - lastNanos) / 1e9f).coerceIn(0f, 0.1f)
        val t = (frameTimeNanos - startNanos) / 1e9f
        lastNanos = frameTimeNanos

        updateRoot(t, dt)
        updateWheels(dt)
        updateAmbience(dt)
        updateLights(dt)
        viewer.render(frameTimeNanos)
        updateLampScreen()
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
            val m = tm.getTransform(inst, FloatArray(16))
            wheels += inst to m
            if (name.startsWith("wheel_R")) rearAxleX = m[12]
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

        updateTrick(t, dt, u >= 1f)

        val k = 1f - exp(-dt * 6f)  // suavizado
        smoothPitch += (pitchDeg.coerceIn(-35f, 35f) - smoothPitch) * k
        smoothRoll += (rollDeg.coerceIn(-35f, 35f) - smoothRoll) * k

        Matrix.setIdentityM(root, 0)
        Matrix.translateM(root, 0, px, 0f, pz)                // posición en el camino de entrada
        Matrix.translateM(root, 0, 0f, groundY, 0f)          // pivote en el suelo
        Matrix.translateM(root, 0, 0f, tLift, 0f)            // salto
        Matrix.rotateM(root, 0, yaw + tYaw, 0f, 1f, 0f)       // rumbo en la curva (0 al llegar) + giro
        Matrix.rotateM(root, 0, smoothPitch + brakeDip + tPitch, 0f, 0f, 1f)   // nariz arriba = +Z
        Matrix.rotateM(root, 0, smoothRoll + tRoll, 1f, 0f, 0f)       // lado derecho abajo = +X
        if (tWheelie != 0f) {                                 // caballito: pivota en el eje trasero
            Matrix.translateM(root, 0, rearAxleX - center[0], 0f, 0f)
            Matrix.rotateM(root, 0, tWheelie, 0f, 0f, 1f)
            Matrix.translateM(root, 0, -(rearAxleX - center[0]), 0f, 0f)
        }
        Matrix.translateM(root, 0, 0f, -groundY, 0f)
        Matrix.translateM(root, 0, -center[0], -center[1], -center[2])

        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), root)
    }

    // ---------------- Piruetas ----------------

    private var trick: Trick? = null
    private var lastTrick: Trick? = null
    private var trickT = 0f
    private var nextTrickAt = Float.MAX_VALUE
    private var rearAxleX = -1.55f
    private var tYaw = 0f; private var tPitch = 0f; private var tRoll = 0f; private var tLift = 0f; private var tWheelie = 0f
    private var lampBoost = 0f

    private fun randomTrick(): Trick {
        val options = Trick.entries.filter { it != lastTrick }
        return options[Random.nextInt(options.size)]
    }

    private fun updateTrick(t: Float, dt: Float, introDone: Boolean) {
        tYaw = 0f; tPitch = 0f; tRoll = 0f; tLift = 0f; tWheelie = 0f; lampBoost = 0f
        if (!introDone) return
        if (trick == null) {
            val req = requestedTrick
            val auto = t > nextTrickAt && speedKmh < 5f        // solo estacionado
            if (req != null || auto) {
                trick = req ?: randomTrick(); requestedTrick = null; trickT = 0f
            } else return
        }
        val tr = trick ?: return
        trickT += dt
        val p = (trickT / tr.seconds).coerceIn(0f, 1f)
        val pi = PI.toFloat()
        when (tr) {
            Trick.SPIN -> {                                    // vuelta completa en el sitio, inclinándose en el giro
                tYaw = 360f * easeInOutCubic(p)
                tRoll = -3.5f * sin(pi * p)
            }
            Trick.FLEX -> {                                    // cruce de ejes: balanceo todoterreno
                val env = sin(pi * p)
                tRoll = 7f * sin(2f * pi * 1.5f * p) * env
                tPitch = 3f * sin(2f * pi * 1.5f * p + 1.2f) * env
            }
            Trick.HOP -> {                                     // salto y aterrizaje con rebote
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
            Trick.SALUTE -> {                                  // dos cambios de luces y un cabeceo de saludo
                val f = (p * 4f).toInt()
                lampBoost = if (p < 0.62f && f % 2 == 0) 1.5f else 0f
                tPitch = -2.2f * sin(2f * pi * 2f * p) * sin(pi * p)
            }
            Trick.WHEELIE -> {                                 // caballito sobre el eje trasero
                val up = smoothstep(0f, 0.25f, p) * (1f - smoothstep(0.7f, 0.88f, p))
                val wobble = 1.2f * sin(trickT * 7f) * smoothstep(0.2f, 0.3f, p) * (1f - smoothstep(0.6f, 0.7f, p))
                val land = if (p > 0.88f) -1.5f * exp(-(p - 0.88f) * tr.seconds * 6f) * cos((p - 0.88f) * tr.seconds * 14f) else 0f
                tWheelie = 11f * up + wobble + land
            }
        }
        if (p >= 1f) {
            lastTrick = tr; trick = null
            nextTrickAt = t + 50f + Random.nextFloat() * 60f
        }
    }

    private fun easeInOutCubic(x: Float) = if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).let { it * it * it } / 2f

    // ---------------- Luces en pantalla ----------------

    private val viewM = DoubleArray(16)
    private val projM = DoubleArray(16)
    private val camPos = FloatArray(3)
    private val vin = FloatArray(4)
    private val vout = FloatArray(4)

    /** Proyecta un punto del modelo (coordenadas glTF) a px de la vista; devuelve false si queda detrás de la cámara. */
    private fun project(x: Float, y: Float, z: Float, out: FloatArray, o: Int): Boolean {
        vin[0] = x; vin[1] = y; vin[2] = z; vin[3] = 1f
        Matrix.multiplyMV(vout, 0, root, 0, vin, 0)
        val wx = vout[0].toDouble(); val wy = vout[1].toDouble(); val wz = vout[2].toDouble()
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

    private fun updateLampScreen() {
        val cam = viewer.camera
        cam.getViewMatrix(viewM)
        cam.getProjectionMatrix(projM)
        cam.getPosition(camPos)
        val l = lamps
        val out = lampScreen
        for ((i, side) in listOf(-1f, 1f).withIndex()) {
            val hz = l[2] * side
            out[i * 3 + 2] = if (project(l[0], l[1], hz, out, i * 3)) facing(l[0], l[1], hz, 1f) else 0f
            val tz = l[5] * side
            out[6 + i * 3 + 2] = if (project(l[3], l[4], tz, out, 6 + i * 3)) facing(l[3], l[4], tz, -1f) else 0f
            // haz: 7 m adelante, abriéndose hacia afuera, sobre el piso (y = 0 del modelo)
            project(l[0] + 7f, 0f, hz * 2.2f - 1.3f, out, 12 + i * 4)
            project(l[0] + 7f, 0f, hz * 2.2f + 1.3f, out, 12 + i * 4 + 2)
        }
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
        // rojo puro y moderado: con mucha intensidad el mapeo de tonos lo lava hacia naranja/blanco
        // LED de stop: rojo puro (~625 nm ≈ sRGB #FF1400 → lineal 1, 0.007, 0), sin azul (el azul lo vuelve rosado)
        taillights.forEach { runCatching { it.setParameter("emissiveFactor", r, r * 0.007f, 0f) } }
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

        /**
         * Luces de cada modelo en coordenadas glTF (m): faro x, y, |z| y stop x, y, |z|.
         * Medidas sobre los vértices de los materiales Headlight/Taillight (tools/blender), con el faro llevado al frente del vidrio.
         */
        private val LAMPS = mapOf(
            "models/hilux_2021.glb" to floatArrayOf(2.50f, 1.04f, 0.60f, -2.60f, 1.02f, 0.80f),
            "models/hilux_2026.glb" to floatArrayOf(2.42f, 1.11f, 0.69f, -2.58f, 1.06f, 0.735f),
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
        private const val WHEEL_DIAMETER = 0.77f    // 265/65R17 ≈ 0.77 m
    }
}
