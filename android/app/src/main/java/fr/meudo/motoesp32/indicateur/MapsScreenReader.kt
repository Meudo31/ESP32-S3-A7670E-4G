package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Service d'accessibilité limité à Google Maps : relève ce qui est affiché à l'écran pendant un
 * guidage, car certaines indications ne sont pas dans la notification :
 *  - le « puis » (manœuvre suivante) : texte lu dans la description de son cadre, petite flèche
 *    découpée dans une capture d'écran, puis envoyée à l'ESP32 ;
 *  - les flèches de voies : découpées de la même capture, dessinées par l'ESP32 au-dessus de la grande flèche.
 * Rien n'est enregistré ni envoyé ailleurs qu'à l'ESP32.
 */
class MapsScreenReader : AccessibilityService() {

    private var lastDump = 0L
    private var lastShot = 0L
    private var shooting = false

    override fun onServiceConnected() {
        NavBridge.screenReaderOn = true
    }

    override fun onDestroy() {
        NavBridge.screenReaderOn = false
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastDump < 1000) return
        val root = mapsRoot() ?: return
        lastDump = now
        NavBridge.screenSeen = now
        NavBridge.screenDump = dump(root)
        NavBridge.screenDumpTime = System.currentTimeMillis()
        if (NavBridge.lastNav == null) return

        // « Puis » : cadre sous le panneau d'instruction, décrit en toutes lettres par Maps.
        val then = findById(root, "next_step_instruction_container")
        val thenText = then?.contentDescription?.toString().orEmpty()
        val thenBox = then?.takeIf { thenText.isNotEmpty() }?.let { n -> Rect().also { n.getBoundsInScreen(it) } }
        if (thenBox == null && NavBridge.thenText.isNotEmpty()) NavBridge.onThen("", null)
        val thenChanged = thenBox != null && (thenText != NavBridge.thenText || NavBridge.thenBitmap == null)

        // Flèches de voies : bandeau sans texte, seulement dessiné. On le recapture chaque seconde.
        val laneBox = findById(root, "lane_guidance_list")
            ?.let { n -> Rect().also { n.getBoundsInScreen(it) } }?.takeIf { it.width() > 0 && it.height() > 0 }
        if (laneBox == null && NavBridge.lanesBitmap != null) NavBridge.onLanes(null)

