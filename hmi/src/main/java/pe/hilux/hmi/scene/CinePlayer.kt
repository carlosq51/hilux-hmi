package pe.hilux.hmi.scene

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.TextureView
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Modo Cine: reproduce las animaciones de la Hilux pre-renderizadas en Blender (Cycles) encima del 3D en vivo.
 *
 * Cada clip es un MP4 H.264 con "alfa apilado" (color arriba, transparencia abajo, ver tools/blender/pack_cine.py)
 * recortado al rectángulo de la camioneta en una imagen de 1280x800; las poses de reposo son PNG con transparencia
 * (de día y de noche, que se funden al prender las luces). Se dibuja con OpenGL ES 2 en una TextureView a pantalla
 * completa (transparente), en su propio hilo. El video lo decodifica el chip (MediaPlayer), casi sin gastar GPU.
 *
 * Lo maneja [HiluxScene] desde el hilo principal: [show] dice qué mostrar, [tick] anima los fundidos, [coverage]
 * dice cuánto tapa (1 = el 3D no hace falta dibujarlo) y [position] da el segundo del video para sincronizar.
 */
class CinePlayer(context: Context, private val view: TextureView) : TextureView.SurfaceTextureListener {

    /** Qué mostrar: un video (con la pose de reposo detrás mientras carga, si [restBehind]) o la pose de reposo. */
    sealed interface Shot {
        data class Video(val clip: String, val restBehind: Boolean) : Shot
        data object Rest : Shot
    }

    private class Clip(val file: String, val x: Float, val y: Float, val w: Float, val h: Float, val seconds: Float)

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val clips = HashMap<String, Clip>()
    private var renderW = 1280f
    private var renderH = 800f

    /** false si faltan los videos o algo falló (OpenGL, decodificador): la escena sigue en 3D. */
    var available = false
        private set

    init {
        runCatching {
            val json = JSONObject(app.assets.open("cine/cine.json").bufferedReader().use { it.readText() })
            json.optJSONArray("render")?.let { renderW = it.getDouble(0).toFloat(); renderH = it.getDouble(1).toFloat() }
            val c = json.getJSONObject("clips")
            for (name in c.keys()) {
                val o = c.getJSONObject(name)
                val r = o.getJSONArray("rect")
                clips[name] = Clip(o.getString("file"), r.getDouble(0).toFloat(), r.getDouble(1).toFloat(),
                    r.getDouble(2).toFloat(), r.getDouble(3).toFloat(), o.optDouble("seconds", 0.0).toFloat())
            }
            available = clips.containsKey("rest_day") && clips.containsKey("rest_night")
        }.onFailure { Log.w(TAG, "sin modo cine", it) }
        view.isOpaque = false
        view.surfaceTextureListener = this
        view.surfaceTexture?.let { onSurfaceTextureAvailable(it, view.width, view.height) }
    }

    fun has(clip: String) = clips.containsKey(clip)

    // ------------------------------------------------------------------ hilo principal

    private var shot: Shot? = null
    /** De noche: la pose de reposo usa la imagen nocturna (faros encendidos). */
    var night = false
    private var nightMix = -1f
    private var alpha = 0f
    private var player: MediaPlayer? = null
    private var playerClip: String? = null
    private var playerToken = 0
    @Volatile private var frameToken = -1      // último video del que ya se dibujó un cuadro
    private var completed = false
    private var lastDrawn = FloatArray(4) { -1f }

    /** Cuánto tapa el cine ahora (0..1). Con 1 la escena no necesita dibujar el 3D. */
    var coverage = 0f
        private set

    /** Cambia lo que se muestra (se puede llamar en cada cuadro; solo actúa si cambia). */
    fun show(next: Shot?) {
        if (!available || next == shot) return
        shot = next
        val clip = (next as? Shot.Video)?.clip
        if (clip != playerClip) startVideo(clip)
    }

