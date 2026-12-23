package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import android.content.Context

/**
 * Firmwares de l'ESP32 intégrés à l'appli (assets/firmware/<carte>.bin, ajoutés par la compilation
 * GitHub, compilés depuis le même commit que l'appli) pour la mise à jour par Bluetooth.
 */
object Firmware {
    /** Image de l'application pour la carte `board` (nom de l'environnement PlatformIO), null si absente. */
    fun load(context: Context, board: String): ByteArray? =
        try {
            context.assets.open("firmware/$board.bin").use { it.readBytes() }
        } catch (e: Exception) {
            null
        }

    /** L'appli contient-elle un firmware pour la carte `board` ? */
    fun has(context: Context, board: String): Boolean =
        try {
            context.assets.list("firmware")?.contains("$board.bin") == true
        } catch (e: Exception) {
            false
        }

    /** Version (commit) des firmwares intégrés, null si l'appli n'en contient pas. */
    fun version(context: Context): String? =
        try {
            context.assets.open("firmware/version.txt").use { it.readBytes().toString(Charsets.UTF_8).trim() }
        } catch (e: Exception) {
            null
        }
}
