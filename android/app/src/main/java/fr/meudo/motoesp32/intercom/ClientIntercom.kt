package fr.meudo.motoesp32.intercom

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID

/** Protocole de l'intercom : voir include/appli.h du dépôt ESP32-Intercom-Moto (étape 3). */
object ProtocoleIntercom {
    val SERVICE: UUID = UUID.fromString("1c0e0001-6b7a-4c1e-9f3d-2a5b8c7d9e01")
    val ETAT: UUID = UUID.fromString("1c0e0002-6b7a-4c1e-9f3d-2a5b8c7d9e01")
    val ORDRE: UUID = UUID.fromString("1c0e0003-6b7a-4c1e-9f3d-2a5b8c7d9e01")
    val REPONSE: UUID = UUID.fromString("1c0e0004-6b7a-4c1e-9f3d-2a5b8c7d9e01")
}

data class IntercomTrouve(val adresse: String, val nom: String, val rssi: Int)

data class EtatIntercom(
    val nom: String = "", val version: String = "",
    val volume: Int = 0, val microActif: Boolean = true, val niveauMicro: Int = 0,
    val enEmission: Boolean = false, val lAutreParle: Boolean = false,
    val telephoneConnecte: Boolean = false, val musiqueEnLecture: Boolean = false,
    val envoyes: Long = 0, val recus: Long = 0, val perdus: Long = 0,
    val seuil: Int = 500, val gain: Int = 4, val baisse: Int = 20, val groupe: Int = 42, val canal: Int = 1,
    val memoireLibre: Long = 0,
) {
    companion object {
        fun depuis(json: String): EtatIntercom? = try {
            val j = JSONObject(json)
            EtatIntercom(
                nom = j.optString("n"), version = j.optString("fw"),
                volume = j.optInt("vol"), microActif = j.optInt("mic", 1) == 1, niveauMicro = j.optInt("niv"),
                enEmission = j.optInt("em") == 1, lAutreParle = j.optInt("voix") == 1,
                telephoneConnecte = j.optInt("tel") == 1, musiqueEnLecture = j.optInt("lec") == 1,
                envoyes = j.optLong("env"), recus = j.optLong("rec"), perdus = j.optLong("per"),
                seuil = j.optInt("seuil", 500), gain = j.optInt("gain", 4), baisse = j.optInt("baisse", 20),
                groupe = j.optInt("grp", 42), canal = j.optInt("canal", 1), memoireLibre = j.optLong("ram"),
            )
        } catch (e: Exception) { null }
    }
}

/**
 * Client Bluetooth LE de l'intercom. Volontairement sobre : l'appli LIT l'état une fois par seconde
 * (aucune notification poussée, donc rien ne s'accumule si la liaison ralentit), et n'a jamais plus
 * d'une opération Bluetooth en cours à la fois (file d'attente simple). La musique (Bluetooth classique)
 * et l'intercom (ESP-NOW) gardent ainsi presque toute l'antenne.
 */
@SuppressLint("MissingPermission")   // autorisations Bluetooth demandées par MainActivity
class ClientIntercom(private val context: Context, private val portee: CoroutineScope) {

    sealed class Liaison {
        data object Deconnecte : Liaison()
        data object Recherche : Liaison()
        data class Connexion(val etape: String) : Liaison()
        data object Connecte : Liaison()
        data class Erreur(val message: String) : Liaison()
    }

    private val adaptateur = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val _liaison = MutableStateFlow<Liaison>(Liaison.Deconnecte)
    val liaison: StateFlow<Liaison> = _liaison
    private val _trouves = MutableStateFlow<List<IntercomTrouve>>(emptyList())
    val trouves: StateFlow<List<IntercomTrouve>> = _trouves
    private val _etat = MutableStateFlow<EtatIntercom?>(null)
    val etat: StateFlow<EtatIntercom?> = _etat
    private val _reponse = MutableStateFlow("")
    val reponse: StateFlow<String> = _reponse

    private var gatt: BluetoothGatt? = null
    private var lecture: Job? = null
    private var occupe = false                       // une opération GATT en cours
    private val enAttente = ArrayDeque<String>()     // ordres à écrire

    val bluetoothActif: Boolean get() = adaptateur?.isEnabled == true

    // ───────────── Recherche ─────────────