    /** Segundo del video [clip] si ya se está viendo; null si todavía carga o es otro. */
    fun position(clip: String): Float? {
        if (playerClip != clip || frameToken != playerToken) return null
        val c = clips[clip] ?: return null
        if (completed) return c.seconds + 0.01f           // terminó: el movimiento también
        return runCatching { player?.currentPosition?.div(1000f) }.getOrNull()?.coerceAtMost(c.seconds)
    }

    /** Falló el video pedido (archivo o decodificador): la escena vuelve al 3D en ese movimiento. */
    var failedClip: String? = null
        private set

    /** Anima fundidos y pide dibujar si algo cambió. Llamar una vez por cuadro de la escena. */
    fun tick(dt: Float) {
        if (!available) { coverage = 0f; return }
        val s = shot
        val videoShowing = s is Shot.Video && playerClip == s.clip && frameToken == playerToken
        val drawsSomething = s != null && (videoShowing || s is Shot.Rest || (s as Shot.Video).restBehind)
        val target = if (drawsSomething && glReady) 1f else 0f
        val k = 1f - exp(-dt * 14f)                                   // ~0.25 s de fundido
        alpha = if (abs(target - alpha) < 0.01f) target else alpha + (target - alpha) * k
        val nt = if (night) 1f else 0f
        nightMix = if (nightMix < 0f) nt else if (abs(nt - nightMix) < 0.01f) nt else nightMix + (nt - nightMix) * (1f - exp(-dt * 4f))
        coverage = alpha
        // dibujar la pose de reposo solo cuando cambia (el video se dibuja solo al llegar cada cuadro)
        val mode = when {
            s == null -> 0f
            videoShowing -> 2f
            else -> 1f
        }
        if (mode != lastDrawn[0] || alpha != lastDrawn[1] || nightMix != lastDrawn[2]) {
            lastDrawn[0] = mode; lastDrawn[1] = alpha; lastDrawn[2] = nightMix
            val a = alpha; val n = nightMix; val m = mode.toInt()
            val c = playerClip?.let { clips[it] }
            gl?.post { drawState = DrawState(m, a, n, c); draw() }
        }
    }

    fun pause() {
        runCatching { player?.takeIf { it.isPlaying }?.pause() }
    }

    fun resume() {
        runCatching { if (playerClip != null && !completed && frameToken == playerToken) player?.start() }
    }

