package pe.hilux.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller

/** Recibe el resultado de la instalación; si Android pide confirmación, muestra su diálogo. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // la app lo muestra si está en pantalla; si no, al volver (ver Updater.pendingConfirm)
                Updater.pendingConfirm.value = confirm
            }
            PackageInstaller.STATUS_SUCCESS -> { Updater.pendingConfirm.value = null; Updater.set(UpdateState.UpToDate) }
            else -> {
                Updater.pendingConfirm.value = null
                // cancelada o fallida: sigue descargada, se vuelve a ofrecer más tarde
                val ready = Updater.readyRelease
                Updater.set(if (ready != null) UpdateState.Ready(ready)
                    else UpdateState.Error(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Instalación cancelada"))
            }
        }
    }
}
