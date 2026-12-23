package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import kotlin.math.max
import kotlin.math.roundToInt

class EncodedIcon(val id: Int, val width: Int, val height: Int, val rle: ByteArray) {
    /** Message MSG_ICON : u32 id, u16 largeur, u16 hauteur, RLE (petit-boutiste). */
    fun toPayload(): ByteArray {
        val out = ByteArrayOutputStream(rle.size + 8)
        for (i in 0 until 4) out.write((id ushr (8 * i)) and 0xFF)
        out.write(width and 0xFF); out.write(width shr 8)
        out.write(height and 0xFF); out.write(height shr 8)
        out.write(rle)
        return out.toByteArray()
    }
}

/**
 * Convertit l'icône de manœuvre de la notification de guidage (l'image exacte du carrefour
 * affichée dans le bandeau de Google Maps) en carte d'intensité 4 bits compressée pour l'ESP32.
 *
 * Intensité 0..15 = opacité × luminosité : la trajectoire (blanche, ou noire inversée) ressort à 15 et les autres
 * branches de l'intersection (grises / semi-transparentes) à des valeurs intermédiaires,
 * ce que l'ESP32 colore différemment.
 *
 * RLE : octet & 0x80 -> (octet & 0x7F)+1 pixels nuls ; sinon ((octet>>4)&7)+1 pixels de valeur (octet & 0x0F).
 */
object IconEncoder {

    fun encode(src: Bitmap, size: Int = Protocol.ICON_SIZE): EncodedIcon? {
        val bmp = src.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        // La trajectoire est soit claire (thème sombre), soit foncée (thème clair) ; d'éventuelles
        // autres branches sont grises. On compte les pixels opaques très clairs et
        // très sombres pour savoir s'il faut inverser la luminosité.
        var bright = 0
        var dark = 0
        for (c in px) {
            if ((c ushr 24) > 128) {
                val lum = max(c shr 16 and 0xFF, max(c shr 8 and 0xFF, c and 0xFF))
                if (lum > 192) bright++ else if (lum < 64) dark++
            }
        }
        if (px.none { (it ushr 24) > 128 }) return null
        val invert = dark > bright

        // Recadrage sur la zone utile pour afficher l'icône le plus grand possible.
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) for (x in 0 until w) {
            if ((px[y * w + x] ushr 24) > 16) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        val cropW = maxX - minX + 1
        val cropH = maxY - minY + 1
        val scale = (size * 0.96f) / max(cropW, cropH)
        val outW = (cropW * scale).roundToInt().coerceIn(1, size)
        val outH = (cropH * scale).roundToInt().coerceIn(1, size)

        val scaled = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        Canvas(scaled).drawBitmap(
            bmp, Rect(minX, minY, maxX + 1, maxY + 1), Rect(0, 0, outW, outH),
            Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        )
        val sp = IntArray(outW * outH)
        scaled.getPixels(sp, 0, outW, 0, 0, outW, outH)

        val values = IntArray(sp.size) { i ->
            val c = sp[i]
            val a = c ushr 24
            val l = max(c shr 16 and 0xFF, max(c shr 8 and 0xFF, c and 0xFF))
            val lum = if (invert) 255 - l else l
            (a * lum / 255f / 255f * 15f).roundToInt()
        }

        val out = ByteArrayOutputStream()
        var i = 0
        while (i < values.size) {
            val v = values[i]
            val limit = if (v == 0) 128 else 8
            var j = i
            while (j < values.size && values[j] == v && j - i < limit) j++
            val n = j - i
            out.write(if (v == 0) 0x80 or (n - 1) else ((n - 1) shl 4) or v)
            i = j
        }
        val rle = out.toByteArray()
        val crc = CRC32().apply { update(rle) }
        return EncodedIcon(crc.value.toInt(), outW, outH, rle)
    }
}
