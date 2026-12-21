package fr.meudo.fotaesp32

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Network
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.meudo.fotaesp32.ble.ScannerBle
import fr.meudo.fotaesp32.ble.SessionBle
import fr.meudo.fotaesp32.firmware.AnalyseFirmware
import fr.meudo.fotaesp32.firmware.Firmware
import fr.meudo.fotaesp32.wifi.ClientHttp
import fr.meudo.fotaesp32.wifi.DecouverteReseau
import fr.meudo.fotaesp32.wifi.PointDAccesEsp32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FichierChoisi(val uri: Uri, val nom: String, val octets: ByteArray, val analyse: AnalyseFirmware)

data class Verification(val bloquante: Boolean, val texte: String)

data class EtatEnvoi(
    val enCours: Boolean = false,
    val envoyes: Long = 0,
    val total: Long = 0,
    val message: String = "",
    val reussi: Boolean? = null,
)

class FotaViewModel(application: Application) : AndroidViewModel(application) {

    private val contexte: Context get() = getApplication()
    private val memoire = application.getSharedPreferences("fota", Context.MODE_PRIVATE)
    private val scanner = ScannerBle(application)
    private val decouverte = DecouverteReseau(application)
    private val pointDAcces = PointDAccesEsp32(application)

    // ─────────── état affiché ───────────
    val appareils = mutableStateListOf<Appareil>()
    var recherche by mutableStateOf(false); private set
    var messageRecherche by mutableStateOf<String?>(null); private set
    var selection by mutableStateOf<Appareil?>(null); private set
    var info by mutableStateOf<InfoAppareil?>(null); private set
    var etatLiaison by mutableStateOf(""); private set
    var cle by mutableStateOf("")
    var fichier by mutableStateOf<FichierChoisi?>(null); private set
    var parWifi by mutableStateOf(true)
    var accepterLesAvertissements by mutableStateOf(false)
    var envoi by mutableStateOf(EtatEnvoi()); private set
    val journal = mutableStateListOf<String>()

    val wifiPossible: Boolean get() = pointDAcces.possible

    private var session: SessionBle? = null
    private var liaison: Job? = null
    private var travail: Job? = null
    private var finDeRecherche: Job? = null
    private var ferme = true
    private var enArrierePlan = false

    /** true si l'appli a allumé elle-même le Bluetooth du téléphone (il est rééteint à la fermeture si possible). */
    var bluetoothAllumeParLAppli = false

    // ─────────────────────────────── ouverture / fermeture de l'appli ───────────────────────────────

    /** L'appli est à l'écran : on reprend là où on en était. */
    fun ouvrir() {
        enArrierePlan = false
        if (!ferme) return
        ferme = false
        val a = selection
        if (a != null) connecter(a) else demarrerRecherche()
    }

    /**
     * L'appli est fermée (ou passe en arrière-plan) : Bluetooth et Wi-Fi sont tous rendus, rien ne tourne
     * en arrière-plan. Une mise à jour déjà lancée va jusqu'au bout, puis tout se ferme.
     */
    fun fermer() {
        enArrierePlan = true
        if (envoi.enCours) return
        toutFermer()
    }

