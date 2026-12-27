package pe.hilux.hmi.cine

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * Videos del modo Cine (tools/blender/render_cine.py). Pesan demasiado para ir en la app: se descargan una vez desde
 * GitHub (release "cine-v1", marcada como pre-release para no confundir al actualizador) y quedan en el radio.
 * Un paquete por modelo y paisaje: cine-<modelo>-<paisaje>.zip con day/ y night/ → intro.mp4, orbit.mp4, still.jpg.
 */
object CineLibrary {
    private const val TAG = "cine-v1"
    private val FILES = listOf("intro.mp4", "orbit.mp4", "still.jpg")

    sealed interface Status {
        data object Missing : Status
        data class Downloading(val progress: Float) : Status
        data object Ready : Status
        data class Failed(val message: String) : Status
    }

    private var appContext: Context? = null
    private var repo: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val statuses = HashMap<String, MutableStateFlow<Status>>()

    /** Llamar al arrancar (en el radio). Sin esto el modo Cine no está disponible (p. ej. en la vista previa del celular). */
    fun init(context: Context, repository: String) {
        appContext = context.applicationContext
        repo = repository
    }

    val available get() = appContext != null && repo != null && !repo!!.startsWith("OWNER/")

    private fun key(model: String, landscape: String) = "$model-$landscape"
    private fun dir(model: String, landscape: String) = File(appContext!!.filesDir, "cine/${key(model, landscape)}")

    /** Carpeta con los videos de día o de noche, o null si aún no están. */
    fun folder(model: String, landscape: String, night: Boolean): File? {
        if (appContext == null) return null
        val d = File(dir(model, landscape), if (night) "night" else "day")
        return d.takeIf { FILES.all { f -> File(it, f).length() > 0 } }
    }

    fun status(model: String, landscape: String): StateFlow<Status> = synchronized(statuses) {
        statuses.getOrPut(key(model, landscape)) {
            MutableStateFlow(if (appContext != null && folder(model, landscape, false) != null && folder(model, landscape, true) != null) Status.Ready else Status.Missing)
        }
    }

    /** Descarga el paquete si falta (uno a la vez; si ya se está bajando, no hace nada). */
    fun ensure(model: String, landscape: String) {
        if (!available) return
        val st = status(model, landscape) as MutableStateFlow
        if (st.value is Status.Ready || st.value is Status.Downloading) return
        st.value = Status.Downloading(0f)
        scope.launch {
            lock.withLock {
                st.value = try {
                    download(model, landscape) { st.value = Status.Downloading(it) }
                    Status.Ready
                } catch (e: Exception) {
                    Status.Failed(e.message ?: "sin conexión")
                }
            }
        }
    }

    private fun download(model: String, landscape: String, progress: (Float) -> Unit) {
        val ctx = appContext!!
        val name = "cine-${key(model, landscape)}.zip"
        var url = URL("https://github.com/$repo/releases/download/$TAG/$name")
        var conn: HttpURLConnection
        while (true) {                                    // GitHub redirige a su CDN
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "HiluxHMI-Cine")
                connectTimeout = 10_000; readTimeout = 30_000
            }
            if (conn.responseCode in 300..399) { url = URL(conn.getHeaderField("Location")); continue }
            break
        }
        if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
        val total = conn.contentLengthLong
        val tmp = File(ctx.cacheDir, "$name.part")
        conn.inputStream.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n); done += n
                    if (total > 0) progress(done.toFloat() / total)
                }
            }
        }
        // descomprime en una carpeta temporal y recién al final la pone en su lugar (nunca queda a medias)
        val target = dir(model, landscape)
        val staging = File(target.parentFile, target.name + ".new").apply { deleteRecursively(); mkdirs() }
        ZipInputStream(tmp.inputStream().buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val out = File(staging, e.name)
                if (!out.canonicalPath.startsWith(staging.canonicalPath + File.separator)) continue   // rutas raras: fuera
                if (e.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                out.outputStream().use { zip.copyTo(it) }
            }
        }
        tmp.delete()
        for (t in listOf("day", "night")) for (f in FILES)
            if (File(staging, "$t/$f").length() <= 0) { staging.deleteRecursively(); error("paquete incompleto") }
        target.deleteRecursively()
        if (!staging.renameTo(target)) error("no se pudo guardar")
    }
}
