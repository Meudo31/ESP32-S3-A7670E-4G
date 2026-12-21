package fr.meudo.fotaesp32.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.meudo.fotaesp32.Appareil
import fr.meudo.fotaesp32.FotaViewModel
import fr.meudo.fotaesp32.FotaViewModel.Companion.ko

private val Rouge = Color(0xFFF87171)
private val Orange = Color(0xFFFBBF24)
private val Vert = Color(0xFF4ADE80)

@Composable
fun ThemeFota(contenu: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF38BDF8),
            background = Color(0xFF0F172A),
            surface = Color(0xFF0F172A),
            surfaceVariant = Color(0xFF1E293B),
        ),
        content = contenu,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppliFota(
    viewModel: FotaViewModel,
    permissionsAccordees: Boolean,
    bluetoothAllume: Boolean,
    demanderPermissions: () -> Unit,
    allumerBluetooth: () -> Unit,
    choisirUnFichier: () -> Unit,
) {
    val selection = viewModel.selection
    BackHandler(enabled = selection != null && !viewModel.envoi.enCours) { viewModel.retour() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(selection?.nom ?: "FOTA ESP32") },
                navigationIcon = {
                    if (selection != null) {
                        IconButton(onClick = { viewModel.retour() }, enabled = !viewModel.envoi.enCours) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                        }
                    }
                },
                actions = {
                    if (selection == null && permissionsAccordees) {
                        if (viewModel.recherche) {
                            CircularProgressIndicator(Modifier.size(22.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                        } else {
                            IconButton(onClick = { viewModel.demarrerRecherche() }) {
                                Icon(Icons.Default.Refresh, contentDescription = "Rechercher")
                            }
                        }
                    }
                },
            )
        },
    ) { marges ->
        Column(Modifier.padding(marges).fillMaxSize()) {
            when {
                !permissionsAccordees -> Explication(
                    "L'appli a besoin de l'autorisation « Appareils à proximité » pour trouver les ESP32 en Bluetooth.",
                    "Autoriser", demanderPermissions,
                )
                selection == null -> EcranAppareils(viewModel, bluetoothAllume, allumerBluetooth)
                else -> EcranMiseAJour(viewModel, choisirUnFichier)
            }
        }
    }
}

@Composable
private fun Explication(texte: String, bouton: String, action: () -> Unit) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(texte)
        Button(onClick = action) { Text(bouton) }
    }
}

// ─────────────────────────────── liste des appareils ───────────────────────────────

@Composable
private fun EcranAppareils(viewModel: FotaViewModel, bluetoothAllume: Boolean, allumerBluetooth: () -> Unit) {
    var adresse by remember { mutableStateOf("") }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!bluetoothAllume) {
            item {
                Carte {
                    Text("Le Bluetooth du téléphone est éteint : seuls les ESP32 connectés à la box sont visibles.")
                    Spacer(Modifier.padding(4.dp))
                    OutlinedButton(onClick = allumerBluetooth) { Text("Allumer le Bluetooth") }
                }
            }
        }
        viewModel.messageRecherche?.let { item { Text(it, color = Orange) } }
        if (viewModel.appareils.isEmpty()) {
            item {
                Text(
                    if (viewModel.recherche) "Recherche des ESP32 à proximité et sur la box…"
                    else "Aucun ESP32 trouvé. Vérifie qu'il est alimenté et que son firmware inclut la bibliothèque " +
                        "FotaUniverselle, puis touche ⟳.",
                    color = Color.Gray,
                )
            }
        }
        items(viewModel.appareils, key = { it.identifiant }) { a -> LigneAppareil(a) { viewModel.choisir(a) } }
        item {
            Carte {
                Text("Ajouter par adresse IP (ESP32 sur la box, si la recherche ne le trouve pas)", fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = adresse, onValueChange = { adresse = it }, singleLine = true,
                        placeholder = { Text("192.168.1.42") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { viewModel.ajouterParAdresse(adresse) }) { Text("Ajouter") }
                }
            }
        }
        item {
            Text(
                "Bluetooth et Wi-Fi ne servent que pendant que l'appli est ouverte : tout est fermé dès qu'elle " +
                    "passe en arrière-plan.",
                color = Color.Gray, fontSize = 12.sp,
            )
        }
    }
}

@Composable
private fun LigneAppareil(a: Appareil, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (a.parBluetooth) Icons.Default.Bluetooth else Icons.Default.Wifi, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(a.nom, fontWeight = FontWeight.SemiBold)
                val details = listOfNotNull(
                    a.puce, a.version?.let { "v$it" },
                    if (a.parBluetooth) a.adresseBle else "${a.hote} (box)",
                ).joinToString(" · ")
                Text(details, fontSize = 12.sp, color = Color.Gray)
            }
            a.rssi?.let { Text("$it dBm", fontSize = 12.sp, color = Color.Gray) }
        }
    }
}

// ─────────────────────────────── mise à jour ───────────────────────────────

