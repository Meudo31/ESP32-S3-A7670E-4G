package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import kotlin.math.abs
import kotlin.math.max

/**
 * « Dernière vitesse constante » pour estimer le temps avant la manœuvre :
 * - une vitesse qui reste stable quelques secondes devient la vitesse de référence ;
 * - pendant une accélération ou un freinage, la référence ne bouge pas (on attend de voir) ;
 * - si on ralentit jusqu'à l'arrêt (feu, bouchon), on garde la dernière vitesse constante ;
 * - un nouveau palier stable (autre type de route) remplace la référence.
 */
class SteadySpeed {
    private val window = ArrayDeque<Pair<Long, Float>>()  // (heure en ms, km/h)

    /** Vitesse de référence en km/h, -1 tant qu'aucune vitesse stable n'a été vue. */
    var reference = -1f
        private set

    private var slowSince = 0L

    fun add(timeMs: Long, kmh: Float) {
        window.addLast(timeMs to kmh)
        while (window.isNotEmpty() && timeMs - window.first().first > WINDOW_MS) window.removeFirst()

        // Longtemps à l'arrêt (stationnement) : l'ancienne référence ne veut plus rien dire.
        if (kmh >= MIN_KMH) slowSince = 0L
        else if (slowSince == 0L) slowSince = timeMs
        else if (timeMs - slowSince > FORGET_MS) reference = -1f

        // Palier : assez de mesures sur toute la fenêtre, toutes proches les unes des autres.
        if (window.size < 4 || timeMs - window.first().first < WINDOW_MS - 1500) return
        val speeds = window.map { it.second }
        val avg = speeds.average().toFloat()
        val spread = speeds.max() - speeds.min()
        if (avg >= MIN_KMH && spread <= max(TOL_KMH, avg * TOL_RATIO)) reference = avg
    }

    companion object {
        const val WINDOW_MS = 6_000L      // durée pendant laquelle la vitesse doit rester stable
        const val TOL_KMH = 4f            // écart toléré dans la fenêtre…
        const val TOL_RATIO = 0.06f       // …ou 6 % de la vitesse, le plus grand des deux
        const val MIN_KMH = 15f           // en dessous, pas un palier (arrêt, manœuvre)
        const val FORGET_MS = 180_000L    // arrêt de plus de 3 min : on oublie la référence
    }
}
