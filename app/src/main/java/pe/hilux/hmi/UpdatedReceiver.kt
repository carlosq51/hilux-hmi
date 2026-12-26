package pe.hilux.hmi

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Tras una actualización automática Android cierra la app: aquí se vuelve a abrir la interfaz. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
