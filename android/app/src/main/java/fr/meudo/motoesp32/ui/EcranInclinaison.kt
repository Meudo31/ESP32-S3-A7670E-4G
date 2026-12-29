package fr.meudo.motoesp32.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fr.meudo.motoesp32.ble.MotoBleClient
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Capteur de mouvement MPU6050 : angle d'inclinaison, accélérations, étalonnage. */
@Composable
fun EcranInclinaison(modifier: Modifier, client: MotoBleClient) {
    val etat by client.etatModule.collectAsStateWithLifecycle()
    val m = etat.mouvement

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (m == null) {
            Carte("Inclinaison") { Text("En attente des données… (firmware 0.9.0 ou plus récent)") }
            return@Column
        }
        if (!m.capteurPresent) {
            Carte("Capteur de mouvement") {
                Text("Aucun MPU6050 trouvé.", color = MaterialTheme.colorScheme.error)
                Text(
                    "Câblage : VCC → 3,3 V, GND → GND, SDA → GPIO 15, SCL → GPIO 16 (AD0 à GND, adresse 0x68). " +
                        "Puis redémarrer le module.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            return@Column
        }

        Carte("Inclinaison") {
            CadranDInclinaison(m.inclinaison.toFloat(), m.maxGauche.toFloat(), m.maxDroite.toFloat())
            Text(
                (if (m.inclinaison < 0) "◀ " else if (m.inclinaison > 0) "▶ " else "") + "%.0f°".format(abs(m.inclinaison)),
                style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            if (m.couchee) Text("⚠️ Moto couchée", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
            Ligne("Max à gauche", "%.0f°".format(m.maxGauche))
            Ligne("Max à droite", "%.0f°".format(m.maxDroite))
            Ligne("Tangage", "%.1f°".format(m.tangage))
        }

        Carte("Accélérations") {
            Ligne("Accélération / freinage", "%+.2f g".format(m.accelerationLongitudinale))
            Ligne("Max accélération", "%.2f g".format(m.maxAcceleration))
            Ligne("Max freinage", "%.2f g".format(m.maxFreinage))
            Ligne("Choc le plus fort", "%.1f g (%d chocs > 4 g)".format(m.chocMaximum, m.nombreDeChocs))
            OutlinedButton(onClick = { client.envoyerCommande("MOUVEMENT_EFFACER") }) { Text("Effacer les maximums") }
        }

        Carte("Inclinaison (dernières minutes)") {
            Courbe(etat.historiqueInclinaison.map { it.degres.toFloat() }, "°", Modifier.fillMaxWidth().height(140.dp))
        }

        Carte("Étalonnage") {
            Ligne("État", when (m.etapesDEtalonnage) { 2 -> "complet"; 1 -> "verticale faite (étape 2 conseillée)"; else -> "à faire" })
            Text(
                "Le capteur peut être monté dans n'importe quel sens. Moteur coupé, moto immobile :\n" +
                    "1. moto bien droite (béquille d'atelier, ou tenue droite), puis « Étape 1 » ;\n" +
                    "2. moto sur sa béquille latérale, puis « Étape 2 » (donne le sens de la marche).",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { client.envoyerCommande("MOUVEMENT_ZERO droite") }) { Text("Étape 1 : droite") }
                Button(onClick = { client.envoyerCommande("MOUVEMENT_ZERO bequille") }) { Text("Étape 2 : béquille") }
            }
        }

        Carte("Enregistrement") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Enregistrer sur la carte SD (10 mesures/s, dossier /mouvement)", Modifier.weight(1f))
                Switch(checked = m.enregistrement, onCheckedChange = { client.envoyerCommande("MOUVEMENT_ENREGISTRER ${if (it) 1 else 0}") })
            }
            Text("L'alerte SMS « moto couchée » se règle dans l'écran SMS, appels, 4G.", style = MaterialTheme.typography.bodySmall)
        }

        Carte("Mesures brutes") {
            Ligne("Capteur", m.capteur)
            val a = m.accelerometre; val g = m.gyroscope
            if (a.size == 3) Ligne("Accéléromètre (g)", "%.2f  %.2f  %.2f".format(a[0], a[1], a[2]))
            if (g.size == 3) Ligne("Gyroscope (°/s)", "%.1f  %.1f  %.1f".format(g[0], g[1], g[2]))
            Ligne("Total", "%.2f g".format(m.accelerationTotale))
            Ligne("Température du capteur", "%.1f °C".format(m.temperature))
            Ligne("Erreurs de lecture", m.erreurs.toString())
        }
    }
}

/** Demi-cadran : aiguille = angle de la moto, arcs foncés = maximums à gauche et à droite. */
@Composable
private fun CadranDInclinaison(angle: Float, maxGauche: Float, maxDroite: Float) {
    val couleurFond = MaterialTheme.colorScheme.surfaceVariant
    val couleurMax = Color(0xFF8A5A1F)
    val couleurAiguille = Color(0xFFFF8A1F)
    Canvas(Modifier.fillMaxWidth().height(150.dp)) {
        val rayon = min(size.width / 2f - 16f, size.height - 16f)
        val centre = Offset(size.width / 2f, size.height - 8f)
        val coin = Offset(centre.x - rayon, centre.y - rayon)
        val cote = Size(rayon * 2, rayon * 2)
        val epaisseur = Stroke(width = 18f)
        // 0° de dessin = à droite ; -90° = en haut (moto droite).
        drawArc(couleurFond, -160f, 140f, false, coin, cote, style = epaisseur)
        if (maxGauche > 0) drawArc(couleurMax, -90f - min(maxGauche, 70f), min(maxGauche, 70f), false, coin, cote, style = epaisseur)
        if (maxDroite > 0) drawArc(couleurMax, -90f, min(maxDroite, 70f), false, coin, cote, style = epaisseur)
        val radians = Math.toRadians((angle.coerceIn(-75f, 75f) - 90f).toDouble())
        val bout = Offset(centre.x + (cos(radians) * rayon * 0.85f).toFloat(), centre.y + (sin(radians) * rayon * 0.85f).toFloat())
        drawLine(couleurAiguille, centre, bout, strokeWidth = 12f, cap = StrokeCap.Round)
    }
}
