package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

/**
 * Informations de trajet lues dans la notification Google Maps (gratuit : seulement ce que
 * Maps affiche), pour l'écran « data » de l'ESP32.
 */
data class MapsInfo(
    val instruction: String,  // « Tourner à droite vers Rue X »
    val eta: String,          // heure d'arrivée « 14:35 »
    val leftTime: String,     // temps restant « 1 h 12 min »
    val leftDist: String,     // distance restante « 85 km »
    val lines: List<String>,  // tous les textes de la notification, pour l'écran data+
)

object TripParser {
    private val etaRegex = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")  // « 14:35 » (pas « 1 h 05 », qui est une durée)
    private val durationRegex = Regex("""(?:(\d+)\s*h(?:eures?)?\s*)?(\d+)\s*min""", RegexOption.IGNORE_CASE)
    private val hoursOnlyRegex = Regex("""\b(\d+)\s*h\b(?!\s*\d)""")
    private val distanceRegex = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m|mi)(?![\p{L}])""", RegexOption.IGNORE_CASE)
    private val arrivalWords = Regex("""arriv|ETA""", RegexOption.IGNORE_CASE)

    /**
     * [texts] : titre, texte, texte long, sous-texte… de la notification ; [maneuverDistance] :
     * la distance jusqu'à la prochaine manœuvre, à ne pas confondre avec la distance restante.
     */
    fun parse(texts: List<String>, maneuverDistance: String?): MapsInfo {
        val clean = texts.map { it.replace(' ', ' ').replace(' ', ' ').trim() }.filter { it.isNotEmpty() }.distinct()

        // L'instruction : le texte le plus long qui ne parle ni de durée ni d'heure d'arrivée,
        // sans la distance de la manœuvre.
        val instruction = clean
            .filter { !durationRegex.containsMatchIn(it) && !arrivalWords.containsMatchIn(it) }
            .map { t -> maneuverDistance?.let { t.replace(it, "") } ?: t }
            .map { it.trim(' ', '•', '·', '-', '–', ',') }
            .maxByOrNull { it.length }.orEmpty()

        // La ligne de trajet contient une durée (« 12 min ») ou le mot « arrivée ».
        val trip = clean.firstOrNull { durationRegex.containsMatchIn(it) || arrivalWords.containsMatchIn(it) }.orEmpty()
        val eta = etaRegex.findAll(trip).lastOrNull()?.let { "${it.groupValues[1]}:${it.groupValues[2]}" }.orEmpty()
        val tripWithoutEta = etaRegex.replace(trip, " ")
        val leftTime = durationRegex.find(tripWithoutEta)?.let { m ->
            val h = m.groupValues[1]
            if (h.isNotEmpty()) "$h h ${m.groupValues[2]} min" else "${m.groupValues[2]} min"
        } ?: hoursOnlyRegex.find(tripWithoutEta)?.let { "${it.groupValues[1]} h" }.orEmpty()
        val leftDist = distanceRegex.findAll(tripWithoutEta)
            .map { "${it.groupValues[1]} ${it.groupValues[2].lowercase()}" }
            .firstOrNull { it.replace(" ", "") != maneuverDistance?.replace(" ", "") }.orEmpty()
        return MapsInfo(instruction, eta, leftTime, leftDist, clean)
    }
}
