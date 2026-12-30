package pe.hilux.hmi

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Process

/**
 * Reinicia la pantalla actual en un proceso nuevo (motor 3D limpio). Se usa al cambiar de modelo:
 * crear un segundo motor Filament en el mismo proceso no es confiable en todos los equipos.
 * En el radio la actividad es el launcher; en Hilux Link es la vista previa (proceso ":preview",
 * así el enlace de inclinación del celular sigue funcionando).
 */
fun Context.restartCurrentScreen() {
    val activity = findActivity() ?: return
    SafeMode.cleanExit(activity)      // reinicio a propósito: no es una falla
    val intent = Intent(activity, activity.javaClass)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    activity.startActivity(intent)
    activity.finish()
    @Suppress("DEPRECATION")
    activity.overridePendingTransition(0, 0)
    Process.killProcess(Process.myPid())
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