@Composable
private fun EcranMiseAJour(viewModel: FotaViewModel, choisirUnFichier: () -> Unit) {
    val a = viewModel.selection ?: return
    val info = viewModel.info
    val envoi = viewModel.envoi
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Carte {
            Titre("Appareil")
            Text(viewModel.etatLiaison, fontSize = 13.sp, color = Color.Gray)
            if (info != null) {
                Ligne("Projet", "${info.projet} ${info.version}")
                if (info.date.isNotEmpty()) Ligne("Compilé le", info.date)
                Ligne("Puce", "${info.puce} · flash ${info.flash / (1024 * 1024)} Mo")
                Ligne("Place pour la mise à jour", ko(info.libre))
                Ligne("Adresse", info.mac)
                if (info.ip.isNotEmpty()) Ligne("Sur la box", info.ip)
            }
        }

        Carte {
            Titre("Clé OTA")
            OutlinedTextField(
                value = viewModel.cle, onValueChange = { viewModel.cle = it }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                placeholder = { Text(if (info?.cleDemandee == false) "aucune clé sur cet appareil" else "clé du firmware") },
                modifier = Modifier.fillMaxWidth(), enabled = !envoi.enCours,
            )
            Text("La même que CLE_OTA dans le firmware. Gardée en mémoire pour cet appareil.", fontSize = 12.sp, color = Color.Gray)
        }

        Carte {
            Titre("Firmware")
            Row {
                Button(onClick = choisirUnFichier, enabled = !envoi.enCours) { Text("Choisir un .bin") }
                if (viewModel.fichier != null) {
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { viewModel.relireLeFichier() }, enabled = !envoi.enCours) { Text("Relire") }
                }
            }
            val f = viewModel.fichier
            if (f == null) {
                Text("Choisis le firmware.bin du projet (dossier .pio/build/<carte>/).", fontSize = 13.sp, color = Color.Gray)
            } else {
                val an = f.analyse
                Ligne("Fichier", f.nom)
                Ligne("Taille", ko(an.taille))
                if (an.puceId >= 0) Ligne("Pour", an.puce)
                an.projet?.let { Ligne("Projet", "$it ${an.version ?: ""}") }
                an.date?.let { Ligne("Compilé le", it) }
                if (an.projet == null && an.idfProjet.isNotEmpty()) Ligne("ESP-IDF", "${an.idfProjet} ${an.idfVersion}")
                Text("MD5 ${an.md5}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Color.Gray)

                val verifs = viewModel.verifications()
                verifs.forEach { v -> Text((if (v.bloquante) "⛔ " else "⚠ ") + v.texte, color = if (v.bloquante) Rouge else Orange) }
                if (verifs.isEmpty()) Text("✓ Fichier compatible avec cet appareil.", color = Vert)
                if (verifs.isNotEmpty() && verifs.none { it.bloquante }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = viewModel.accepterLesAvertissements,
                            onCheckedChange = { viewModel.accepterLesAvertissements = it }, enabled = !envoi.enCours)
                        Text("J'ai compris, envoyer quand même")
                    }
                }
            }
        }

        if (a.parBluetooth) {
            Carte {
                Titre("Transfert")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = viewModel.parWifi, onClick = { viewModel.parWifi = true },
                        enabled = !envoi.enCours && viewModel.wifiPossible && info?.wifi != false,
                        label = { Text("Wi-Fi (rapide)") },
                    )
                    FilterChip(
                        selected = !viewModel.parWifi, onClick = { viewModel.parWifi = false },
                        enabled = !envoi.enCours, label = { Text("Bluetooth") },
                    )
                }
                Text(
                    when {
                        !viewModel.wifiPossible -> "Wi-Fi direct impossible avant Android 10."
                        info?.wifi == false -> "Wi-Fi désactivé dans ce firmware."
                        viewModel.parWifi -> "L'ESP32 ouvre un Wi-Fi le temps de l'envoi (Android demande d'accepter). " +
                            "Coupe ton VPN s'il y en a un. En cas d'échec, l'envoi repasse par le Bluetooth."
                        else -> "Une à deux minutes pour 1 Mo. Garde le téléphone près de l'ESP32."
                    },
                    fontSize = 12.sp, color = Color.Gray,
                )
            }
        }

        val f = viewModel.fichier
        val verifs = viewModel.verifications()
        val pret = f != null && info != null && !envoi.enCours && verifs.none { it.bloquante } &&
            (verifs.isEmpty() || viewModel.accepterLesAvertissements)
        Button(onClick = { viewModel.envoyer() }, enabled = pret, modifier = Modifier.fillMaxWidth()) {
            Text("Mettre à jour")
        }
        if (envoi.enCours && envoi.total > 0) {
            LinearProgressIndicator(
                progress = { (envoi.envoyes.toFloat() / envoi.total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (envoi.message.isNotEmpty()) {
            Text(envoi.message, color = when (envoi.reussi) { true -> Vert; false -> Rouge; null -> Color.Unspecified })
        }

        if (viewModel.journal.isNotEmpty()) {
            Carte {
                Titre("Journal")
                viewModel.journal.forEach { Text(it, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
            }
        }
    }
}

@Composable
private fun Carte(contenu: @Composable () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { contenu() }
    }
}

@Composable
private fun Titre(texte: String) = Text(texte, fontWeight = FontWeight.Bold, fontSize = 16.sp)

@Composable
private fun Ligne(nom: String, valeur: String) {
    Row {
        Text(nom, color = Color.Gray, fontSize = 13.sp, modifier = Modifier.weight(0.45f))
        Text(valeur, fontSize = 13.sp, modifier = Modifier.weight(0.55f))
    }
}
