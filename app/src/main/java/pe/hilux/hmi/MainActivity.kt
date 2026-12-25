package pe.hilux.hmi

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import androidx.compose.ui.platform.LocalContext
import pe.hilux.hmi.ui.WeatherUi
import pe.hilux.hmi.vehicle.Ambience
import pe.hilux.hmi.vehicle.WeatherKind
import pe.hilux.hmi.vehicle.WeatherMode
import pe.hilux.hmi.vehicle.WeatherReport
import pe.hilux.hmi.vehicle.WeatherSource
import pe.hilux.update.UpdateState
import pe.hilux.update.Updater
import pe.hilux.hmi.ui.AppDrawer
import pe.hilux.hmi.ui.DiagnosticsScreen
import pe.hilux.hmi.ui.HomeScreen
import pe.hilux.hmi.ui.WelcomeAnimation
import pe.hilux.hmi.ui.theme.Hmi
import pe.hilux.hmi.ui.theme.HmiTheme
import pe.hilux.hmi.vehicle.VehicleRepository
import pe.hilux.hmi.vehicle.VehicleState

class MainActivity : ComponentActivity() {

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideSystemBars()
        // Como launcher, "atrás" no debe sacarnos de la pantalla de inicio.
        onBackPressedDispatcher.addCallback(this) { }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            locationPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val repository = VehicleRepository(applicationContext)
        val updater = Updater(applicationContext, BuildConfig.UPDATE_REPO, "hilux-hmi.apk", BuildConfig.VERSION_NAME)
        val weather = WeatherSource(applicationContext)
        setContent {
            HmiTheme {
                HmiApp(repository.state, updater, weather.reports)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

@Composable
fun HmiApp(stateFlow: Flow<VehicleState>, updater: Updater, weatherFlow: Flow<WeatherReport?>) {
    val state by stateFlow.collectAsStateWithLifecycle(initialValue = VehicleState())
    val update by updater.state.collectAsStateWithLifecycle()
    val report by weatherFlow.collectAsStateWithLifecycle(initialValue = null)
    val prefs = LocalContext.current.getSharedPreferences("hmi", android.content.Context.MODE_PRIVATE)
    var weatherMode by remember {
        mutableStateOf(runCatching { WeatherMode.valueOf(prefs.getString("weatherMode", "AUTO")!!) }.getOrDefault(WeatherMode.AUTO))
    }
    val ambience = weatherMode.ambience
        ?: report?.ambience
        ?: Ambience(WeatherKind.CLEAR, WeatherSource.nightByClock())
    val weatherUi = WeatherUi(ambience, weatherMode, report?.temperatureC) {
        weatherMode = weatherMode.next()
        prefs.edit().putString("weatherMode", weatherMode.name).apply()
    }
    var showWelcome by rememberSaveable { mutableStateOf(true) }
    var showDrawer by remember { mutableStateOf(false) }
    var showDiag by remember { mutableStateOf(false) }

    // Revisa GitHub al arrancar (con margen para que el WiFi conecte) y luego cada 6 horas.
    LaunchedEffect(Unit) {
        delay(20_000)
        while (true) {
            updater.check()
            delay(6 * 60 * 60 * 1000L)
        }
    }

    Box(Modifier.fillMaxSize().background(Hmi.Background)) {
        HomeScreen(
            state = state,
            revealed = !showWelcome,
            updateVersion = (update as? UpdateState.Available)?.release?.version,
            weather = weatherUi,
            onOpenDrawer = { showDrawer = true },
            onOpenDiagnostics = { showDiag = true },
        )

        if (showDiag) DiagnosticsScreen(updater, onClose = { showDiag = false })

        AnimatedVisibility(
            visible = showDrawer,
            enter = fadeIn() + slideInVertically { it / 6 },
            exit = fadeOut() + slideOutVertically { it / 6 },
        ) {
            AppDrawer(onClose = { showDrawer = false })
        }

        if (showWelcome) {
            WelcomeAnimation(onFinished = { showWelcome = false })
        }
    }
}
