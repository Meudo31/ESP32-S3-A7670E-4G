package fr.meudo.motoesp32

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import fr.meudo.motoesp32.banc.BancActivity
import fr.meudo.motoesp32.indicateur.IndicateurActivity
import fr.meudo.motoesp32.intercom.EcranIntercom
import fr.meudo.motoesp32.ui.AppliMoto
import fr.meudo.motoesp32.ui.EcranAccueil
import fr.meudo.motoesp32.ui.TypeDeModule
import fr.meudo.motoesp32.ui.ThemeMoto

class MainActivity : ComponentActivity() {

    private val viewModel: MotoViewModel by viewModels()

    private var permissionsAccordees by mutableStateOf(false)

    private val permissionsNecessaires: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private val demandePermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { resultats ->
            permissionsAccordees = resultats.values.all { it } || verifierPermissions()
        }

    private val demandeActivationBluetooth =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissionsAccordees = verifierPermissions()

        setContent {
            ThemeMoto {
                // Page d'accueil : la liste de tous les modules ; on ouvre ensuite la page du module choisi.
                var moduleOuvert by rememberSaveable { mutableStateOf<TypeDeModule?>(null) }
                when (moduleOuvert) {
                    null -> EcranAccueil(ouvrir = { m -> if (!ouvrirDansSonEcran(m)) moduleOuvert = m })
                    TypeDeModule.MOTO -> AppliMoto(
                        viewModel = viewModel,
                        permissionsAccordees = permissionsAccordees,
                        demanderPermissions = { demandePermissions.launch(permissionsNecessaires) },
                        activerBluetooth = {
                            demandeActivationBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        },
                        retourAccueil = { moduleOuvert = null },
                    )
                    TypeDeModule.INTERCOM -> EcranIntercom(
                        permissionsAccordees = permissionsAccordees,
                        demanderPermissions = { demandePermissions.launch(permissionsNecessaires) },
                        retourAccueil = { moduleOuvert = null },
                    )
                    // Modules pas encore écrits : la carte de l'accueil est grisée, on ne devrait pas arriver ici.
                    else -> EcranAccueil(ouvrir = { m -> if (!ouvrirDansSonEcran(m)) moduleOuvert = m })
                }
            }
        }
    }

    /** Modules qui ont leur propre écran Android (Activity) : on l'ouvre et on renvoie vrai. */
    private fun ouvrirDansSonEcran(module: TypeDeModule): Boolean = when (module) {
        TypeDeModule.INDICATEUR_DE_DIRECTIONS -> {
            startActivity(Intent(this, IndicateurActivity::class.java))
            true
        }
        TypeDeModule.TEST_BLUETOOTH_WIFI -> {
            startActivity(Intent(this, BancActivity::class.java))
            true
        }
        else -> false
    }

    override fun onResume() {
        super.onResume()
        permissionsAccordees = verifierPermissions()
    }

    private fun verifierPermissions(): Boolean = permissionsNecessaires.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }
}