        val force = thenChanged || laneBox != null
        val onShot: ((Bitmap) -> Unit)? = if (!force) null else ({ shot ->
            if (thenChanged && thenBox != null) NavBridge.onThen(thenText, extractThenArrow(shot, thenBox))
            if (laneBox != null) NavBridge.onLanes(extractLanes(shot, laneBox))
        })
        screenshot(now, force, onShot)
    }

    /**
     * Fenêtre de Google Maps : celle au premier plan, sinon une autre fenêtre visible
     * (Maps en petite fenêtre « image dans l'image » ou en écran partagé).
     */
    private fun mapsRoot(): AccessibilityNodeInfo? {
        rootInActiveWindow?.takeIf { it.packageName == Protocol.MAPS_PACKAGE }?.let { return it }
        for (w in windows) w.root?.takeIf { it.packageName == Protocol.MAPS_PACKAGE }?.let { return it }
        return null
    }

    private fun findById(n: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? {
        if (n.viewIdResourceName?.endsWith(":id/$id") == true) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> findById(c, id)?.let { return it } }
        return null
    }

    /** Arbre des éléments affichés : type, identifiant, texte, description, position et taille. */
    private fun dump(root: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        var count = 0
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (count >= 400) return
            val text = n.text?.toString().orEmpty()
            val desc = n.contentDescription?.toString().orEmpty()
            val id = n.viewIdResourceName?.substringAfter(":id/").orEmpty()
            val cls = n.className?.toString()?.substringAfterLast('.').orEmpty()
            if (text.isNotEmpty() || desc.isNotEmpty() || id.isNotEmpty() || cls.contains("Image")) {
                val r = Rect().also { n.getBoundsInScreen(it) }
                sb.append("  ".repeat(depth.coerceAtMost(12))).append(cls)
                if (id.isNotEmpty()) sb.append(" #").append(id)
                if (text.isNotEmpty()) sb.append(" «").append(text).append('»')
                if (desc.isNotEmpty()) sb.append(" [").append(desc).append(']')
                sb.append(" (").append(r.left).append(',').append(r.top).append(' ')
                    .append(r.width()).append('×').append(r.height()).append(")\n")
                count++
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return sb.toString()
    }

    /**
     * Capture d'écran (Android 11+), gardée en mémoire seulement. Sans `force`, au plus toutes les
     * 5 s, pour l'aperçu du Diagnostic ; avec `force`, dès que possible (le système impose ~1/3 s).
     */
    private fun screenshot(now: Long, force: Boolean, onShot: ((Bitmap) -> Unit)?) {
        if (Build.VERSION.SDK_INT < 30 || shooting) return
        if (now - lastShot < (if (force) 900 else 5000)) return
        lastShot = now
        shooting = true
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                shooting = false
                val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                result.hardwareBuffer.close()
                if (hw == null) return
                val full = hw.copy(Bitmap.Config.ARGB_8888, false)
                hw.recycle()
                onShot?.invoke(full)
                val top = Bitmap.createBitmap(full, 0, 0, full.width, full.height * 2 / 5)
                NavBridge.screenShot = Bitmap.createScaledBitmap(top, 360, 360 * top.height / top.width, true)
                full.recycle()
            }

            override fun onFailure(errorCode: Int) {
                shooting = false
            }
        })
    }

    /**
     * Bandeau des voies (flèches sur fond vert foncé) : blanc = voie conseillée, gris-vert = autre.
     * Niveaux pour l'ESP32 : voie conseillée à 15 (couleur de proximité), autres voies vers 10 (gris).
     */
    private fun extractLanes(shot: Bitmap, box: Rect): Bitmap? {
        val r = Rect(box)
        r.inset(box.height() / 3, 0)  // coins arrondis du bas : la carte claire y apparaît
        if (!r.intersect(0, 0, shot.width, shot.height) || r.width() < 8 || r.height() < 8) return null
        val w = r.width()
        val h = r.height()
        val px = IntArray(w * h)
        shot.getPixels(px, 0, w, r.left, r.top, w, h)
        fun white(c: Int) = minOf(Color.red(c), Color.green(c), Color.blue(c))
        fun level(m: Int): Float = when {
            m < 60 -> 0f
            m < 110 -> (m - 60) * 10f / 50f
            m < 200 -> 10f + (m - 110) * 3f / 90f
            else -> 15f
        }
        var minX = w; var minY = h; var maxX = -1; var maxY = -1
        for (y in 0 until h) for (x in 0 until w) {
            if (white(px[y * w + x]) >= 60) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        if (maxX < 0) return null
        // Rien de blanc : pas de voie conseillée lisible, on n'affiche rien.
        if (px.none { white(it) > 200 }) return null
        val ow = maxX - minX + 1
        val oh = maxY - minY + 1
        val out = IntArray(ow * oh) { i ->
            val c = px[(minY + i / ow) * w + minX + i % ow]
            Color.argb((level(white(c)) * 17).toInt(), 255, 255, 255)
        }
        return Bitmap.createBitmap(out, ow, oh, Bitmap.Config.ARGB_8888)
    }

    /**
     * Dans le cadre « Puis ↙ » (texte et flèche blancs sur fond vert), garde la dernière forme
     * blanche à droite (la flèche), séparée du mot « Puis » par un espace plus large qu'entre les lettres.
     */
    private fun extractThenArrow(shot: Bitmap, box: Rect): Bitmap? {
        // Marges : les coins arrondis du cadre laissent voir la carte, claire elle aussi.
        val r = Rect(box)
        r.inset(box.height() / 5, box.height() / 8)
        if (!r.intersect(0, 0, shot.width, shot.height) || r.width() < 8 || r.height() < 8) return null
        val w = r.width()
        val h = r.height()
        val px = IntArray(w * h)
        shot.getPixels(px, 0, w, r.left, r.top, w, h)
        fun white(c: Int) = minOf(Color.red(c), Color.green(c), Color.blue(c))
        val colHas = BooleanArray(w) { x -> (0 until h).any { y -> white(px[y * w + x]) > 200 } }
        // Segments de colonnes contenant du blanc, fusionnés si l'écart est petit (lettres d'un mot).
        val minGap = maxOf(4, box.height() / 6)
        var segStart = -1
        var segEnd = -1
        var lastStart = -1
        var lastEnd = -1
        for (x in 0 until w) {
            if (!colHas[x]) continue
            if (segStart < 0 || x - segEnd > minGap) {
                if (segStart >= 0) { lastStart = segStart; lastEnd = segEnd }
                segStart = x
            }
            segEnd = x
        }
        if (segStart < 0) return null
        // Un seul segment : pas de séparation trouvée, on ne devine pas.
        if (lastStart < 0) return null
        var top = h
        var bottom = -1
        for (y in 0 until h) for (x in segStart..segEnd) {
            if (white(px[y * w + x]) > 200) { if (y < top) top = y; if (y > bottom) bottom = y }
        }
        if (bottom < top) return null
        val ow = segEnd - segStart + 1
        val oh = bottom - top + 1
        val out = IntArray(ow * oh) { i ->
            val c = px[(top + i / ow) * w + segStart + i % ow]
            // Opacité selon la blancheur : fond vert -> transparent, blanc -> opaque.
            val a = ((white(c) - 110) * 255 / (255 - 110)).coerceIn(0, 255)
            Color.argb(a, 255, 255, 255)
        }
        return Bitmap.createBitmap(out, ow, oh, Bitmap.Config.ARGB_8888)
    }
}
