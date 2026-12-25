package fr.meudo.fotaesp32.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import fr.meudo.fotaesp32.Appareil
import fr.meudo.fotaesp32.InfoAppareil
import fr.meudo.fotaesp32.ProtocoleFota
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

fun adaptateurBluetooth(context: Context): BluetoothAdapter? =
    context.getSystemService(BluetoothManager::class.java)?.adapter

/** Recherche des ESP32 qui ont le service de mise à jour FOTA (le même UUID pour tous les projets). */
@SuppressLint("MissingPermission")   // permissions demandées par MainActivity
class ScannerBle(private val context: Context) {

    private var rappel: ScanCallback? = null

    fun demarrer(surTrouve: (Appareil) -> Unit): String? {
        val adaptateur = adaptateurBluetooth(context) ?: return "Ce téléphone n'a pas de Bluetooth."
        if (!adaptateur.isEnabled) return "Le Bluetooth du téléphone est éteint."
        val scanner = adaptateur.bluetoothLeScanner ?: return "Bluetooth indisponible."
        arreter()
        val r = object : ScanCallback() {
            override fun onScanResult(type: Int, resultat: ScanResult) {
                val nom = resultat.scanRecord?.deviceName ?: resultat.device.name ?: "ESP32"
                surTrouve(Appareil(nom = nom, adresseBle = resultat.device.address, rssi = resultat.rssi))
            }
        }
        rappel = r
        val filtres = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(ProtocoleFota.SERVICE)).build())
        val reglages = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        return runCatching { scanner.startScan(filtres, reglages, r); null }.getOrElse { "Recherche impossible : ${it.message}" }
    }

    fun arreter() {
        val r = rappel ?: return
        rappel = null
        runCatching { adaptateurBluetooth(context)?.bluetoothLeScanner?.stopScan(r) }
    }
}

