package pe.hilux.hmi

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * Modo seguro: si el HMI se cierra solo dos veces seguidas antes de cumplir 20 s de arrancado (una actualización
 * con un problema en el 3D, falta de memoria…), el siguiente arranque apaga el 3D para que nunca te quedes sin
 * pantalla. Se vuelve a encender en Ajustes.
 *
 * Funciona con una marca "arrancando" que se borra a los 20 s o al reiniciar la pantalla a propósito
 * ([restartCurrentScreen]); si al arrancar la marca sigue puesta, el arranque anterior murió.
 */
object SafeMode {
    private const val PREFS = "safemode"
    private const val STABLE_MS = 20_000L

    private var startedInThisProcess = false

    fun onStart(context: Context) {
        // una vez por proceso: la actividad puede recrearse (giro, regreso al inicio) sin que nada haya fallado
        if (startedInThisProcess) return
        startedInThisProcess = true
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val died = p.getBoolean("starting", false)
        val fails = if (died) p.getInt("fails", 0) + 1 else 0
        p.edit().putBoolean("starting", true).putInt("fails", fails).commit()
        if (fails >= 2 && GraphicsQuality.load3d(context) != Quality.APAGADO) {
            GraphicsQuality.save3d(context, Quality.APAGADO)
            p.edit().putInt("fails", 0).commit()
            Toast.makeText(context, "Modo seguro: el HMI se cerró al arrancar, así que se apagó el 3D. Puedes volver a activarlo en Ajustes.",
                Toast.LENGTH_LONG).show()
        }
        Handler(Looper.getMainLooper()).postDelayed({ cleanExit(context) }, STABLE_MS)
    }

    /** Arranque estable o reinicio a propósito: no cuenta como falla. */
    fun cleanExit(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("starting", false).putInt("fails", 0).commit()
    }
}
