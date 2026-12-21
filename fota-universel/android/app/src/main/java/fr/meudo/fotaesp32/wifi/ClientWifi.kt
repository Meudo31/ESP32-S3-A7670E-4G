package fr.meudo.fotaesp32.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import fr.meudo.fotaesp32.Appareil
import fr.meudo.fotaesp32.InfoAppareil
import fr.meudo.fotaesp32.ProtocoleFota
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.ArrayDeque

/** ESP32 annoncés sur le réseau de la box (mDNS _fotaesp32._tcp). Arrêtée à la fermeture de l'appli. */
class DecouverteReseau(context: Context) {

    private val nsd = context.getSystemService(NsdManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var verrouMulticast: WifiManager.MulticastLock? = null
    private var ecouteur: NsdManager.DiscoveryListener? = null
    private val aResoudre = ArrayDeque<NsdServiceInfo>()
    private var resolutionEnCours = false
    private var surTrouve: ((Appareil) -> Unit)? = null

    fun demarrer(surTrouve: (Appareil) -> Unit) {
        arreter()
        this.surTrouve = surTrouve
        // Certains téléphones ignorent le multicast (donc le mDNS) sans ce verrou.
        verrouMulticast = runCatching {
            wifi?.createMulticastLock("fota-esp32")?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        val e = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {}
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                synchronized(aResoudre) { aResoudre.add(info) }
                resoudreLeSuivant()
            }
        }
        ecouteur = e
        runCatching { nsd.discoverServices(ProtocoleFota.SERVICE_MDNS, NsdManager.PROTOCOL_DNS_SD, e) }
    }

    // Android ne résout qu'un service à la fois.
    @Suppress("DEPRECATION")
    private fun resoudreLeSuivant() {
        val info = synchronized(aResoudre) {
            if (resolutionEnCours || aResoudre.isEmpty()) return
            resolutionEnCours = true
            aResoudre.poll()
        } ?: return
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) { suivant() }
            override fun onServiceResolved(i: NsdServiceInfo) {
                val hote = i.host?.hostAddress
                if (hote != null) {
                    val txt = i.attributes
                    fun t(cle: String) = txt[cle]?.let { String(it, Charsets.UTF_8) }
                    surTrouve?.invoke(
                        Appareil(nom = t("nom") ?: i.serviceName, hote = hote, port = i.port, version = t("version"), puce = t("puce")),
                    )
                }
                suivant()
            }
            private fun suivant() {
                synchronized(aResoudre) { resolutionEnCours = false }
                resoudreLeSuivant()
            }
        })
    }

    fun arreter() {
        ecouteur?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        ecouteur = null
        synchronized(aResoudre) { aResoudre.clear(); resolutionEnCours = false }
        verrouMulticast?.let { runCatching { it.release() } }
        verrouMulticast = null
        surTrouve = null
    }
}

/**
 * Wi-Fi temporaire ouvert par l'ESP32 (à la demande de l'appli, par Bluetooth). Le téléphone s'y connecte
 * comme réseau local uniquement : sa connexion Internet reste sur la 4G. Android 10 et plus.
 * Le réseau est rendu dès la fin de l'envoi et à la fermeture de l'appli.
 */
class PointDAccesEsp32(context: Context) {

    private val connectivite = context.getSystemService(ConnectivityManager::class.java)
    private var rappel: ConnectivityManager.NetworkCallback? = null

    var reseau: Network? = null
        private set

