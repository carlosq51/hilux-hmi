package pe.hilux.hmi

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import pe.hilux.hmi.ui.theme.HmiTheme
import pe.hilux.hmi.vehicle.VehicleRepository
import pe.hilux.hmi.vehicle.WeatherSource
import pe.hilux.update.Updater

/** Launcher del radio. La interfaz vive en el módulo :hmi (la comparte la vista previa de Hilux Link). */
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
        pe.hilux.hmi.cine.CineLibrary.init(applicationContext, BuildConfig.UPDATE_REPO)
        setContent {
            HmiTheme {
                HmiApp(repository.state, updater, BuildConfig.VERSION_NAME, weather.reports)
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
