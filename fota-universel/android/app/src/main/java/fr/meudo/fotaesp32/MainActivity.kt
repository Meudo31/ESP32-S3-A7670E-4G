package fr.meudo.fotaesp32

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import fr.meudo.fotaesp32.ble.adaptateurBluetooth
import fr.meudo.fotaesp32.ui.AppliFota
import fr.meudo.fotaesp32.ui.ThemeFota

class MainActivity : ComponentActivity() {

    private val viewModel: FotaViewModel by viewModels()

    private var permissionsAccordees by mutableStateOf(false)
    private var bluetoothAllume by mutableStateOf(false)

    // Le sélecteur de fichier d'Android passe l'appli en arrière-plan : ce n'est pas une fermeture.
    private var choixDeFichierEnCours = false

    private val permissionsNecessaires: Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private val demandePermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionsAccordees = verifierPermissions()
            if (permissionsAccordees) viewModel.ouvrir()
        }

    private val demandeBluetooth =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            choixDeFichierEnCours = false
            if (r.resultCode == RESULT_OK) {
                viewModel.bluetoothAllumeParLAppli = true
                bluetoothAllume = true
                viewModel.demarrerRecherche()
            }
        }

    private val choixDuFichier =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            choixDeFichierEnCours = false
            if (uri != null) viewModel.fichierChoisi(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissionsAccordees = verifierPermissions()
        setContent {
            ThemeFota {
                // Écran allumé pendant un envoi (sinon Android peut couper la liaison).
                LaunchedEffect(viewModel.envoi.enCours) {
                    if (viewModel.envoi.enCours) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                AppliFota(
                    viewModel = viewModel,
                    permissionsAccordees = permissionsAccordees,
                    bluetoothAllume = bluetoothAllume,
                    demanderPermissions = { demandePermissions.launch(permissionsNecessaires) },
                    allumerBluetooth = {
                        choixDeFichierEnCours = true
                        demandeBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    },
                    choisirUnFichier = {
                        choixDeFichierEnCours = true
                        choixDuFichier.launch(arrayOf("*/*"))   // les .bin n'ont pas de type fiable
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        permissionsAccordees = verifierPermissions()
        bluetoothAllume = runCatching { adaptateurBluetooth(this)?.isEnabled == true }.getOrDefault(false)
        if (permissionsAccordees) viewModel.ouvrir()
    }

    // Appli quittée ou mise en arrière-plan : tout se ferme (Bluetooth, Wi-Fi, recherche).
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !choixDeFichierEnCours) viewModel.fermer()
    }

    private fun verifierPermissions(): Boolean = permissionsNecessaires.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }
}