    val possible: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** Renvoie null si le téléphone a rejoint le Wi-Fi, sinon la raison. */
    suspend fun rejoindre(nom: String, motDePasse: String): String? {
        if (!possible) return "Wi-Fi direct impossible avant Android 10"
        quitter()
        val trouve = CompletableDeferred<Network?>()
        val specificateur = WifiNetworkSpecifier.Builder().setSsid(nom).setWpa2Passphrase(motDePasse).build()
        val demande = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specificateur)
            .build()
        val r = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { reseau = network; trouve.complete(network) }
            override fun onUnavailable() { trouve.complete(null) }
            override fun onLost(network: Network) { if (reseau == network) reseau = null }
        }
        rappel = r
        connectivite.requestNetwork(demande, r)
        // La première fois, Android demande « Se connecter à FOTA-… ? » : on laisse 60 s pour accepter.
        val obtenu = withTimeoutOrNull(60_000) { trouve.await() }
        if (obtenu == null) {
            quitter()
            return "connexion au Wi-Fi de l'ESP32 refusée ou impossible (partage de connexion actif ?)"
        }
        return null
    }

    fun vpnActif(): Boolean = runCatching {
        @Suppress("DEPRECATION")
        connectivite.allNetworks.any {
            connectivite.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }.getOrDefault(false)

    fun quitter() {
        rappel?.let { runCatching { connectivite.unregisterNetworkCallback(it) } }
        rappel = null
        reseau = null
    }
}

/** Échanges HTTP avec la bibliothèque (port 8032). « reseau » : le Wi-Fi de l'ESP32, ou null pour la box. */
object ClientHttp {

    private fun url(hote: String, port: Int, chemin: String) =
        URL("http://" + (if (hote.contains(':')) "[$hote]" else hote) + ":$port$chemin")

    private fun ouvrir(reseau: Network?, hote: String, port: Int, chemin: String): HttpURLConnection {
        val u = url(hote, port, chemin)
        val c = (reseau?.openConnection(u) ?: u.openConnection()) as HttpURLConnection
        c.connectTimeout = 4_000
        c.readTimeout = 8_000
        return c
    }

    suspend fun info(reseau: Network?, hote: String, port: Int): InfoAppareil = withContext(Dispatchers.IO) {
        val c = ouvrir(reseau, hote, port, "/fota/info")
        try {
            if (c.responseCode != 200) error("réponse HTTP ${c.responseCode}")
            InfoAppareil.depuisJson(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }

    /** Attend que l'ESP32 réponde (jusqu'à ~20 s). Renvoie null si oui, sinon la raison du dernier échec. */
    suspend fun attendre(reseau: Network?, hote: String, port: Int, essais: Int = 20): String? {
        var raison = ""
        repeat(essais) {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val c = ouvrir(reseau, hote, port, "/ping")
                    c.connectTimeout = 2_500; c.readTimeout = 2_500
                    val code = c.responseCode
                    c.disconnect()
                    if (code == 200) null else "réponse HTTP $code"
                }.getOrElse { "${it.javaClass.simpleName} : ${it.message ?: "sans détail"}" }
            }
            if (r == null) return null
            raison = r
            delay(1_000)
        }
        return raison
    }

    /** Envoie le firmware. Renvoie null si l'ESP32 l'a accepté (il redémarre), sinon la raison. */
    suspend fun envoyerFirmware(
        reseau: Network?, hote: String, port: Int, cle: String, md5: String, octets: ByteArray, progression: (Long) -> Unit,
    ): String? = withContext(Dispatchers.IO) {
        runCatching {
            val limite = "----FotaESP32" + System.currentTimeMillis()
            val entete = ("--$limite\r\nContent-Disposition: form-data; name=\"firmware\"; filename=\"firmware.bin\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
            val fin = "\r\n--$limite--\r\n".toByteArray()
            val c = ouvrir(reseau, hote, port,
                "/fota/firmware?cle=" + URLEncoder.encode(cle, "UTF-8") + "&md5=$md5")
            c.requestMethod = "POST"
            c.doOutput = true
            c.readTimeout = 60_000   // l'ESP32 vérifie l'image avant de répondre
            c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$limite")
            c.setFixedLengthStreamingMode(entete.size.toLong() + octets.size + fin.size)
            c.outputStream.use { s ->
                s.write(entete)
                var position = 0
                while (position < octets.size) {
                    val n = minOf(8 * 1024, octets.size - position)
                    s.write(octets, position, n)
                    position += n
                    progression(position.toLong())
                }
                s.write(fin)
            }
            val code = c.responseCode
            val texte = (if (code == 200) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            c.disconnect()
            if (code == 200 && texte.trim() == "DONE") null else "l'ESP32 a refusé : " + texte.ifBlank { "erreur HTTP $code" }
        }.getOrElse { "liaison Wi-Fi perdue (${it.message})" }
    }
}
