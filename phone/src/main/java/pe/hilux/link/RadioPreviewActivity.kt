package pe.hilux.link

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import pe.hilux.hmi.HmiApp
import pe.hilux.hmi.ui.theme.HmiTheme
import pe.hilux.hmi.vehicle.VehicleRepository
import pe.hilux.hmi.vehicle.WeatherSource

/**
 * "Vista del radio": la misma interfaz del radio (módulo :hmi) a 1280x800, escalada al celular.
 * Sirve para revisar cambios sin ir al auto. Usa el GPS del celular y, si el enlace está
 * activo en este mismo celular, su inclinación (se conecta a 127.0.0.1:5005).
 */
class RadioPreviewActivity : ComponentActivity() {

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            locationPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val repository = VehicleRepository(applicationContext, phoneHost = "127.0.0.1")
        val weather = WeatherSource(applicationContext)
        setContent {
            BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                // Pantalla del radio: 1280x800 px a 160 dpi = 1280x800 dp con densidad 1.
                val outer = LocalDensity.current
                val scale = minOf(maxWidth.value / RADIO_W, maxHeight.value / RADIO_H) * outer.density
                CompositionLocalProvider(LocalDensity provides Density(scale, 1f)) {
                    Box(Modifier.size(RADIO_W.dp, RADIO_H.dp).clipToBounds()) {
                        HmiTheme {
                            HmiApp(repository.state, updater = null, appVersion = BuildConfig.VERSION_NAME, weatherFlow = weather.reports)
                        }
                    }
                }
            }
        }
    }

    private companion object {
        const val RADIO_W = 1280f
        const val RADIO_H = 800f
    }
}
