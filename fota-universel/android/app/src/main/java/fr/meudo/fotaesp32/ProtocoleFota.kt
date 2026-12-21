package fr.meudo.fotaesp32

import org.json.JSONObject
import java.util.UUID

/** Contrat commun avec la bibliothèque FotaUniverselle (fota_protocole.h). */
object ProtocoleFota {
    val SERVICE: UUID = UUID.fromString("f0710001-9dc1-4194-bad2-2b90a6f18a99")
    val INFO: UUID = UUID.fromString("f0710002-9dc1-4194-bad2-2b90a6f18a99")
    val ORDRE: UUID = UUID.fromString("f0710003-9dc1-4194-bad2-2b90a6f18a99")
    val DONNEES: UUID = UUID.fromString("f0710004-9dc1-4194-bad2-2b90a6f18a99")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    const val SERVICE_MDNS = "_fotaesp32._tcp."
    const val PORT_HTTP = 8032
}

/** Description de l'appareil (caractéristique INFO ou GET /fota/info). */
data class InfoAppareil(
    val nom: String,
    val projet: String,
    val version: String,
    val date: String,
    val puce: String,
    val puceId: Int,
    val flash: Long,
    val taille: Long,
    val libre: Long,
    val mac: String,
    val cleDemandee: Boolean,
    val wifi: Boolean,
    val ip: String,
    val port: Int,
) {
    companion object {
        fun depuisJson(texte: String): InfoAppareil {
            val j = JSONObject(texte)
            return InfoAppareil(
                nom = j.optString("nom", "?"),
                projet = j.optString("projet", "?"),
                version = j.optString("version", "?"),
                date = j.optString("date", ""),
                puce = j.optString("puce", "?"),
                puceId = j.optInt("puce_id", -1),
                flash = j.optLong("flash", 0),
                taille = j.optLong("taille", 0),
                libre = j.optLong("libre", 0),
                mac = j.optString("mac", ""),
                cleDemandee = j.optBoolean("cle", true),
                wifi = j.optBoolean("wifi", false),
                ip = j.optString("ip", ""),
                port = j.optInt("port", ProtocoleFota.PORT_HTTP),
            )
        }
    }
}

/** Un ESP32 trouvé, par Bluetooth ou sur le réseau Wi-Fi de la box. */
data class Appareil(
    val nom: String,
    /** Adresse Bluetooth, ou null si trouvé sur la box. */
    val adresseBle: String? = null,
    /** Adresse IP sur la box, ou null si trouvé en Bluetooth. */
    val hote: String? = null,
    val port: Int = ProtocoleFota.PORT_HTTP,
    val rssi: Int? = null,
    val version: String? = null,
    val puce: String? = null,
) {
    val identifiant: String get() = adresseBle?.let { "ble:$it" } ?: "ip:$hote:$port"
    val parBluetooth: Boolean get() = adresseBle != null
}
