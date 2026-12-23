package fr.meudo.motoesp32.ui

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
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Les modules ESP32 que l'appli sait piloter, dans l'ordre de la page d'accueil.
 *
 * Pour ajouter un futur projet : une ligne ici, puis son écran dans MainActivity.
 * [pret] = faux tant que l'écran du module n'est pas encore écrit : la carte est grisée.
 */
enum class TypeDeModule(
    val nom: String,
    val description: String,
    val icone: ImageVector,
    val pret: Boolean,
) {
    MOTO(
        "Module moto (4G + GPS)",
        "Indian Scout Bobber : GPS et carte, bus CAN, SMS et appels, photo, carte SD, lumières, mise à jour.",
        Icons.Filled.TwoWheeler,
        pret = true,
    ),
    INDICATEUR_DE_DIRECTIONS(
        "Indicateur de directions",
        "Écran rond : la prochaine manœuvre de Google Maps et sa distance. Le téléphone lui envoie le guidage, même appli fermée.",
        Icons.Filled.TurnRight,
        pret = true,
    ),
    INTERCOM(
        "Intercom moto",
        "Musique du téléphone et voix entre casques (ESP-NOW) : volume, micro, déclenchement à la voix.",
        Icons.Filled.Headset,
        pret = true,
    ),
    DETECTEUR_DE_MOUVEMENTS(
        "Détecteur de mouvements",
        "Alerte quand le véhicule bouge.",
        Icons.Filled.Sensors,
        pret = false,
    ),
    TEST_BLUETOOTH_WIFI(
        "Test Bluetooth / Wi-Fi",
        "Banc d'essai : connexions, flux de données, mises à jour Bluetooth et Wi-Fi, transferts.",
        Icons.Filled.NetworkCheck,
        pret = true,
    ),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EcranAccueil(ouvrir: (TypeDeModule) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(title = {
                Column {
                    Text("Mes modules ESP32")
                    Text("Appli ${versionDeLAppliInstallee()}", style = MaterialTheme.typography.bodySmall)
                }
            })
        },
    ) { marges ->
        LazyColumn(
            Modifier.padding(marges).fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "Choisis le module à piloter :",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            items(TypeDeModule.entries) { module -> CarteDeModule(module) { ouvrir(module) } }
            item { Spacer(Modifier.size(24.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CarteDeModule(module: TypeDeModule, ouvrir: () -> Unit) {
    Card(
        onClick = ouvrir,
        enabled = module.pret,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(),
    ) {
        Row(
            Modifier.padding(16.dp).alpha(if (module.pret) 1f else 0.5f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(module.icone, contentDescription = null, modifier = Modifier.size(40.dp))
            Spacer(Modifier.size(16.dp))
            Column(Modifier.weight(1f)) {
                Text(module.nom, style = MaterialTheme.typography.titleMedium)
                Text(module.description, style = MaterialTheme.typography.bodySmall)
                if (!module.pret) {
                    Text("Bientôt disponible", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            if (module.pret) Icon(Icons.Filled.ChevronRight, contentDescription = null)
        }
    }
}

/** Version de l'application installée (versionName dans app/build.gradle.kts). */
@Composable
fun versionDeLAppliInstallee(): String {
    val context = LocalContext.current
    return remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }
    }
}
