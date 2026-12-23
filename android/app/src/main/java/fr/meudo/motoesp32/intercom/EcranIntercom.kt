package fr.meudo.motoesp32.intercom

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BluetoothSearching
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt

/** Page de l'intercom moto : état de la liaison, musique, micro et réglages. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EcranIntercom(
    permissionsAccordees: Boolean,
    demanderPermissions: () -> Unit,
    retourAccueil: () -> Unit,
) {
    val context = LocalContext.current
    val portee = rememberCoroutineScope()
    val client = remember { ClientIntercom(context.applicationContext, portee) }
    DisposableEffect(Unit) { onDispose { client.deconnecter() } }
    val liaison by client.liaison.collectAsStateWithLifecycle()
    val etat by client.etat.collectAsStateWithLifecycle()
    val quitter = { client.arreterRecherche(); client.deconnecter(); retourAccueil() }
    BackHandler { quitter() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = quitter) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Liste des modules") } },
                title = {
                    Column {
                        Text(etat?.nom?.ifEmpty { null } ?: "Intercom moto")
                        Text(texteLiaison(liaison), style = MaterialTheme.typography.bodySmall)
                    }
                },
                actions = {
                    if (liaison == ClientIntercom.Liaison.Connecte) {
                        IconButton(onClick = { client.deconnecter() }) { Icon(Icons.Filled.LinkOff, "Déconnecter") }
                    }
                },
            )
        },
    ) { marges ->
        val modifier = Modifier.padding(marges).fillMaxSize().padding(horizontal = 16.dp)
        when {
            !permissionsAccordees -> Column(modifier, verticalArrangement = Arrangement.Center) {
                Text("L'appli a besoin du Bluetooth pour trouver l'intercom.")
                Spacer(Modifier.size(12.dp))
                Button(onClick = demanderPermissions) { Text("Autoriser le Bluetooth") }
            }
            liaison == ClientIntercom.Liaison.Connecte && etat != null -> PageIntercom(modifier, client, etat!!)
            liaison == ClientIntercom.Liaison.Connecte -> Text("Lecture de l'intercom…", modifier)
            else -> RechercheIntercom(modifier, client, liaison)
        }
    }
}

private fun texteLiaison(l: ClientIntercom.Liaison) = when (l) {
    ClientIntercom.Liaison.Deconnecte -> "Déconnecté"
    ClientIntercom.Liaison.Recherche -> "Recherche…"
    is ClientIntercom.Liaison.Connexion -> l.etape
    ClientIntercom.Liaison.Connecte -> "Connecté"
    is ClientIntercom.Liaison.Erreur -> l.message
}

@Composable
private fun RechercheIntercom(modifier: Modifier, client: ClientIntercom, liaison: ClientIntercom.Liaison) {
    val trouves by client.trouves.collectAsStateWithLifecycle()
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(
                "L'intercom se règle par Bluetooth Low Energy, en plus de la musique : la musique et la voix " +
                    "continuent pendant les réglages. Il faut le firmware de l'étape 3 version 3.1 ou plus.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (liaison is ClientIntercom.Liaison.Erreur) {
            item { Text(liaison.message, color = MaterialTheme.colorScheme.error) }
        }
        if (!client.bluetoothActif) item { Text("Le Bluetooth du téléphone est éteint.", color = MaterialTheme.colorScheme.error) }
        item {
            OutlinedButton(
                onClick = { if (liaison == ClientIntercom.Liaison.Recherche) client.arreterRecherche() else client.rechercher() },
                enabled = liaison !is ClientIntercom.Liaison.Connexion,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.BluetoothSearching, null)
                Spacer(Modifier.size(8.dp))
                Text(if (liaison == ClientIntercom.Liaison.Recherche) "Arrêter la recherche" else "Rechercher les intercoms")
            }
        }
        items(trouves, key = { it.adresse }) { t ->
            Card(onClick = { client.connecter(t.adresse) }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(t.nom, style = MaterialTheme.typography.titleMedium)
                    Text("${t.adresse} · signal ${t.rssi} dBm", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (liaison == ClientIntercom.Liaison.Recherche && trouves.isEmpty()) {
            item { Text("Aucun intercom trouvé pour l'instant. Est-il allumé ?") }
        }
    }
}

@Composable
private fun PageIntercom(modifier: Modifier, client: ClientIntercom, e: EtatIntercom) {
    val reponse by client.reponse.collectAsStateWithLifecycle()
    var aConfirmer by remember { mutableStateOf<String?>(null) }

    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Liaisons", style = MaterialTheme.typography.titleMedium)
                    Text(if (e.telephoneConnecte) "🎵 Téléphone connecté pour la musique" else "🎵 Aucun téléphone pour la musique")
                    Text(
                        when {
                            e.lAutreParle -> "🗣️ L'autre casque parle"
                            e.enEmission -> "🎙️ Tu parles (émission)"
                            else -> "🔇 Personne ne parle"
                        },
                    )
                    Text(
                        "Paquets voix : ${e.envoyes} envoyés · ${e.recus} reçus · ${e.perdus} perdus" +
                            if (e.recus + e.perdus > 0) " (${(100.0 * e.perdus / (e.recus + e.perdus)).roundToInt()} %)" else "",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Firmware ${e.version} · groupe ${e.groupe} · canal ${e.canal} · mémoire libre ${e.memoireLibre / 1024} Ko",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Musique", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        FilledTonalIconButton(onClick = { client.envoyer("PRECEDENTE") }) { Icon(Icons.Filled.SkipPrevious, "Piste précédente") }
                        FilledTonalIconButton(onClick = { client.envoyer(if (e.musiqueEnLecture) "PAUSE" else "LECTURE") }) {
                            Icon(if (e.musiqueEnLecture) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Lecture / pause")
                        }
                        FilledTonalIconButton(onClick = { client.envoyer("SUIVANTE") }) { Icon(Icons.Filled.SkipNext, "Piste suivante") }
                    }
                    Reglage("Volume général", e.volume, 0..100, "%") { client.envoyer("VOLUME $it") }
                    Reglage("Musique pendant que l'autre parle", e.baisse, 0..100, "%") { client.envoyer("BAISSE $it") }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Micro", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Switch(checked = e.microActif, onCheckedChange = { client.envoyer("MICRO ${if (it) 1 else 0}") })
                    }
                    Text("Niveau du micro : ${e.niveauMicro} (déclenchement à ${e.seuil})", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(
                        progress = { (e.niveauMicro.toFloat() / (e.seuil * 2).coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    )
                    Reglage("Seuil de déclenchement à la voix", e.seuil, 50..5000, "", pas = 50) { client.envoyer("SEUIL $it") }
                    Text("Plus haut = moins sensible au vent.", style = MaterialTheme.typography.bodySmall)
                    Reglage("Gain du micro", e.gain, 1..16, "×") { client.envoyer("GAIN $it") }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Groupe et canal (les deux intercoms doivent avoir les mêmes)", style = MaterialTheme.typography.titleMedium)
                    Text("Changer l'un d'eux redémarre l'intercom.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { aConfirmer = "GROUPE ${(e.groupe % 255) + 1}" }) { Text("Groupe ${e.groupe} → ${(e.groupe % 255) + 1}") }
                        TextButton(onClick = { aConfirmer = "CANAL ${listOf(1, 6, 11).let { l -> l[(l.indexOf(e.canal) + 1) % l.size] }}" }) {
                            Text("Canal ${e.canal} → ${listOf(1, 6, 11).let { l -> l[(l.indexOf(e.canal) + 1) % l.size] }}")
                        }
                    }
                    TextButton(onClick = { aConfirmer = "REDEMARRER" }) { Text("Redémarrer l'intercom") }
                }
            }
        }
        if (reponse.isNotEmpty()) item { Text("Dernière réponse : $reponse", style = MaterialTheme.typography.bodySmall) }
        item { Spacer(Modifier.size(24.dp)) }
    }

    aConfirmer?.let { ordre ->
        AlertDialog(
            onDismissRequest = { aConfirmer = null },
            title = { Text("Confirmer ?") },
            text = { Text("« $ordre » : l'intercom va redémarrer (musique et voix coupées quelques secondes).") },
            confirmButton = { Button(onClick = { client.envoyer(ordre); aConfirmer = null }) { Text("Oui") } },
            dismissButton = { TextButton(onClick = { aConfirmer = null }) { Text("Annuler") } },
        )
    }
}

/** Curseur qui n'envoie la valeur qu'au lâcher (pas une commande par pixel). */
@Composable
private fun Reglage(titre: String, valeur: Int, plage: IntRange, unite: String, pas: Int = 1, envoyer: (Int) -> Unit) {
    var enCours by remember { mutableStateOf(false) }
    var position by remember { mutableFloatStateOf(valeur.toFloat()) }
    var derniereValeur by remember { mutableIntStateOf(valeur) }
    if (!enCours && derniereValeur != valeur) { derniereValeur = valeur; position = valeur.toFloat() }
    val affichee = ((position / pas).roundToInt() * pas).coerceIn(plage.first, plage.last)
    Column(Modifier.padding(top = 8.dp)) {
        Text("$titre : $affichee $unite".trim(), style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = position,
            onValueChange = { enCours = true; position = it },
            onValueChangeFinished = { enCours = false; envoyer(affichee) },
            valueRange = plage.first.toFloat()..plage.last.toFloat(),
        )
    }
}