    private fun startVideo(clip: String?) {
        playerToken++
        playerClip = clip
        completed = false
        val mp = player
        if (clip == null) { runCatching { mp?.stop() }; return }
        val c = clips[clip] ?: run { failedClip = clip; return }
        val surface = videoSurface ?: return            // OpenGL aún no está: se intenta en el próximo cambio
        val token = playerToken
        runCatching {
            val p = mp ?: MediaPlayer().also { player = it; it.setSurface(surface); it.setVolume(0f, 0f) }
            p.reset()
            p.setSurface(surface)
            app.assets.openFd("cine/${c.file}").use { fd -> p.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length) }
            p.setOnPreparedListener { if (token == playerToken) it.start() }
            p.setOnCompletionListener { if (token == playerToken) completed = true }
            p.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "video $clip falló: $what/$extra"); if (token == playerToken) failedClip = clip; true
            }
            pendingToken = token
            p.prepareAsync()
        }.onFailure { Log.w(TAG, "video $clip", it); failedClip = clip }
    }

    fun release() {
        runCatching { player?.release() }
        player = null
        val g = gl ?: return
        g.post { teardownGl() }
        glThread?.quitSafely()
    }

    // ------------------------------------------------------------------ hilo de OpenGL

    private class DrawState(val mode: Int, val alpha: Float, val night: Float, val clip: Clip?)

    private var glThread: HandlerThread? = null
    private var gl: Handler? = null
    @Volatile private var glReady = false
    @Volatile private var videoSurface: Surface? = null
    @Volatile private var pendingToken = -1
    private var drawState = DrawState(0, 0f, 0f, null)
    private var egl: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglCtx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var viewW = 1
    private var viewH = 1
    private var oesTex = 0
    private var videoTex: SurfaceTexture? = null
    private val texMatrix = FloatArray(16)
    private var hasFrame = false
    private var progVideo = 0
    private var progStill = 0
    private val stills = IntArray(2)               // texturas de reposo: día, noche
    private val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    // esquinas en el mismo orden que [quad]: arriba-izq, arriba-der, abajo-izq, abajo-der (v = 0 arriba)
    private val uvs = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)); position(0) }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
        if (!available || glThread != null) return
        val t = HandlerThread("cine").also { it.start() }
        glThread = t
        val h = Handler(t.looper)
        gl = h
        viewW = max(1, width); viewH = max(1, height)
        h.post {
            runCatching { setupGl(st) }.onFailure {
                Log.w(TAG, "OpenGL del cine falló", it)
                main.post { available = false; coverage = 0f }
            }
        }
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
        gl?.post { viewW = max(1, width); viewH = max(1, height); draw() }
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        release()
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    private fun setupGl(st: SurfaceTexture) {
        egl = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(egl, ver, 0, ver, 1))
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(egl, attrs, 0, cfgs, 0, 1, n, 0) && n[0] > 0)
        eglCtx = EGL14.eglCreateContext(egl, cfgs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        eglSurf = EGL14.eglCreateWindowSurface(egl, cfgs[0], st, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(egl, eglSurf, eglSurf, eglCtx))

        progVideo = program(VERTEX, FRAG_VIDEO)
        progStill = program(VERTEX, FRAG_STILL)
        val ids = IntArray(3)
        GLES20.glGenTextures(3, ids, 0)
        oesTex = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        filters(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        for ((i, name) in listOf("rest_day", "rest_night").withIndex()) {
            stills[i] = ids[i + 1]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, stills[i])
            filters(GLES20.GL_TEXTURE_2D)
            val bmp = app.assets.open("cine/${clips.getValue(name).file}").use { BitmapFactory.decodeStream(it) }
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)      // Android la sube premultiplicada
            bmp.recycle()
        }
        val tex = SurfaceTexture(oesTex)
        tex.setOnFrameAvailableListener({ onVideoFrame() }, gl)
        videoTex = tex
        val surface = Surface(tex)
        videoSurface = surface
        glReady = true
        draw()
        // si ya se pidió un video antes de que OpenGL estuviera listo, arrancarlo ahora
        main.post { val c = playerClip; if (c != null && player == null) { playerClip = null; startVideo(c) } }
    }

    private fun onVideoFrame() {
        val tex = videoTex ?: return
        runCatching { tex.updateTexImage(); tex.getTransformMatrix(texMatrix) }
        hasFrame = true
        val token = pendingToken
        if (frameToken != token) {
            frameToken = token
            main.post { lastDrawn[0] = -1f }            // tick() redibuja con el modo "video"
        }
        if (drawState.mode == 2) draw()
    }

    private fun draw() {
        if (!glReady) return
        GLES20.glViewport(0, 0, viewW, viewH)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val s = drawState
        if (s.alpha > 0.002f) {
            GLES20.glEnable(GLES20.GL_BLEND)
            when {
                s.mode == 2 && hasFrame && s.clip != null -> {
                    GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                    drawQuad(progVideo, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex, s.clip, s.alpha,
                        if (s.clip.file.contains("night")) K_NIGHT else K_DAY)
                }
                s.mode >= 1 -> {
                    // fundido día/noche exacto: suma de las dos imágenes premultiplicadas sobre transparente
                    GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
                    val day = clips.getValue("rest_day"); val nightC = clips.getValue("rest_night")
                    if (s.night < 0.999f) drawQuad(progStill, GLES20.GL_TEXTURE_2D, stills[0], day, s.alpha * (1f - s.night), K_DAY)
                    if (s.night > 0.001f) drawQuad(progStill, GLES20.GL_TEXTURE_2D, stills[1], nightC, s.alpha * s.night, K_NIGHT)
                }
            }
        }
        EGL14.eglSwapBuffers(egl, eglSurf)
    }

    /** Ubica el rectángulo del render (1280x800) en la vista: el 3D usa el mismo campo de visión vertical. */
    private fun drawQuad(prog: Int, target: Int, tex: Int, c: Clip, a: Float, k: FloatArray) {
        val s = viewH / renderH
        val x0 = viewW / 2f + (c.x - renderW / 2f) * s
        val y0 = viewH / 2f + (c.y - renderH / 2f) * s
        val x1 = x0 + c.w * s
        val y1 = y0 + c.h * s
        val l = x0 / viewW * 2f - 1f; val r = x1 / viewW * 2f - 1f
        val t = 1f - y0 / viewH * 2f; val b = 1f - y1 / viewH * 2f
        quad.clear()
        quad.put(floatArrayOf(l, t, r, t, l, b, r, b)); quad.position(0)
        GLES20.glUseProgram(prog)
        val pos = GLES20.glGetAttribLocation(prog, "aPos")
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad)
        val uv = GLES20.glGetAttribLocation(prog, "aUv")
        GLES20.glEnableVertexAttribArray(uv)
        GLES20.glVertexAttribPointer(uv, 2, GLES20.GL_FLOAT, false, 0, uvs)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, tex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uAlpha"), a)
        GLES20.glUniform3fv(GLES20.glGetUniformLocation(prog, "uK"), 1, k, 0)
        val m = GLES20.glGetUniformLocation(prog, "uTexMatrix")
        if (m >= 0) GLES20.glUniformMatrix4fv(m, 1, false, texMatrix, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun filters(target: Int) {
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
            val ok = IntArray(1); GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES20.glGetShaderInfoLog(it) }
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        return p
    }

    private fun teardownGl() {
        glReady = false
        runCatching { videoSurface?.release(); videoTex?.release() }
        videoSurface = null; videoTex = null
        if (egl != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(egl, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(egl, eglSurf)
            EGL14.eglDestroyContext(egl, eglCtx)
            EGL14.eglTerminate(egl)
        }
        egl = EGL14.EGL_NO_DISPLAY
    }

    private companion object {
        const val TAG = "CinePlayer"

        // Ajuste de color para que el video calce con el 3D en vivo (Filament): multiplicador por canal medido píxel a
        // píxel en la misma pose. De día el render sale un poco más claro; de noche, con demasiado azul de luna.
        val K_DAY = floatArrayOf(0.94f, 0.945f, 0.93f)
        val K_NIGHT = floatArrayOf(0.92f, 0.875f, 0.735f)

        // aPos en NDC; vUv 0..1 sobre el rectángulo con v = 0 arriba
        const val VERTEX = """
            attribute vec2 aPos;
            attribute vec2 aUv;
            varying vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        const val FRAG_STILL = """
            precision mediump float;
            uniform sampler2D uTex;
            uniform float uAlpha;
            uniform vec3 uK;
            varying vec2 vUv;
            void main() { vec4 t = texture2D(uTex, vUv); gl_FragColor = vec4(t.rgb * uK, t.a) * uAlpha; }
        """

        // Color premultiplicado en la mitad de arriba, alfa (gris) en la de abajo. En coordenadas de textura (t = 1 arriba):
        // color t ∈ [0.5, 1], alfa t ∈ [0, 0.5]. El rango de video (16..235) deja el negro en ~0.02: se recorta.
        const val FRAG_VIDEO = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTex;
            uniform mat4 uTexMatrix;
            uniform float uAlpha;
            uniform vec3 uK;
            varying vec2 vUv;
            void main() {
                vec2 c = (uTexMatrix * vec4(vUv.x, 1.0 - vUv.y * 0.5, 0.0, 1.0)).xy;
                vec2 a = (uTexMatrix * vec4(vUv.x, 0.5 - vUv.y * 0.5, 0.0, 1.0)).xy;
                vec3 rgb = texture2D(uTex, c).rgb;
                float al = clamp((texture2D(uTex, a).g - 0.03) / 0.94, 0.0, 1.0);
                gl_FragColor = vec4(min(rgb, vec3(al)) * uK, al) * uAlpha;   // el color ya viene premultiplicado
            }
        """
    }
}
