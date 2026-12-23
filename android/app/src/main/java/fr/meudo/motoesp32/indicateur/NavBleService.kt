package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Service de premier plan :
 *  - annonce le service BLE de navigation (l'ESP32 le cherche dès qu'il s'allume) ;
 *  - envoie à l'ESP32 l'icône + la distance de la prochaine manœuvre Google Maps ;
 *  - envoie la position actuelle (rue, ville) quand aucun guidage n'est en cours ;
 *  - ouvre Google Maps quand l'ESP32 le demande.
 */
@SuppressLint("MissingPermission") // permissions vérifiées dans IndicateurActivity / Permissions
class NavBleService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private val geoExecutor = Executors.newSingleThreadExecutor()

    private var gattServer: BluetoothGattServer? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private var advertising = false

    // L'ESP32 est l'appareil qui s'abonne à nos notifications. D'autres appareils (montre,
    // voiture, écouteurs…) peuvent se connecter au téléphone sans être l'ESP32 : on les ignore.
    private var device: BluetoothDevice? = null
    private var subscribed = false
    private var mtu = 23
    private val mtuByAddress = HashMap<String, Int>()
    private val queue = ArrayDeque<ByteArray>()
    private var sending = false
    private var sentIconId: Int? = null
    private var lastNavKey: String? = null

    private var locationManager: LocationManager? = null
    private var lastPositionJson: String? = null
    private var lastLocation: Location? = null
    private val steadySpeed = SteadySpeed()
    private var foregroundWithLocation = false
    private var lastDataJson: String? = null
    private var lastDataTime = 0L
    private var lastGeocoded: Location? = null
    private var lastStreet = ""
    private var lastCity = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        NavBridge.service = this
        NavBridge.bleStatus = "En attente de l'ESP32…"
        startGattServer()
        startAdvertising()
        // Le GPS ne tourne que quand l'ESP32 est connecté (économie de batterie en attente).
        ContextCompat.registerReceiver(
            this, btStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        main.postDelayed(watchdog, WATCHDOG_MS)
        main.postDelayed(dataTick, 10_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Position autorisée après le démarrage du service : on l'active maintenant.
        if (!foregroundWithLocation && Permissions.locationGranted(this)) {
            startInForeground()
            if (subscribed) startLocation()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(watchdog)
        main.removeCallbacks(dataTick)
        main.removeCallbacks(dataRetry)
        try { unregisterReceiver(btStateReceiver) } catch (_: Exception) {}
        NavBridge.service = null
        NavBridge.bleStatus = "Service arrêté"
        stopAdvertising()
        gattServer?.close()
        locationManager?.removeUpdates(locationListener)
        geoExecutor.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ premier plan

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        // Notification permanente imposée par Android pour un service : la plus discrète possible
        // (aucune icône dans la barre d'état, rangée en bas du volet).
        nm.deleteNotificationChannel(OLD_CHANNEL_ID)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Service en arrière-plan", NotificationManager.IMPORTANCE_MIN)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CONNECTED_ID, "Indicateur connecté", NotificationManager.IMPORTANCE_HIGH)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERT_ID, "Ouverture de Google Maps", NotificationManager.IMPORTANCE_HIGH)
        )
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (Permissions.locationGranted(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification("Fonctionne en arrière-plan"), types)
            foregroundWithLocation = types and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION != 0
        } catch (e: Exception) {
            // Démarrage en arrière-plan (ex. au boot) : la position n'est pas autorisée dans ce cas.
            Log.w(TAG, "Premier plan sans position", e)
            ServiceCompat.startForeground(
                this, NOTIF_ID, buildNotification("Fonctionne en arrière-plan"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, IndicateurActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav)
            .setContentTitle("Indicateur MAPs")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    /** État affiché dans l'appli ; la notification permanente reste fixe et discrète. */
    private fun updateNotification(text: String) {
        NavBridge.bleStatus = text
    }

    /** Seule notification visible : l'ESP32 vient de se connecter, affichée 5 secondes. */
    private fun notifyConnected() {
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, IndicateurActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_CONNECTED_ID)
            .setSmallIcon(R.drawable.ic_nav)
            .setContentTitle("Indicateur connecté")
            .setContentText("L'ESP32 est relié au téléphone.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(5000)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_CONNECTED_ID, n)
    }

    // ------------------------------------------------------------------ BLE

    private fun startGattServer() {
        val manager = getSystemService(BluetoothManager::class.java)
        val server = manager.openGattServer(this, gattCallback) ?: run {
            Log.e(TAG, "Impossible d'ouvrir le serveur GATT")
            return
        }
        val service = BluetoothGattService(Protocol.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val data = BluetoothGattCharacteristic(
            Protocol.DATA_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        data.addDescriptor(
            BluetoothGattDescriptor(
                Protocol.CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        val cmd = BluetoothGattCharacteristic(
            Protocol.CMD_CHAR_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        service.addCharacteristic(data)
        service.addCharacteristic(cmd)
        server.addService(service)
        gattServer = server
        dataChar = data
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            Log.i(TAG, "Annonce BLE démarrée")
        }

        override fun onStartFailure(errorCode: Int) {
            Log.e(TAG, "Échec de l'annonce BLE : $errorCode")
            if (errorCode == ADVERTISE_FAILED_ALREADY_STARTED) return
            if (device == null) updateNotification("Annonce Bluetooth impossible (erreur $errorCode), nouvel essai…")
            advertising = false
            main.postDelayed({ startAdvertising() }, 5000)
        }
    }

    private fun startAdvertising() {
        if (advertising) return
        val adapter = getSystemService(BluetoothManager::class.java).adapter ?: return
        val advertiser = adapter.bluetoothLeAdvertiser ?: run {
            // Bluetooth éteint : on réessaie plus tard
            main.postDelayed({ startAdvertising() }, 5000)
            return
        }
        val settings = AdvertiseSettings.Builder()
            // Annonce économe (environ une par seconde) : l'ESP32 trouve le téléphone en quelques secondes.
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(Protocol.SERVICE_UUID))
            .setIncludeDeviceName(false)
            .build()
        advertiser.startAdvertising(settings, data, advertiseCallback)
        advertising = true
    }

    private fun stopAdvertising() {
        if (!advertising) return
        getSystemService(BluetoothManager::class.java).adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback)
        advertising = false
    }

    private val gattCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(dev: BluetoothDevice, status: Int, newState: Int) {
            main.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    // Pas forcément l'ESP32 : on attend qu'il s'abonne aux notifications.
                    Log.i(TAG, "Appareil connecté : ${dev.address}")
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    mtuByAddress.remove(dev.address)
                    if (dev == device) {
                        Log.i(TAG, "ESP32 déconnecté")
                        forgetDevice()
                        updateNotification("En attente de l'ESP32…")
                        startAdvertising()
                    }
                }
            }
        }

        override fun onMtuChanged(dev: BluetoothDevice, newMtu: Int) {
            main.post {
                mtuByAddress[dev.address] = newMtu
                if (dev == device) mtu = newMtu
            }
        }

        override fun onDescriptorWriteRequest(
            dev: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray
        ) {
            if (responseNeeded) gattServer?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (descriptor.uuid == Protocol.CCCD_UUID) {
                main.post {
                    val enable = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    if (enable) {
                        // C'est l'ESP32 : il remplace un éventuel ancien ESP32 resté « connecté ».
                        Log.i(TAG, "ESP32 abonné : ${dev.address}")
                        if (dev != device) queue.clear()
                        device = dev
                        subscribed = true
                        sending = false
                        mtu = mtuByAddress[dev.address] ?: 23
                        stopAdvertising()
                        val wasConnected = NavBridge.bleStatus == "ESP32 connecté"
                        updateNotification("ESP32 connecté")
                        startLocation()
                        if (!wasConnected) notifyConnected()
                        sendCurrentState()
                    } else if (dev == device) {
                        subscribed = false
                    }
                }
            }
        }

        override fun onDescriptorReadRequest(
            dev: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor
        ) {
            val v = if (subscribed && dev == device) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            gattServer?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, v)
        }

        override fun onCharacteristicReadRequest(
            dev: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic
        ) {
            gattServer?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, ByteArray(0))
        }

        override fun onCharacteristicWriteRequest(
            dev: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray
        ) {
            if (responseNeeded) gattServer?.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            if (characteristic.uuid == Protocol.CMD_CHAR_UUID) {
                val cmd = String(value, Charsets.UTF_8).trim()
                main.post { handleCommand(cmd) }
            }
        }

        override fun onNotificationSent(dev: BluetoothDevice, status: Int) {
            main.post {
                sending = false
                pump()
            }
        }
    }

    private fun forgetDevice() {
        if (otaData != null) otaDone("Échec de la mise à jour : connexion perdue.")
        NavBridge.espBoard = null
        NavBridge.espVersion = null
        stopLocation()
        device = null
        subscribed = false
        queue.clear()
        sending = false
        mtu = 23
    }

    // Bluetooth du téléphone éteint puis rallumé (mode avion, nuit…) : le serveur GATT et l'annonce
    // sont perdus, il faut les recréer.
    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    Log.i(TAG, "Bluetooth éteint")
                    forgetDevice()
                    advertising = false
                    gattServer?.close()
                    gattServer = null
                    updateNotification("Bluetooth du téléphone éteint")
                }
                BluetoothAdapter.STATE_ON -> {
                    Log.i(TAG, "Bluetooth rallumé")
                    if (gattServer == null) startGattServer()
                    advertising = false
                    startAdvertising()
                    updateNotification("En attente de l'ESP32…")
                }
            }
        }
    }

    // Filet de sécurité : sans ESP32 abonné, on relance régulièrement le serveur et l'annonce,
    // au cas où Android les aurait arrêtés sans prévenir.
    private val watchdog = object : Runnable {
        override fun run() {
            val adapter = getSystemService(BluetoothManager::class.java).adapter
            if (device == null && adapter?.isEnabled == true) {
                if (gattServer == null) startGattServer()
                stopAdvertising()
                startAdvertising()
            }
            main.postDelayed(this, WATCHDOG_MS)
        }
    }

    private fun handleCommand(cmd: String) {
        Log.i(TAG, "Commande ESP32 : $cmd")
        when {
            cmd.startsWith(Protocol.CMD_HELLO) -> {
                // « HELLO <taille icône> [<carte> <version>] » : les anciens firmwares n'envoient que la taille.
                val parts = cmd.split(' ').filter { it.isNotEmpty() }
                parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 32..512 }?.let { NavBridge.iconSize = it }
                NavBridge.espBoard = parts.getOrNull(2)
                NavBridge.espVersion = parts.getOrNull(3)
                sendCurrentState()
            }
            cmd == Protocol.CMD_OPEN_MAPS -> if (NavBridge.lastNav == null) openGoogleMaps()
            cmd.startsWith(Protocol.CMD_OTA_ACK) -> onOtaAck(cmd.substringAfter(' ', "").trim().toIntOrNull() ?: 0)
            cmd == Protocol.CMD_OTA_OK -> {
                otaDone("Mise à jour réussie, l'indicateur redémarre.")
                // L'ESP32 redémarre : il annoncera sa nouvelle version en se reconnectant.
                NavBridge.espVersion = null
            }
            cmd.startsWith(Protocol.CMD_OTA_ERR) -> otaDone("Échec de la mise à jour : ${cmd.substringAfter(' ', "?")}")
        }
    }

    // ------------------------------------------------------------------ mise à jour du firmware

    private var otaData: ByteArray? = null
    private val otaTimeout = Runnable { otaDone("Échec de la mise à jour : l'indicateur ne répond plus.") }

    /**
     * Envoie un nouveau firmware (application seule) à l'ESP32 connecté ; false si impossible maintenant.
     * À appeler depuis le fil principal.
     */
    fun startOta(firmware: ByteArray): Boolean {
        if (device == null || !subscribed || otaData != null) return false
        otaData = firmware
        NavBridge.otaProgress = 0
        NavBridge.otaStatus = ""
        val size = firmware.size
        val begin = byteArrayOf(size.toByte(), (size shr 8).toByte(), (size shr 16).toByte(), (size shr 24).toByte())
        sendMessage(Protocol.MSG_OTA_BEGIN, begin)
        main.removeCallbacks(otaTimeout)
        main.postDelayed(otaTimeout, OTA_TIMEOUT_MS)
        return true
    }

    /** L'ESP32 a écrit `received` octets : morceau suivant, ou fin. */
    private fun onOtaAck(received: Int) {
        val data = otaData ?: return
        main.removeCallbacks(otaTimeout)
        main.postDelayed(otaTimeout, OTA_TIMEOUT_MS)
        NavBridge.otaProgress = (received.toLong() * 100 / data.size).toInt()
        if (received >= data.size) {
            sendMessage(Protocol.MSG_OTA_END, ByteArray(0))
        } else {
            sendMessage(Protocol.MSG_OTA_DATA, data.copyOfRange(received, minOf(data.size, received + Protocol.OTA_CHUNK)))
        }
    }

    private fun otaDone(status: String) {
        Log.i(TAG, status)
        main.removeCallbacks(otaTimeout)
        otaData = null
        NavBridge.otaProgress = -1
        NavBridge.otaStatus = status
    }

    // ------------------------------------------------------------------ envoi

    /** Découpe un message en notifications : 1 octet d'en-tête + données. */
    private fun sendMessage(type: Int, payload: ByteArray) {
        val chunk = minOf(mtu - 3, 512) - 1
        var off = 0
        do {
            val len = minOf(chunk, payload.size - off)
            var hdr = 0
            if (off == 0) hdr = hdr or Protocol.FRAME_START or type
            if (off + len >= payload.size) hdr = hdr or Protocol.FRAME_END
            val frame = ByteArray(len + 1)
            frame[0] = hdr.toByte()
            System.arraycopy(payload, off, frame, 1, len)
            queue.addLast(frame)
            off += len
        } while (off < payload.size)
        pump()
    }

    private fun pump() {
        if (sending || !subscribed) return
        val dev = device ?: return
        val ch = dataChar ?: return
        val server = gattServer ?: return
        val frame = queue.removeFirstOrNull() ?: return
        sending = true
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            server.notifyCharacteristicChanged(dev, ch, false, frame) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.value = frame
            @Suppress("DEPRECATION")
            server.notifyCharacteristicChanged(dev, ch, false)
        }
        if (!ok) {
            // pile Bluetooth occupée : on retente un peu plus tard
            queue.addFirst(frame)
            sending = false
            main.postDelayed({ pump() }, 20)
        }
    }

    private fun sendCurrentState() {
        sentIconId = null
        sentThenId = null
        sentLanesId = null
        lastNavKey = null
        val nav = NavBridge.lastNav
        if (nav != null) sendNavNow(nav) else lastPositionJson?.let {
            sendMessage(Protocol.MSG_POSITION, it.toByteArray(Charsets.UTF_8))
        }
        lastDataJson = null
        sendDataNow()
        sendThenNow()
    }

    // ------------------------------------------------------------------ « puis »

    private var sentThenId: Int? = null
    private var sentLanesId: Int? = null

    fun sendThen() = main.post { sendThenNow() }

    /** Flèche « puis » et flèches de voies lues à l'écran de Maps (service d'accessibilité). */
    private fun sendThenNow() {
        if (device == null || !subscribed) return
        val nav = NavBridge.lastNav != null
        val then = NavBridge.thenBitmap.takeIf { nav && NavBridge.thenText.isNotEmpty() }
            ?.let { IconEncoder.encode(it, NavBridge.iconSize) }
        if ((then?.id ?: 0) != sentThenId) {
            sentThenId = then?.id ?: 0
            sendMessage(Protocol.MSG_THEN, then?.toPayload() ?: ByteArray(0))
        }
        val lanes = NavBridge.lanesBitmap.takeIf { nav }?.let { IconEncoder.encode(it, NavBridge.iconSize) }
        if ((lanes?.id ?: 0) != sentLanesId) {
            sentLanesId = lanes?.id ?: 0
            sendMessage(Protocol.MSG_LANES, lanes?.toPayload() ?: ByteArray(0))
        }
    }

    fun sendData() = main.post { sendDataNow() }

    /**
     * Écrans « data » de l'ESP32 : trajet Google Maps (arrivée, temps et distance restants,
     * instruction, textes de la notification) + vitesse, rue, coordonnées et heure du téléphone.
     */
    private fun sendDataNow() {
        if (device == null || !subscribed) return
        val now = System.currentTimeMillis()
        val info = NavBridge.mapsInfo
        val loc = lastLocation
        val json = JSONObject()
            .put("nav", info != null)
            .put("instr", info?.instruction.orEmpty().take(150))
            .put("eta", info?.eta.orEmpty())
            .put("left_t", info?.leftTime.orEmpty())
            .put("left_d", info?.leftDist.orEmpty())
            .put("lines", org.json.JSONArray((info?.lines ?: emptyList()).take(4).map { it.take(90) }))
            .put("time", java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date(now)))
            .put("speed", if (loc != null && loc.hasSpeed() && now - loc.time < 10_000) Math.round(loc.speed * 3.6f) else -1)
            .put("vref", Math.round(steadySpeed.reference))  // dernière vitesse constante, -1 si aucune
            .put("street", lastStreet)
            .put("city", lastCity)
            .put("fix", loc != null)
            .put("lat", loc?.latitude ?: 0.0)
            .put("lon", loc?.longitude ?: 0.0)
            .put("alt", if (loc != null && loc.hasAltitude()) Math.round(loc.altitude) else -9999)
            .put("acc", if (loc != null && loc.hasAccuracy()) Math.round(loc.accuracy) else -1)
            .toString()
        if (json == lastDataJson) return
        // au plus un envoi par seconde : le guidage reste prioritaire
        if (now - lastDataTime < 1000) {
            main.removeCallbacks(dataRetry)
            main.postDelayed(dataRetry, 1000 - (now - lastDataTime))
            return
        }
        lastDataJson = json
        lastDataTime = now
        sendMessage(Protocol.MSG_DATA, json.toByteArray(Charsets.UTF_8))
    }

    private val dataRetry = Runnable { sendDataNow() }

    // Met à jour l'heure affichée même quand rien ne bouge.
    private val dataTick = object : Runnable {
        override fun run() {
            sendDataNow()
            main.postDelayed(this, 10_000)
        }
    }

    fun sendNav(update: NavUpdate) = main.post { sendNavNow(update) }

    private fun sendNavNow(update: NavUpdate) {
        if (device == null || !subscribed) return
        // Le « puis » n'est lu que quand Maps est à l'écran : sans lecture récente, on l'efface.
        if (SystemClock.elapsedRealtime() - NavBridge.screenSeen > 15_000) {
            NavBridge.thenText = ""
            NavBridge.thenBitmap = null
            NavBridge.lanesBitmap = null
        }
        sendThenNow()
        var icon = update.icon
        // Icône préparée pour une autre taille d'écran : on la refait à la taille demandée.
        if (icon != null && maxOf(icon.width, icon.height) > NavBridge.iconSize) {
            icon = NavBridge.lastIconBitmap?.let { IconEncoder.encode(it, NavBridge.iconSize) }
        }
        if (icon != null && icon.id != sentIconId) {
            sendMessage(Protocol.MSG_ICON, icon.toPayload())
            sentIconId = icon.id
        }
        val key = "${update.dist}|${update.unit}|${icon?.id}|${update.exit}|${update.road}"
        if (key == lastNavKey) return
        lastNavKey = key
        val json = JSONObject()
            .put("dist", update.dist)
            .put("unit", update.unit)
            .put("m", update.meters)
            .put("icon", icon?.id ?: 0)
            .put("exit", update.exit)
            .put("road", update.road)
        sendMessage(Protocol.MSG_NAV, json.toString().toByteArray(Charsets.UTF_8))
    }

    fun sendNavEnd() = main.post {
        lastNavKey = null
        if (device != null && subscribed) {
            sendMessage(Protocol.MSG_NAV_END, ByteArray(0))
            NavBridge.thenText = ""
            NavBridge.thenBitmap = null
            NavBridge.lanesBitmap = null
            sendThenNow()
            lastPositionJson?.let { sendMessage(Protocol.MSG_POSITION, it.toByteArray(Charsets.UTF_8)) }
        }
        sendDataNow()
    }

    // ------------------------------------------------------------------ Google Maps

    private fun openGoogleMaps() {
        val intent = packageManager.getLaunchIntentForPackage(Protocol.MAPS_PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: run {
                Log.w(TAG, "Google Maps n'est pas installé")
                return
            }
        // Avec l'autorisation « superposition », Android autorise l'ouverture depuis l'arrière-plan.
        if (Settings.canDrawOverlays(this)) {
            try {
                startActivity(intent)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Ouverture directe refusée", e)
            }
        }
        // Sinon : notification à toucher pour ouvrir Maps.
        val pi = PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL_ALERT_ID)
            .setSmallIcon(R.drawable.ic_nav)
            .setContentTitle("L'indicateur demande Google Maps")
            .setContentText("Touchez pour ouvrir Google Maps")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_MAPS_ID, n)
    }

    // ------------------------------------------------------------------ position

    private val locationListener = LocationListener { loc -> onLocation(loc) }

    private fun startLocation() {
        if (locationManager != null || !Permissions.locationGranted(this)) return
        val lm = getSystemService(LocationManager::class.java)
        locationManager = lm
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            if (lm.isProviderEnabled(provider)) {
                lm.requestLocationUpdates(provider, 1000L, 0f, locationListener, Looper.getMainLooper())
                lm.getLastKnownLocation(provider)?.let { onLocation(it) }
            }
        }
        if (lastPositionJson == null) lastPositionJson = JSONObject().put("fix", false).toString()
    }

    private fun stopLocation() {
        locationManager?.removeUpdates(locationListener)
        locationManager = null
    }

    private fun onLocation(loc: Location) {
        // On garde la position GPS de préférence à celle du réseau, moins précise.
        val prevLoc = lastLocation
        if (prevLoc == null || loc.provider == LocationManager.GPS_PROVIDER ||
            prevLoc.provider != LocationManager.GPS_PROVIDER || loc.time - prevLoc.time > 5000
        ) {
            lastLocation = loc
            if (loc.hasSpeed()) steadySpeed.add(loc.time, loc.speed * 3.6f)
        }
        sendDataNow()
        val prev = lastGeocoded
        if (prev == null || prev.distanceTo(loc) > 25 || loc.time - prev.time > 30_000) {
            lastGeocoded = loc
            geoExecutor.execute { geocode(loc) }
        }
        publishPosition(loc)
    }

    private fun geocode(loc: Location) {
        if (!Geocoder.isPresent()) return
        try {
            @Suppress("DEPRECATION")
            val a = Geocoder(this, Locale.getDefault()).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                ?: return
            val street = listOfNotNull(a.subThoroughfare, a.thoroughfare).joinToString(" ")
            val city = a.locality ?: a.subAdminArea ?: ""
            main.post {
                lastStreet = street
                lastCity = city
                publishPosition(loc)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Géocodage impossible", e)
        }
    }

    private fun publishPosition(loc: Location) {
        val json = JSONObject()
            .put("fix", true)
            .put("street", lastStreet)
            .put("city", lastCity)
            .put("lat", loc.latitude)
            .put("lon", loc.longitude)
            .toString()
        if (json == lastPositionJson) return
        lastPositionJson = json
        if (device != null && subscribed && NavBridge.lastNav == null) {
            sendMessage(Protocol.MSG_POSITION, json.toByteArray(Charsets.UTF_8))
        }
    }

    companion object {
        private const val TAG = "NavBleService"
        private const val OLD_CHANNEL_ID = "service"
        private const val CHANNEL_ID = "service_discret"
        private const val CHANNEL_CONNECTED_ID = "connexion"
        private const val CHANNEL_ALERT_ID = "maps"
        private const val NOTIF_ID = 1
        private const val NOTIF_MAPS_ID = 2
        private const val NOTIF_CONNECTED_ID = 3
        private const val WATCHDOG_MS = 30_000L
        private const val OTA_TIMEOUT_MS = 20_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, NavBleService::class.java))
        }
    }
}
