package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat

object Permissions {
    fun bluetoothList(): List<String> =
        if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        else emptyList()

    fun runtimeList(): List<String> {
        val l = bluetoothList().toMutableList()
        l += Manifest.permission.ACCESS_FINE_LOCATION
        l += Manifest.permission.ACCESS_COARSE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) l += Manifest.permission.POST_NOTIFICATIONS
        return l
    }

    private fun granted(c: Context, p: String) =
        ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED

    fun bluetoothGranted(c: Context) = bluetoothList().all { granted(c, it) }

    fun locationGranted(c: Context) = granted(c, Manifest.permission.ACCESS_FINE_LOCATION) ||
        granted(c, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun backgroundLocationGranted(c: Context) =
        Build.VERSION.SDK_INT < 29 || granted(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    fun runtimeGranted(c: Context) = runtimeList().all { granted(c, it) }

    fun notificationAccessGranted(c: Context): Boolean {
        val flat = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(c, NavNotificationListener::class.java)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun overlayGranted(c: Context) = Settings.canDrawOverlays(c)
}
