package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Relance le service au démarrage du téléphone pour que l'ESP32 le trouve sans ouvrir l'appli. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Permissions.bluetoothGranted(context)) NavBleService.start(context)
    }
}
