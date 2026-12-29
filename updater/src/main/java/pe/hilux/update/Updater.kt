package pe.hilux.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(val version: String, val apkUrl: String, val notes: String, val sizeBytes: Long)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState
    /** Ya descargada: falta instalar (un toque de confirmación en Android 11). */
    data class Ready(val release: Release) : UpdateState
    data object Installing : UpdateState
    data object NeedsPermission : UpdateState
    data class Error(val message: String) : UpdateState
}

/**
 * Actualizaciones desde GitHub Releases.
 * Cada release tiene la etiqueta "v<versión>" (p. ej. v0.3.0) y adjunta los APK de ambas apps;
 * cada app busca el suyo por nombre ([assetName]).
 * El APK nuevo debe estar firmado con la misma llave (keystore/hilux.jks) o Android lo rechaza.
 */
class Updater(
    private val context: Context,
    private val repo: String,           // "dueño/repo"
    private val assetName: String,      // "hilux-hmi.apk" o "hilux-link.apk"
    private val currentVersion: String,
) {
    val state: StateFlow<UpdateState> get() = sharedState

    suspend fun check(): UpdateState = withContext(Dispatchers.IO) {
        if (repo.startsWith("OWNER/")) return@withContext set(UpdateState.Error("Repositorio no configurado"))
        set(UpdateState.Checking)
        try {
            val conn = (URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "HiluxHMI-Updater")
                connectTimeout = 8000; readTimeout = 8000
            }
            if (conn.responseCode == 404) return@withContext set(UpdateState.UpToDate) // aún no hay releases
            if (conn.responseCode != 200) return@withContext set(UpdateState.Error("GitHub respondió ${conn.responseCode}"))
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val version = json.getString("tag_name").removePrefix("v")
            val assets = json.getJSONArray("assets")
            val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.getString("name") == assetName }
                ?: return@withContext set(UpdateState.UpToDate)
            val release = Release(version, asset.getString("browser_download_url"), json.optString("body"), asset.optLong("size"))
            set(if (isNewer(version, currentVersion)) UpdateState.Available(release) else UpdateState.UpToDate)
        } catch (e: Exception) {
            set(UpdateState.Error("Sin conexión a GitHub"))
        }
    }

    /** true si Android ya dio permiso para instalar (se concede una vez, la primera actualización manual). */
    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    suspend fun downloadAndInstall(release: Release) {
        if (prepare(release)) installReady()
    }

    /** Descarga la versión nueva sin instalarla (no necesita permisos). true si quedó lista. */
    suspend fun prepare(release: Release): Boolean {
        val ready = readyRelease
        if (ready?.version == release.version && apkFile().length() > 0) { set(UpdateState.Ready(release)); return true }
        return try {
            withContext(Dispatchers.IO) { download(release) }
            readyRelease = release
            set(UpdateState.Ready(release))
            true
        } catch (e: Exception) {
            set(UpdateState.Error("Falló la descarga: ${e.message}"))
            false
        }
    }

    /** Instala lo descargado. Si falta el permiso de "instalar apps desconocidas", abre esa pantalla. */
    suspend fun installReady() {
        val release = readyRelease ?: return
        if (!canInstall()) {
            set(UpdateState.NeedsPermission)
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        try {
            set(UpdateState.Installing)
            withContext(Dispatchers.IO) { install(apkFile()) }
        } catch (e: Exception) {
            set(UpdateState.Ready(release))
        }
    }

    private fun apkFile() = File(context.cacheDir, "update.apk")

    private fun download(release: Release): File {
        val out = apkFile()
        var url = URL(release.apkUrl)
        var conn: HttpURLConnection
        // GitHub redirige a su CDN; se siguen las redirecciones manualmente (https→https)
        while (true) {
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "HiluxHMI-Updater")
                connectTimeout = 10000; readTimeout = 20000
            }
            if (conn.responseCode in 300..399) { url = URL(conn.getHeaderField("Location")); continue }
            break
        }
        if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
        val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.sizeBytes
        conn.inputStream.use { input ->
            out.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var lastReport = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    done += n
                    if (done - lastReport > 256 * 1024) {
                        lastReport = done
                        set(UpdateState.Downloading(release, if (total > 0) done.toFloat() / total else 0f))
                    }
                }
            }
        }
        return out
    }

    private fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply {
                setAppPackageName(context.packageName)
                // Android 12+: una app que se actualiza a sí misma puede hacerlo sin diálogo.
                // En Android 11 (el radio) el sistema siempre pide un toque de confirmación.
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(context, sessionId, Intent(context, InstallReceiver::class.java), flags)
            session.commit(pending.intentSender)
        }
    }

    companion object {
        internal val sharedState = MutableStateFlow<UpdateState>(UpdateState.Idle)
        /** Versión ya descargada en caché, lista para instalar. */
        @Volatile internal var readyRelease: Release? = null
        /**
         * Diálogo de confirmación de Android que quedó pendiente. Android 10+ no deja abrir pantallas desde
         * segundo plano: si la descarga terminó con el HMI tapado (Android Auto encima), la app lo abre al volver.
         */
        val pendingConfirm = MutableStateFlow<Intent?>(null)
        internal fun set(s: UpdateState): UpdateState { sharedState.value = s; return s }

        /** Compara "0.10.2" con "0.9.0" numéricamente. */
        fun isNewer(remote: String, local: String): Boolean {
            val r = remote.split('.', '-').mapNotNull { it.toIntOrNull() }
            val l = local.split('.', '-').mapNotNull { it.toIntOrNull() }
            for (i in 0 until maxOf(r.size, l.size)) {
                val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
                if (a != b) return a > b
            }
            return false
        }
    }
}