    private val rappelRecherche = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val nom = result.scanRecord?.deviceName ?: result.device.name ?: "Intercom"
            val nouveau = IntercomTrouve(result.device.address, nom, result.rssi)
            _trouves.value = (_trouves.value.filter { it.adresse != nouveau.adresse } + nouveau).sortedByDescending { it.rssi }
        }
        override fun onScanFailed(errorCode: Int) { _liaison.value = Liaison.Erreur("Recherche impossible (erreur $errorCode)") }
    }

    fun rechercher() {
        val scanner = adaptateur?.bluetoothLeScanner ?: run { _liaison.value = Liaison.Erreur("Bluetooth éteint"); return }
        _trouves.value = emptyList()
        _liaison.value = Liaison.Recherche
        val filtre = ScanFilter.Builder().setServiceUuid(ParcelUuid(ProtocoleIntercom.SERVICE)).build()
        val reglages = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try { scanner.startScan(listOf(filtre), reglages, rappelRecherche) } catch (e: Exception) {
            _liaison.value = Liaison.Erreur("Recherche impossible : ${e.message}")
            return
        }
        portee.launch { delay(15_000); arreterRecherche() }
    }

    fun arreterRecherche() {
        try { adaptateur?.bluetoothLeScanner?.stopScan(rappelRecherche) } catch (_: Exception) { }
        if (_liaison.value == Liaison.Recherche) _liaison.value = Liaison.Deconnecte
    }

    // ───────────── Connexion ─────────────

    fun connecter(adresse: String) {
        arreterRecherche()
        fermer()
        val appareil: BluetoothDevice = adaptateur?.getRemoteDevice(adresse) ?: return
        _liaison.value = Liaison.Connexion("Connexion à l'intercom…")
        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            appareil.connectGatt(context, false, rappelGatt, android.bluetooth.BluetoothDevice.TRANSPORT_LE)
        } else appareil.connectGatt(context, false, rappelGatt)
    }

    fun deconnecter() {
        fermer()
        _liaison.value = Liaison.Deconnecte
    }

    private fun fermer() {
        lecture?.cancel(); lecture = null
        synchronized(enAttente) { enAttente.clear(); occupe = false }
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) { }
        gatt = null
        _etat.value = null
    }

    fun envoyer(ordre: String) {
        synchronized(enAttente) { enAttente.addLast(ordre) }
        suivante()
    }

    // ───────────── File d'opérations : une seule à la fois ─────────────

    private fun suivante() {
        val g = gatt ?: return
        val service = g.getService(ProtocoleIntercom.SERVICE) ?: return
        synchronized(enAttente) {
            if (occupe) return
            val ordre = enAttente.removeFirstOrNull()
            if (ordre != null) {
                val c = service.getCharacteristic(ProtocoleIntercom.ORDRE) ?: return
                occupe = ecrire(g, c, ordre.toByteArray())
                if (!occupe) enAttente.addFirst(ordre)
                return
            }
        }
    }

    private fun lireEtat() {
        val g = gatt ?: return
        val c = g.getService(ProtocoleIntercom.SERVICE)?.getCharacteristic(ProtocoleIntercom.ETAT) ?: return
        synchronized(enAttente) {
            if (occupe) return          // on relira à la prochaine seconde
            occupe = g.readCharacteristic(c)
        }
    }

    private fun lireReponse() {
        val g = gatt ?: return
        val c = g.getService(ProtocoleIntercom.SERVICE)?.getCharacteristic(ProtocoleIntercom.REPONSE) ?: return
        synchronized(enAttente) { if (!occupe) occupe = g.readCharacteristic(c) }
    }

    @Suppress("DEPRECATION")
    private fun ecrire(g: BluetoothGatt, c: BluetoothGattCharacteristic, valeur: ByteArray): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, valeur, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
        } else {
            c.value = valeur
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            g.writeCharacteristic(c)
        }

    private val rappelGatt = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g != gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                _liaison.value = Liaison.Connexion("Lecture des services…")
                g.requestMtu(247)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                fermer()
                _liaison.value = Liaison.Erreur("Liaison perdue avec l'intercom (code $status)")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { g.discoverServices() }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g.getService(ProtocoleIntercom.SERVICE) == null) {
                _liaison.value = Liaison.Erreur("Ce n'est pas un intercom à jour (service absent)")
                return
            }
            _liaison.value = Liaison.Connecte
            lecture = portee.launch {
                while (true) {
                    lireEtat()
                    delay(1000)
                }
            }
        }

        @Deprecated("Android 12 et moins")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            lu(c.uuid, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            lu(c.uuid, value, status)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            synchronized(enAttente) { occupe = false }
            if (status != BluetoothGatt.GATT_SUCCESS) _reponse.value = "Ordre refusé (code $status)"
            lireReponse()
        }
    }

    private fun lu(uuid: UUID, valeur: ByteArray, status: Int) {
        synchronized(enAttente) { occupe = false }
        if (status == BluetoothGatt.GATT_SUCCESS) {
            val texte = String(valeur, Charsets.UTF_8)
            when (uuid) {
                ProtocoleIntercom.ETAT -> EtatIntercom.depuis(texte)?.let { _etat.value = it }
                ProtocoleIntercom.REPONSE -> _reponse.value = texte
            }
        }
        suivante()
    }
}
