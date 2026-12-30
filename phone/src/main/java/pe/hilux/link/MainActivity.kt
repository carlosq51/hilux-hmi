package pe.hilux.link

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import pe.hilux.update.UpdateCard
import pe.hilux.update.Updater
import kotlin.math.roundToInt

private val Bg = Color(0xFF06090D)
private val Fg = Color(0xFFEEF2F6)
private val Dim = Color(0xFF8592A0)
private val Cool = Color(0xFF5FD4FF)
private val Ok = Color(0xFF3FE08E)
private val Red = Color(0xFFE5333B)

class MainActivity : ComponentActivity() {

    // Notificaciones (Android 13+) y Bluetooth (Android 12+, para el enlace sin WiFi); si se niega alguno igual arranca.
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { start() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val updater = Updater(applicationContext, BuildConfig.UPDATE_REPO, "hilux-link.apk", BuildConfig.VERSION_NAME)
        setContent {
            // al abrir la app: si hay versión nueva la descarga y pide instalarla (un toque)
            LaunchedEffect(Unit) {
                val r = updater.check()
                if (r is pe.hilux.update.UpdateState.Available && updater.prepare(r.release)) updater.installReady()
            }
            pe.hilux.update.PendingInstallLauncher()
            LinkScreen(updater, onStart = ::requestAndStart, onStop = ::stop, onCalibrate = ::calibrate,
                onPreview = { startActivity(Intent(this, RadioPreviewActivity::class.java)) })
        }
    }

    private fun requestAndStart() {
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
        }.filter { ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (wanted.isEmpty()) start() else permissions.launch(wanted.toTypedArray())
    }

    private fun start() = ContextCompat.startForegroundService(this, Intent(this, LinkService::class.java))
    private fun stop() { startService(Intent(this, LinkService::class.java).setAction(LinkService.ACTION_STOP)) }
    private fun calibrate() { startService(Intent(this, LinkService::class.java).setAction(LinkService.ACTION_CALIBRATE)) }
}

@Composable
private fun LinkScreen(updater: Updater, onStart: () -> Unit, onStop: () -> Unit, onCalibrate: () -> Unit, onPreview: () -> Unit) {
    val s by LinkService.status.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxSize().background(Bg).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(40.dp))
        Text("HILUX LINK", color = Fg, fontSize = 26.sp, letterSpacing = 8.sp, fontWeight = FontWeight.Light)
        Spacer(Modifier.height(8.dp))
        val (statusText, statusColor) = when {
            !s.running -> "Detenido" to Dim
            s.clients > 0 -> "Conectado al radio${s.via?.let { " por $it" } ?: ""}" to Ok
            else -> "Esperando al radio…" to Cool
        }
        Text(statusText, color = statusColor, fontSize = 16.sp)

        Spacer(Modifier.height(48.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Angle("CABECEO", s.pitch, s.running)
            Angle("LATERAL", s.roll, s.running)
        }

        Spacer(Modifier.height(32.dp))
        OutlinedButton(onClick = onPreview, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp)) {
            Text("Ver la interfaz del radio", color = Cool)
        }
        // Música en el radio: Android exige "acceso a notificaciones" para leer Spotify
        val context = androidx.compose.ui.platform.LocalContext.current
        var musicOk by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(pe.hilux.hmi.media.MediaSessions(context).hasAccess()) }
        androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
            musicOk = pe.hilux.hmi.media.MediaSessions(context).hasAccess(); onPauseOrDispose { }
        }
        Spacer(Modifier.height(12.dp))
        if (!musicOk) OutlinedButton(
            onClick = { context.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp),
        ) {
            Text("Mostrar mi música en el radio (permitir)", color = Cool)
        } else Text("♪ Tu música se muestra en el radio", color = Ok, fontSize = 13.sp)
        // Reporte del analizador de la radio, llegado del radio: compartir (WhatsApp, correo, Drive…)
        val report by LinkService.report.collectAsStateWithLifecycle()
        report?.let { f ->
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = {
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", f)
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .putExtra(Intent.EXTRA_SUBJECT, "Análisis de la radio")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "Compartir análisis de la radio"))
                },
                modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A3A2A)),
            ) { Text("Compartir análisis de la radio (${f.length() / 1024} KB)", color = Fg) }
        }
        Spacer(Modifier.weight(1f))
        UpdateCard(updater, BuildConfig.VERSION_NAME, Modifier.fillMaxWidth())
        Spacer(Modifier.height(20.dp))
        Text(
            "1. Toca Iniciar enlace. Se conecta solo: por CarPlay, por el hotspot del celular o por Bluetooth.\n" +
                "2. Pon el celular fijo en su soporte.\n" +
                "3. Con la camioneta en plano, toca Calibrar.",
            color = Dim, fontSize = 13.sp, textAlign = TextAlign.Start, lineHeight = 20.sp,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = onCalibrate, enabled = s.running, modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp)) {
            Text("Calibrar (camioneta en plano)", color = if (s.running) Cool else Dim)
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = if (s.running) onStop else onStart,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = if (s.running) Color(0xFF1A222C) else Red),
        ) {
            Text(if (s.running) "Detener" else "Iniciar enlace", color = Fg, fontSize = 16.sp)
        }
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun Angle(label: String, value: Float, active: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            if (active) "${if (value >= 0.5f) "+" else ""}${value.roundToInt()}°" else "--",
            color = if (active) Fg else Dim, fontSize = 56.sp, fontWeight = FontWeight.Thin,
        )
        Text(label, color = Dim, fontSize = 12.sp, letterSpacing = 3.sp)
    }
}
