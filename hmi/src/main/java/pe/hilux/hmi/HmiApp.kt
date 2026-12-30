package pe.hilux.hmi

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import pe.hilux.hmi.ui.AppDrawer
import pe.hilux.hmi.ui.DiagnosticsScreen
import pe.hilux.hmi.ui.HomeScreen
import pe.hilux.hmi.ui.WeatherUi
import pe.hilux.hmi.ui.WelcomeAnimation
import pe.hilux.hmi.ui.theme.Hmi
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.Landscape
import pe.hilux.hmi.vehicle.LandscapeMode
import pe.hilux.hmi.vehicle.VehicleState
import pe.hilux.hmi.vehicle.WeatherKind
import pe.hilux.hmi.vehicle.WeatherMode
import pe.hilux.hmi.vehicle.WeatherReport
import pe.hilux.hmi.vehicle.WeatherSource
import pe.hilux.update.UpdateState
import pe.hilux.update.Updater

/**
 * Interfaz completa del radio. [updater] es null en la vista previa del celular
 * (ahí no se ofrece actualizar el radio).
 */
@Composable
fun HmiApp(
    stateFlow: Flow<VehicleState>,
    updater: Updater?,
    appVersion: String,
    weatherFlow: Flow<WeatherReport?>,
) {
    val state by stateFlow.collectAsStateWithLifecycle(initialValue = VehicleState())
    val update = updater?.state?.collectAsStateWithLifecycle()?.value
    val report by weatherFlow.collectAsStateWithLifecycle(initialValue = null)
    val prefs = LocalContext.current.getSharedPreferences("hmi", android.content.Context.MODE_PRIVATE)
    var weatherMode by remember {
        mutableStateOf(runCatching { WeatherMode.valueOf(prefs.getString("weatherMode", "AUTO")!!) }.getOrDefault(WeatherMode.AUTO))
    }
    // Día/noche: el real del reporte (o la hora); el tipo de clima: el elegido o el real.
    val night = weatherMode.forceNight || (report?.ambience?.night ?: WeatherSource.nightByClock())
    val kind = weatherMode.kind ?: report?.ambience?.kind ?: WeatherKind.CLEAR
    val ambience = Ambience(kind, night)
    // Paisaje: el elegido, o el del lugar (se recuerda el último para no arrancar sin fondo).
    var landscapeMode by remember {
        mutableStateOf(runCatching { LandscapeMode.valueOf(prefs.getString("landscapeMode", "AUTO")!!) }.getOrDefault(LandscapeMode.AUTO))
    }
    var lastLandscape by remember {
        mutableStateOf(runCatching { Landscape.valueOf(prefs.getString("lastLandscape", "")!!) }.getOrNull())
    }
    LaunchedEffect(report?.landscape) {
        report?.landscape?.let { lastLandscape = it; prefs.edit().putString("lastLandscape", it.name).apply() }
    }
    val landscape = landscapeMode.forced ?: report?.landscape ?: lastLandscape
    val weatherUi = WeatherUi(
        ambience, weatherMode, report?.temperatureC, hasReport = report != null,
        onCycle = {
            weatherMode = weatherMode.next()
            prefs.edit().putString("weatherMode", weatherMode.name).apply()
        },
        landscape = landscape,
        landscapeMode = landscapeMode,
        onCycleLandscape = {
            landscapeMode = landscapeMode.next()
            prefs.edit().putString("landscapeMode", landscapeMode.name).apply()
        },
    )
    var showWelcome by rememberSaveable { mutableStateOf(true) }
    var showDrawer by remember { mutableStateOf(false) }
    var showDiag by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showRadio by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    var musicSource by remember { mutableStateOf(pe.hilux.hmi.ui.MusicSourcePref.load(ctx)) }

    // Música: la del radio (si tiene permiso) o la del celular por Hilux Link (Spotify en Android Auto)
    val appCtx = LocalContext.current.applicationContext
    val localMedia = remember { pe.hilux.hmi.media.MediaSessions(appCtx) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { localMedia.start(); onPauseOrDispose { } }
    val local by localMedia.now.collectAsStateWithLifecycle()
    val fromPhone by pe.hilux.hmi.media.PhoneMedia.now.collectAsStateWithLifecycle()
    val nowPlaying = when {
        local?.playing == true -> local
        fromPhone?.playing == true -> fromPhone
        else -> local ?: fromPhone
    }
    val mediaHint = when {
        nowPlaying != null -> null
        state.phoneConnected -> "Pon música en tu celular"
        else -> "Activa \"Mostrar mi música\" en Hilux Link"
    }

    // Actualización automática: revisa GitHub al arrancar (con margen para que el WiFi conecte) y cada 30 min.
    // Si hay versión nueva la descarga sola (no necesita permisos). Después, con el HMI en pantalla y el auto
    // detenido, abre el "¿Instalar?" de Android: un toque (Android 11 no deja instalar sin ese toque).
    // Si falta el permiso de instalar apps, se pide una sola vez con una tarjeta.
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var askPermission by remember { mutableStateOf(false) }
    var lastAsk by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    val readyVersion = (update as? UpdateState.Ready)?.release?.version
    val installNow: () -> Unit = {
        if (updater != null) {
            if (updater.canInstall()) scope.launch { updater.installReady() } else askPermission = true
        }
    }
    if (updater != null) {
        LaunchedEffect(Unit) {
            delay(20_000)
            while (true) {
                val result = updater.check()
                if (result is UpdateState.Available) updater.prepare(result.release)
                delay(30 * 60 * 1000L)
            }
        }
        val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        val life by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
        val onScreen = life.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
        val stopped = state.speedKmh < 5f
        LaunchedEffect(readyVersion, onScreen, stopped) {
            if (readyVersion == null || !onScreen || !stopped) return@LaunchedEffect
            if (android.os.SystemClock.elapsedRealtime() - lastAsk < 20 * 60_000L && lastAsk != 0L) return@LaunchedEffect
            delay(4000)   // que la pantalla se asiente (y no saltar justo al volver de otra app)
            lastAsk = android.os.SystemClock.elapsedRealtime()
            installNow()
        }
        pe.hilux.update.PendingInstallLauncher()
    }

    // Seguridad al manejar: Ajustes, Diagnóstico y Aplicaciones solo con el auto detenido (GPS). Se bloquea sobre
    // 10 km/h y se libera bajo 5 km/h (para que no parpadee en el tráfico); si estaban abiertas, se cierran.
    var driving by remember { mutableStateOf(false) }
    LaunchedEffect(state.speedKmh) {
        driving = if (driving) state.speedKmh > 5f else state.speedKmh > 10f
        if (driving) { showSettings = false; showDiag = false; showDrawer = false }
    }
    val whenStopped: (() -> Unit) -> () -> Unit = { open ->
        {
            if (driving) android.widget.Toast.makeText(ctx, "Disponible con la camioneta detenida", android.widget.Toast.LENGTH_SHORT).show()
            else open()
        }
    }

    Box(Modifier.fillMaxSize().background(Hmi.Background)) {
        HomeScreen(
            state = state,
            revealed = !showWelcome,
            updateVersion = readyVersion ?: (update as? UpdateState.Available)?.release?.version,
            onUpdate = { if (readyVersion != null) installNow() else showDiag = true },
            weather = weatherUi,
            onOpenDrawer = whenStopped { showDrawer = true },
            onOpenDiagnostics = whenStopped { showDiag = true },
            onOpenSettings = whenStopped { showSettings = true },
            nowPlaying = nowPlaying,
            mediaHint = mediaHint,
            onMediaCommand = { n, c -> if (n.fromPhone) pe.hilux.hmi.media.PhoneMedia.send(c) else localMedia.command(c) },
            musicSource = musicSource,
            onPickSource = { musicSource = it; pe.hilux.hmi.ui.MusicSourcePref.save(ctx, it) },
            onOpenRadio = { showRadio = true },
        )

        if (showRadio) pe.hilux.hmi.ui.RadioScreen(onClose = { showRadio = false })
        if (showDiag) DiagnosticsScreen(updater, appVersion, onClose = { showDiag = false })
        if (showSettings) pe.hilux.hmi.ui.SettingsScreen(onClose = { showSettings = false }, onOpenDiagnostics = { showSettings = false; showDiag = true })

        AnimatedVisibility(
            visible = showDrawer,
            enter = fadeIn() + slideInVertically { it / 6 },
            exit = fadeOut() + slideOutVertically { it / 6 },
        ) {
            AppDrawer(onClose = { showDrawer = false })
        }

        if (askPermission && updater != null) {
            pe.hilux.hmi.ui.UpdatePermissionCard(
                version = readyVersion ?: "",
                onAllow = {
                    askPermission = false
                    lastAsk = 0L                 // al volver con el permiso dado, instala enseguida
                    scope.launch { updater.installReady() }
                },
                onLater = { askPermission = false },
            )
        }

        if (showWelcome) {
            WelcomeAnimation(onFinished = { showWelcome = false })
        }
    }
}
