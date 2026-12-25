package fr.meudo.fotaesp32.firmware

import java.security.MessageDigest

/** Ce que l'appli a lu dans un fichier .bin avant de l'envoyer. */
data class AnalyseFirmware(
    val taille: Long,
    val md5: String,
    /** Identifiant de puce de l'en-tête (octets 12-13), -1 si illisible. */
    val puceId: Int,
    val puce: String,
    /** Nom, version et date écrits par FOTA_IDENTITE (null si le firmware n'utilise pas la bibliothèque). */
    val projet: String?,
    val version: String?,
    val date: String?,
    /** Description ESP-IDF (esp_app_desc_t) : utile surtout pour les projets ESP-IDF. */
    val idfProjet: String,
    val idfVersion: String,
    /** Raison qui interdit l'envoi, ou null si le fichier est une image d'application valide. */
    val probleme: String?,
)

object Firmware {

    private const val MAGIQUE_IMAGE = 0xE9
    private const val MAGIQUE_DESCRIPTION = 0xABCD5432L
    private val MARQUEUR = "@FOTA1@".toByteArray(Charsets.US_ASCII)

    fun nomDeLaPuce(id: Int): String = when (id) {
        0 -> "ESP32"
        2 -> "ESP32-S2"
        5 -> "ESP32-C3"
        9 -> "ESP32-S3"
        12 -> "ESP32-C2"
        13 -> "ESP32-C6"
        16 -> "ESP32-H2"
        18 -> "ESP32-P4"
        20 -> "ESP32-C61"
        23 -> "ESP32-C5"
        else -> "puce inconnue ($id)"
    }

    fun analyser(o: ByteArray): AnalyseFirmware {
        val md5 = MessageDigest.getInstance("MD5").digest(o).joinToString("") { "%02x".format(it) }
        var probleme: String? = null
        var puceId = -1
        var idfProjet = ""
        var idfVersion = ""

        when {
            o.isEmpty() -> probleme = "Fichier vide."
            (o[0].toInt() and 0xFF) != MAGIQUE_IMAGE ->
                probleme = "Ce fichier n'est pas un firmware ESP32 (il doit commencer par l'octet 0xE9)."
            o.size < 256 -> probleme = "Fichier trop court pour être un firmware."
            else -> {
                puceId = u16(o, 12)
                if (u32(o, 32) != MAGIQUE_DESCRIPTION) {
                    // Un bootloader en tête : image complète faite pour l'USB (adresse 0x0).
                    probleme = "C'est une image complète pour l'USB (bootloader en tête, à écrire à l'adresse 0x0). " +
                        "Envoie firmware.bin, celui du dossier .pio/build/<carte>/."
                } else {
                    idfVersion = texte(o, 48, 32)
                    idfProjet = texte(o, 80, 32)
                }
            }
        }

        val identite = lireIdentite(o)
        return AnalyseFirmware(
            taille = o.size.toLong(),
            md5 = md5,
            puceId = puceId,
            puce = if (puceId >= 0) nomDeLaPuce(puceId) else "?",
            projet = identite?.getOrNull(0),
            version = identite?.getOrNull(1),
            date = identite?.getOrNull(2),
            idfProjet = idfProjet,
            idfVersion = idfVersion,
            probleme = probleme,
        )
    }

    /** Cherche « @FOTA1@nom|version|date@ » (écrit par FOTA_IDENTITE). */
    fun lireIdentite(o: ByteArray): List<String>? {
        var depart = 0
        while (true) {
            val i = chercher(o, MARQUEUR, depart)
            if (i < 0) return null
            var fin = i + MARQUEUR.size
            while (fin < o.size && fin - i < 200 && o[fin] != '@'.code.toByte() && o[fin] != 0.toByte()) fin++
            if (fin < o.size && o[fin] == '@'.code.toByte()) {
                val champs = String(o, i + MARQUEUR.size, fin - i - MARQUEUR.size, Charsets.UTF_8).split('|')
                if (champs.size >= 3) return champs
            }
            depart = i + 1   // le texte « @FOTA1@ » seul (celui de la bibliothèque) : on continue
        }
    }

    private fun chercher(o: ByteArray, motif: ByteArray, depart: Int): Int {
        var i = depart
        val dernier = o.size - motif.size
        while (i <= dernier) {
            if (o[i] == motif[0]) {
                var j = 1
                while (j < motif.size && o[i + j] == motif[j]) j++
                if (j == motif.size) return i
            }
            i++
        }
        return -1
    }

    private fun u16(o: ByteArray, i: Int) = (o[i].toInt() and 0xFF) or ((o[i + 1].toInt() and 0xFF) shl 8)

    private fun u32(o: ByteArray, i: Int): Long =
        (o[i].toLong() and 0xFF) or ((o[i + 1].toLong() and 0xFF) shl 8) or
            ((o[i + 2].toLong() and 0xFF) shl 16) or ((o[i + 3].toLong() and 0xFF) shl 24)

    private fun texte(o: ByteArray, debut: Int, max: Int): String {
        var fin = debut
        while (fin < debut + max && fin < o.size && o[fin] != 0.toByte()) fin++
        return String(o, debut, fin - debut, Charsets.UTF_8)
    }
}
