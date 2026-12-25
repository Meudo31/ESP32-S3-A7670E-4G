package fr.meudo.fotaesp32

import fr.meudo.fotaesp32.firmware.Firmware
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AnalyseFirmwareTest {

    /** Fausse image d'application : en-tête + description ESP-IDF + identité FOTA. */
    private fun image(puce: Int, avecDescription: Boolean = true, identite: String? = "@FOTA1@Detecteur|1.2.0|Dec 21 2026 17:00:00@"): ByteArray {
        val o = ByteArray(4096)
        o[0] = 0xE9.toByte()
        o[12] = puce.toByte()
        if (avecDescription) {
            byteArrayOf(0x32, 0x54, 0xCD.toByte(), 0xAB.toByte()).copyInto(o, 32)
            "v4.4.7".toByteArray().copyInto(o, 48)
            "arduino-lib-builder".toByteArray().copyInto(o, 80)
        }
        // Le texte seul « @FOTA1@ » de la bibliothèque, puis la vraie identité.
        "@FOTA1@\u0000".toByteArray().copyInto(o, 1000)
        identite?.toByteArray()?.copyInto(o, 2000)
        return o
    }

    @Test fun imageValide() {
        val a = Firmware.analyser(image(9))
        assertNull(a.probleme)
        assertEquals("ESP32-S3", a.puce)
        assertEquals("Detecteur", a.projet)
        assertEquals("1.2.0", a.version)
        assertEquals("Dec 21 2026 17:00:00", a.date)
        assertEquals("arduino-lib-builder", a.idfProjet)
    }

    @Test fun imageCompletePourUsbRefusee() {
        assertNotNull(Firmware.analyser(image(9, avecDescription = false)).probleme)
    }

    @Test fun pasUnFirmware() {
        val o = image(5)
        o[0] = 0x50
        assertNotNull(Firmware.analyser(o).probleme)
    }

    @Test fun sansBibliotheque() {
        val a = Firmware.analyser(image(5, identite = null))
        assertNull(a.probleme)
        assertNull(a.projet)
        assertEquals("ESP32-C3", a.puce)
    }

    @Test fun infoJson() {
        val i = InfoAppareil.depuisJson("""{"protocole":1,"nom":"Salon","projet":"Detecteur","version":"1.2.0","puce":"ESP32-C3","puce_id":5,"libre":1966080,"mac":"AA:BB","cle":true,"wifi":true,"ip":"","port":8032}""")
        assertEquals(5, i.puceId)
        assertEquals(1966080L, i.libre)
        assertEquals(true, i.wifi)
    }
}