    private fun toutFermer() {
        ferme = true
        arreterRecherche()
        liaison?.cancel()
        travail?.cancel()
        session?.fermer()
        session = null
        pointDAcces.quitter()   // le téléphone quitte le Wi-Fi de l'ESP32, qui le referme aussitôt
        if (bluetoothAllumeParLAppli) {
            bluetoothAllumeParLAppli = false
            eteindreLeBluetoothDuTelephone()
        }
        if (selection != null) etatLiaison = "Liaison fermée (appli en arrière-plan)."
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun eteindreLeBluetoothDuTelephone() {
        // Possible seulement jusqu'à Android 12 ; Android 13 et plus l'interdit aux applis.
        if (android.os.Build.VERSION.SDK_INT < 33) runCatching { fr.meudo.fotaesp32.ble.adaptateurBluetooth(contexte)?.disable() }
    }

    override fun onCleared() {
        toutFermer()
        super.onCleared()
    }

    // ─────────────────────────────── recherche ───────────────────────────────

    fun demarrerRecherche() {
        if (ferme) return
        arreterRecherche()
        appareils.removeAll { it.parBluetooth }
        messageRecherche = scanner.demarrer { a -> viewModelScope.launch { ajouter(a) } }
        decouverte.demarrer { a -> viewModelScope.launch { ajouter(a) } }
        recherche = true
        finDeRecherche = viewModelScope.launch {
            delay(20_000)   // la recherche s'arrête seule : on ne garde pas la radio occupée
            arreterRecherche()
        }
    }

    fun arreterRecherche() {
        finDeRecherche?.cancel()
        scanner.arreter()
        decouverte.arreter()
        recherche = false
    }

    private fun ajouter(a: Appareil) {
        val i = appareils.indexOfFirst { it.identifiant == a.identifiant }
        if (i >= 0) appareils[i] = a else appareils.add(a)
    }

    fun ajouterParAdresse(adresse: String) {
        val hote = adresse.trim().removePrefix("http://").substringBefore('/').substringBefore(':')
        if (hote.isEmpty()) return
        viewModelScope.launch {
            try {
                val i = ClientHttp.info(null, hote, ProtocoleFota.PORT_HTTP)
                ajouter(Appareil(nom = i.nom, hote = hote, version = i.version, puce = i.puce))
                messageRecherche = null
            } catch (e: Exception) {
                messageRecherche = "Aucun ESP32 FOTA à l'adresse $hote (${e.message})."
            }
        }
    }

    // ─────────────────────────────── appareil choisi ───────────────────────────────

    fun choisir(a: Appareil) {
        arreterRecherche()
        selection = a
        info = null
        fichier = null
        envoi = EtatEnvoi()
        accepterLesAvertissements = false
        journal.clear()
        cle = memoire.getString("cle:${a.identifiant}", "") ?: ""
        parWifi = a.parBluetooth && wifiPossible
        connecter(a)
    }

    fun retour() {
        if (envoi.enCours) return
        liaison?.cancel()
        session?.fermer()
        session = null
        selection = null
        info = null
        fichier = null
        demarrerRecherche()
    }

    private fun connecter(a: Appareil) {
        liaison?.cancel()
        liaison = viewModelScope.launch {
            etatLiaison = if (a.parBluetooth) "Connexion Bluetooth…" else "Connexion par la box…"
            try {
                val i = lireInfo(a)
                info = i
                etatLiaison = "Connecté" + if (a.parBluetooth) " en Bluetooth" else " par la box (${a.hote})"
                if (i.mac.isNotEmpty()) {
                    memoire.getString("cle:${i.mac}", null)?.let { if (cle.isEmpty()) cle = it }
                    if (fichier == null) memoire.getString("fichier:${i.mac}", null)?.let { charger(Uri.parse(it), silencieux = true) }
                }
                if (!i.wifi) parWifi = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                etatLiaison = "❌ ${e.message}"
            }
        }
    }

    private suspend fun lireInfo(a: Appareil): InfoAppareil {
        if (!a.parBluetooth) return ClientHttp.info(null, a.hote!!, a.port)
        val s = session?.takeIf { it.connecte } ?: SessionBle(contexte, a.adresseBle!!).also {
            session?.fermer()
            session = it
            it.connecter()
        }
        return s.lireInfo()
    }

    // ─────────────────────────────── fichier ───────────────────────────────

    fun fichierChoisi(uri: Uri) {
        runCatching {
            contexte.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        accepterLesAvertissements = false
        charger(uri, silencieux = false)
    }

    /** Relit le dernier fichier (pratique après une nouvelle compilation au même endroit). */
    fun relireLeFichier() {
        fichier?.let { charger(it.uri, silencieux = false) }
    }

    private fun charger(uri: Uri, silencieux: Boolean) {
        viewModelScope.launch {
            try {
                val (nom, octets) = withContext(Dispatchers.IO) {
                    var nom = "firmware.bin"
                    contexte.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (c.moveToFirst() && i >= 0) nom = c.getString(i) ?: nom
                    }
                    val o = contexte.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IOException("fichier illisible")
                    if (o.size > 16 * 1024 * 1024) throw IOException("fichier trop gros")
                    nom to o
                }
                val analyse = withContext(Dispatchers.Default) { Firmware.analyser(octets) }
                fichier = FichierChoisi(uri, nom, octets, analyse)
                info?.mac?.takeIf { it.isNotEmpty() }?.let { memoire.edit().putString("fichier:$it", uri.toString()).apply() }
            } catch (e: Exception) {
                if (!silencieux) noter("❌ Fichier : ${e.message}")
            }
        }
    }

    fun verifications(): List<Verification> {
        val f = fichier ?: return emptyList()
        val a = f.analyse
        val i = info
        val liste = mutableListOf<Verification>()
        a.probleme?.let { liste += Verification(true, it); return liste }
        if (i != null) {
            if (i.puceId >= 0 && a.puceId != i.puceId) {
                liste += Verification(true, "Firmware compilé pour un ${a.puce}, mais cet appareil est un ${i.puce}.")
            }
            if (i.libre > 0 && a.taille > i.libre) {
                liste += Verification(true, "Fichier trop gros (${ko(a.taille)}) pour la place disponible (${ko(i.libre)}).")
            }
            if (a.projet != null && i.projet != "?" && a.projet != i.projet) {
                liste += Verification(false, "Ce fichier est le projet « ${a.projet} », l'appareil fait tourner « ${i.projet} ».")
            }
        }
        if (a.projet == null) {
            liste += Verification(false,
                "Ce firmware n'inclut pas la bibliothèque FotaUniverselle : après l'envoi, l'appli ne pourra plus " +
                    "mettre à jour cet appareil (retour à l'USB).")
        }
        return liste
    }

    // ─────────────────────────────── envoi ───────────────────────────────

    fun envoyer() {
        val a = selection ?: return
        val f = fichier ?: return
        val verifs = verifications()
        if (verifs.any { it.bloquante }) return
        if (verifs.isNotEmpty() && !accepterLesAvertissements) return
        if (envoi.enCours) return

        memoire.edit().putString("cle:${a.identifiant}", cle).apply()
        info?.mac?.takeIf { it.isNotEmpty() }?.let { memoire.edit().putString("cle:$it", cle).apply() }

        travail = viewModelScope.launch {
            val debut = System.currentTimeMillis()
            envoi = EtatEnvoi(enCours = true, total = f.octets.size.toLong(), message = "Préparation…")
            try {
                when {
                    !a.parBluetooth -> {
                        noter("Envoi par la box à ${a.hote}…")
                        envoyerParHttp(null, a.hote!!, a.port, f)
                    }
                    parWifi && info?.wifi == true && wifiPossible -> envoyerParLeWifiDeLEsp32(a, f)
                    else -> envoyerParBluetooth(a, f)
                }
                val secondes = (System.currentTimeMillis() - debut) / 1000
                noter("Fichier accepté en $secondes s, l'ESP32 redémarre.")
                envoi = envoi.copy(message = "Fichier accepté. L'ESP32 redémarre…")
                verifierApresRedemarrage(a, f)
            } catch (e: CancellationException) {
                envoi = EtatEnvoi(message = "Envoi interrompu (appli fermée). L'ancien firmware reste en place.", reussi = false)
                throw e
            } catch (e: Exception) {
                noter("❌ ${e.message}")
                envoi = EtatEnvoi(message = "❌ Échec : ${e.message}\nL'ancien firmware reste en place.", reussi = false)
            } finally {
                pointDAcces.quitter()
                if (enArrierePlan) toutFermer()
            }
        }
    }

    private fun progression(envoyes: Long) {
        viewModelScope.launch(Dispatchers.Main) {
            val t = envoi.total
            envoi = envoi.copy(envoyes = envoyes,
                message = if (envoyes >= t) "Fichier envoyé, l'ESP32 vérifie l'image…" else "Envoi : ${envoyes * 100 / t} %")
        }
    }

    private suspend fun sessionConnectee(a: Appareil): SessionBle {
        session?.takeIf { it.connecte }?.let { return it }
        session?.fermer()
        val s = SessionBle(contexte, a.adresseBle!!)
        session = s
        s.connecter()
        return s
    }

    private suspend fun envoyerParBluetooth(a: Appareil, f: FichierChoisi) {
        noter("Envoi par Bluetooth…")
        val s = sessionConnectee(a)
        noter("MTU ${s.mtu} : morceaux de ${(s.mtu - 3).coerceIn(20, 512)} octets.")
        s.envoyerFirmware(f.octets, f.analyse.md5, cle) { progression(it) }
    }

    private suspend fun envoyerParHttp(reseau: Network?, hote: String, port: Int, f: FichierChoisi) {
        val erreur = ClientHttp.envoyerFirmware(reseau, hote, port, cle, f.analyse.md5, f.octets) { progression(it) }
        if (erreur != null) throw IOException(erreur)
    }

    /**
     * Wi-Fi temporaire de l'ESP32 : demandé par Bluetooth, puis le Bluetooth est coupé (les deux radios
     * partagent l'antenne) et le fichier part en HTTP. Si le Wi-Fi échoue, on repasse par le Bluetooth.
     */
    private suspend fun envoyerParLeWifiDeLEsp32(a: Appareil, f: FichierChoisi) {
        noter("Demande du Wi-Fi de l'ESP32…")
        val s = sessionConnectee(a)
        val r = s.ordre("WIFI ${cle.ifEmpty { "-" }}", 15_000)
        val champs = r.split(' ')
        if (!r.startsWith("WIFI ") || champs.size < 5) {
            if (r.contains("clé", ignoreCase = true)) throw IOException(SessionBle.refus(r))
            noter("Wi-Fi refusé (${SessionBle.refus(r)}), envoi par Bluetooth.")
            envoyerParBluetooth(a, f)
            return
        }
        val (nom, mdp, ip) = Triple(champs[1], champs[2], champs[3])
        val port = champs[4].toIntOrNull() ?: ProtocoleFota.PORT_HTTP
        s.fermer()
        session = null
        noter("Connexion au Wi-Fi « $nom »…")
        envoi = envoi.copy(message = "Connexion au Wi-Fi de l'ESP32 (accepte la demande d'Android)…")
        val echec = pointDAcces.rejoindre(nom, mdp)
            ?: ClientHttp.attendre(pointDAcces.reseau, ip, port)?.let { raison ->
                if (pointDAcces.vpnActif()) "un VPN est actif sur ce téléphone, désactive-le pendant la mise à jour ($raison)"
                else "l'ESP32 ne répond pas sur son Wi-Fi ($raison)"
            }
        if (echec != null) {
            pointDAcces.quitter()
            noter("Wi-Fi : $echec. Envoi par Bluetooth.")
            envoyerParBluetooth(a, f)
            return
        }
        noter("Envoi par Wi-Fi…")
        val erreur = ClientHttp.envoyerFirmware(pointDAcces.reseau, ip, port, cle, f.analyse.md5, f.octets) { progression(it) }
        pointDAcces.quitter()
        if (erreur == null) return
        if (erreur.startsWith("l'ESP32 a refusé")) throw IOException(erreur)   // refus : inutile de réessayer
        noter("Wi-Fi : $erreur. Envoi par Bluetooth.")
        envoyerParBluetooth(a, f)
    }

    /** Relit la version après le redémarrage pour confirmer que le nouveau firmware tourne. */
    private suspend fun verifierApresRedemarrage(a: Appareil, f: FichierChoisi) {
        session?.fermer()
        session = null
        delay(5_000)
        var nouvelle: InfoAppareil? = null
        for (essai in 1..6) {
            nouvelle = runCatching { lireInfo(a) }.getOrNull()
            if (nouvelle != null) break
            session?.fermer()
            session = null
            delay(3_000)
        }
        if (nouvelle == null) {
            envoi = EtatEnvoi(message = "✅ Firmware accepté. L'appareil ne répond pas encore : vérifie qu'il a bien redémarré.",
                reussi = true)
            return
        }
        info = nouvelle
        etatLiaison = "Connecté" + if (a.parBluetooth) " en Bluetooth" else " par la box (${a.hote})"
        val attendue = f.analyse.date
        envoi = if (attendue == null || nouvelle.date == attendue) {
            noter("Redémarré en version ${nouvelle.version}.")
            EtatEnvoi(message = "✅ Mise à jour réussie : ${nouvelle.projet} ${nouvelle.version} (compilé le ${nouvelle.date}).",
                reussi = true)
        } else {
            noter("⚠ L'appareil tourne encore sur ${nouvelle.version} (${nouvelle.date}).")
            EtatEnvoi(message = "⚠ L'appareil a redémarré sur l'ancien firmware (${nouvelle.version}, ${nouvelle.date}). " +
                "Le nouveau a peut-être été refusé au démarrage.", reussi = false)
        }
    }

    private fun noter(texte: String) {
        val heure = SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date())
        journal.add(0, "$heure  $texte")
        if (journal.size > 100) journal.removeAt(journal.lastIndex)
    }

    companion object {
        fun ko(octets: Long): String = if (octets < 1024) "$octets o" else String.format(Locale.FRANCE, "%.1f Ko", octets / 1024.0)
    }
}