/**
 * Liaison Bluetooth avec un ESP32 : une opération à la fois (la pile Bluetooth d'Android ne supporte pas mieux).
 * Toutes les fonctions sont à appeler depuis une même coroutine.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")   // anciennes fonctions GATT : elles marchent sur toutes les versions d'Android
class SessionBle(private val context: Context, private val adresse: String) {

    private var gatt: BluetoothGatt? = null
    private var attente: CompletableDeferred<Pair<Int, ByteArray?>>? = null
    private val reponses = Channel<String>(Channel.UNLIMITED)
    private var carInfo: BluetoothGattCharacteristic? = null
    private var carOrdre: BluetoothGattCharacteristic? = null
    private var carDonnees: BluetoothGattCharacteristic? = null

    @Volatile var connecte = false
        private set
    var mtu = 23
        private set

    private val rappel = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, nouvelEtat: Int) {
            if (nouvelEtat == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                terminer(BluetoothGatt.GATT_SUCCESS)
            } else if (nouvelEtat == BluetoothProfile.STATE_DISCONNECTED) {
                connecte = false
                terminer(if (status == BluetoothGatt.GATT_SUCCESS) -1 else status)
                reponses.trySend("ERR liaison Bluetooth perdue")
            }
        }
        override fun onMtuChanged(g: BluetoothGatt, nouveau: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) mtu = nouveau
            terminer(status)
        }
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = terminer(status)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = terminer(status)
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = terminer(status)
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, valeur: ByteArray, status: Int) =
            terminer(status, valeur)
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            terminer(status, c.value)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, valeur: ByteArray) =
            notification(c, valeur)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) =
            notification(c, c.value)
    }

    private fun notification(c: BluetoothGattCharacteristic, valeur: ByteArray?) {
        if (c.uuid == ProtocoleFota.ORDRE && valeur != null) reponses.trySend(String(valeur, Charsets.UTF_8))
    }

    private fun terminer(status: Int, valeur: ByteArray? = null) {
        attente?.complete(status to valeur)
    }

    private suspend fun operation(delaiMs: Long, nom: String, lancer: () -> Boolean): ByteArray? {
        val d = CompletableDeferred<Pair<Int, ByteArray?>>()
        attente = d
        var lance = false
        for (essai in 0 until 20) {   // pile Bluetooth encore occupée : on réessaie un peu
            lance = lancer()
            if (lance) break
            delay(10)
        }
        if (!lance) throw IOException("$nom refusé par le téléphone")
        val r = withTimeoutOrNull(delaiMs) { d.await() } ?: throw IOException("pas de réponse de l'ESP32 ($nom)")
        if (r.first != BluetoothGatt.GATT_SUCCESS) {
            throw IOException(if (r.first == -1) "l'ESP32 a coupé la liaison ($nom)" else "échec Bluetooth ${r.first} ($nom)")
        }
        return r.second
    }

    /** Connexion, MTU, découverte du service FOTA, abonnement aux réponses. Trois essais (erreur 133 fréquente). */
    suspend fun connecter() {
        val appareil: BluetoothDevice = adaptateurBluetooth(context)?.getRemoteDevice(adresse)
            ?: throw IOException("Bluetooth indisponible")
        var derniere: Exception? = null
        for (essai in 1..3) {
            try {
                operation(15_000, "connexion") {
                    gatt = appareil.connectGatt(context, false, rappel, BluetoothDevice.TRANSPORT_LE)
                    gatt != null
                }
                connecte = true
                derniere = null
                break
            } catch (e: Exception) {
                derniere = e
                fermerGatt()
                delay(600L * essai)
            }
        }
        derniere?.let { throw IOException("connexion impossible : ${it.message}") }
        val g = gatt!!
        runCatching { operation(5_000, "MTU") { g.requestMtu(517) } }
        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        operation(10_000, "découverte des services") { g.discoverServices() }
        val service = g.getService(ProtocoleFota.SERVICE)
            ?: throw IOException("cet appareil n'a pas le service de mise à jour (bibliothèque FotaUniverselle absente)")
        carInfo = service.getCharacteristic(ProtocoleFota.INFO)
        carOrdre = service.getCharacteristic(ProtocoleFota.ORDRE)
        carDonnees = service.getCharacteristic(ProtocoleFota.DONNEES)
        val ordre = carOrdre ?: throw IOException("service incomplet")
        if (carInfo == null || carDonnees == null) throw IOException("service incomplet")
        g.setCharacteristicNotification(ordre, true)
        val cccd = ordre.getDescriptor(ProtocoleFota.CCCD) ?: throw IOException("notifications indisponibles")
        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        operation(5_000, "abonnement") { g.writeDescriptor(cccd) }
    }

    suspend fun lireInfo(): InfoAppareil {
        val g = gatt ?: throw IOException("non connecté")
        val c = carInfo ?: throw IOException("non connecté")
        val octets = operation(5_000, "lecture") { g.readCharacteristic(c) } ?: ByteArray(0)
        return InfoAppareil.depuisJson(String(octets, Charsets.UTF_8))
    }

    private suspend fun ecrire(c: BluetoothGattCharacteristic, valeur: ByteArray) {
        val g = gatt ?: throw IOException("ESP32 déconnecté")
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT   // avec réponse = contrôle de flux
        c.value = valeur
        operation(8_000, "écriture") { g.writeCharacteristic(c) }
    }

    /** Envoie un ordre texte et attend la réponse de l'ESP32. */
    suspend fun ordre(texte: String, delaiMs: Long = 15_000): String {
        while (reponses.tryReceive().isSuccess) { /* vide les anciennes réponses */ }
        ecrire(carOrdre ?: throw IOException("non connecté"), texte.toByteArray(Charsets.UTF_8))
        return withTimeoutOrNull(delaiMs) { reponses.receive() } ?: throw IOException("pas de réponse de l'ESP32")
    }

    /** Envoie le firmware par Bluetooth. Renvoie quand l'ESP32 a vérifié l'image (il redémarre ensuite). */
    suspend fun envoyerFirmware(octets: ByteArray, md5: String, cle: String, progression: (Long) -> Unit) {
        val r = ordre("BEGIN ${octets.size} $md5 ${cle.ifEmpty { "-" }}")
        if (r != "OK") throw IOException(refus(r))
        val morceau = (mtu - 3).coerceIn(20, 512)
        val c = carDonnees ?: throw IOException("non connecté")
        var position = 0
        try {
            while (position < octets.size) {
                val n = minOf(morceau, octets.size - position)
                ecrire(c, octets.copyOfRange(position, position + n))
                position += n
                reponses.tryReceive().getOrNull()?.let { if (it.startsWith("ERR")) throw IOException(refus(it)) }
                progression(position.toLong())
            }
        } catch (e: IOException) {
            runCatching { if (connecte) ordre("ABORT", 3_000) }
            throw e
        }
        val fin = ordre("END", 30_000)
        if (fin != "DONE") throw IOException(refus(fin))
    }

    fun fermer() {
        connecte = false
        fermerGatt()
    }

    private fun fermerGatt() {
        val g = gatt ?: return
        gatt = null
        runCatching { g.disconnect() }
        runCatching { g.close() }
    }

    companion object {
        fun refus(reponse: String): String =
            "l'ESP32 a refusé : " + (if (reponse.startsWith("ERR ")) reponse.substring(4) else reponse)
    }
}
