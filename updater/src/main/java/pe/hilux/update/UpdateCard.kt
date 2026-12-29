package pe.hilux.update

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** Tarjeta de actualización reutilizable (radio y celular). */
@Composable
fun UpdateCard(
    updater: Updater,
    currentVersion: String,
    modifier: Modifier = Modifier,
    background: Color = Color(0xFF10161E),
    text: Color = Color(0xFFEEF2F6),
    dim: Color = Color(0xFF8592A0),
    accent: Color = Color(0xFF5FD4FF),
) {
    val state by updater.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val (message, action, onAction) = when (val s = state) {
        UpdateState.Idle -> Triple("Versión $currentVersion", "Buscar actualización", { scope.launch { updater.check() }; Unit })
        UpdateState.Checking -> Triple("Buscando en GitHub…", null, {})
        UpdateState.UpToDate -> Triple("Versión $currentVersion · al día", "Buscar de nuevo", { scope.launch { updater.check() }; Unit })
        is UpdateState.Available -> Triple("Nueva versión ${s.release.version} disponible", "Descargar e instalar",
            { scope.launch { updater.downloadAndInstall(s.release) }; Unit })
        is UpdateState.Ready -> Triple("Versión ${s.release.version} descargada", "Instalar",
            { scope.launch { updater.installReady() }; Unit })
        is UpdateState.Downloading -> Triple("Descargando ${s.release.version}… ${(s.progress * 100).toInt()} %", null, {})
        UpdateState.Installing -> Triple("Instalando… confirma en pantalla", null, {})
        UpdateState.NeedsPermission -> Triple("Permite \"instalar apps desconocidas\" y vuelve", "Reintentar",
            { scope.launch { updater.check() }; Unit })
        is UpdateState.Error -> Triple(s.message, "Reintentar", { scope.launch { updater.check() }; Unit })
    }

    Column(modifier.clip(RoundedCornerShape(16.dp)).background(background).padding(16.dp)) {
        Text("ACTUALIZACIONES", color = dim, fontSize = 11.sp, letterSpacing = 3.sp)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(message, color = text, fontSize = 15.sp, modifier = Modifier.weight(1f))
            if (action != null) {
                Spacer(Modifier.width(12.dp))
                Text(
                    action, color = accent, fontSize = 14.sp,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.12f))
                        .clickable(onClick = onAction).padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
        val s = state
        if (s is UpdateState.Downloading) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(dim.copy(alpha = 0.3f))) {
                Box(Modifier.fillMaxWidth(s.progress.coerceIn(0f, 1f)).fillMaxHeight().background(accent))
            }
        }
    }
}

/**
 * Abre el diálogo de "¿Instalar actualización?" de Android que haya quedado pendiente, en cuanto la app está en
 * pantalla. Va en la raíz de cada app.
 */
@Composable
fun PendingInstallLauncher() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val resumed by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val pending by Updater.pendingConfirm.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(pending, resumed) {
        val intent = pending ?: return@LaunchedEffect
        if (!resumed.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@LaunchedEffect
        Updater.pendingConfirm.value = null
        runCatching { context.startActivity(intent) }
    }
}
