package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import android.graphics.Bitmap

/** Relie le lecteur de notifications Google Maps au service Bluetooth (même processus). */
object NavBridge {
    @Volatile
    var service: NavBleService? = null

    /** Taille d'icône demandée par l'ESP32 (« HELLO 288 », « HELLO 144 » pour le petit écran). */
    @Volatile
    var iconSize = Protocol.ICON_SIZE

    @Volatile
    var lastNav: NavUpdate? = null
        private set

    /** Carte et version du firmware annoncées par l'ESP32 (« HELLO 144 esp32_2424s012 1a2b3c4 »), null si inconnues. */
    @Volatile
    var espBoard: String? = null

    @Volatile
    var espVersion: String? = null

    /** Mise à jour du firmware par Bluetooth : progression en %, -1 si aucune en cours. */
    @Volatile
    var otaProgress = -1

    /** Résultat de la dernière mise à jour (vide si aucune). */
    @Volatile
    var otaStatus = ""

    // ---- Diagnostic (affiché dans l'appli, pour vérifier ce qui est reçu de Google Maps et envoyé à l'ESP32)

    /** Texte brut de la dernière notification Google Maps et ce qui en a été compris. */
    @Volatile
    var lastRaw: String = "Aucune notification de guidage Google Maps reçue."

    @Volatile
    var lastRawTime = 0L

    /** Image du carrefour telle que reçue de Google Maps. */
    @Volatile
    var lastIconBitmap: Bitmap? = null

    /** Relevé complet de la dernière notification de guidage (tous ses champs et textes affichés). */
    @Volatile
    var lastDump: String = ""

    /** Images trouvées dans l'affichage de la notification (flèche principale, « puis »…). */
    @Volatile
    var lastViewImages: List<Bitmap> = emptyList()

    @Volatile
    var bleStatus: String = "Service arrêté"

    // ---- Lecture de l'écran de Google Maps (service d'accessibilité, facultatif)

    @Volatile
    var screenReaderOn = false

    /** Éléments affichés par Maps : type, identifiant, texte, description, position et taille. */
    @Volatile
    var screenDump: String = ""

    @Volatile
    var screenDumpTime = 0L

    /** Haut de l'écran de Maps, réduit, pour situer les flèches de voies. */
    @Volatile
    var screenShot: Bitmap? = null

    /** Indication « puis » lue à l'écran de Maps (« Puis Prendre vers A8 complètement à gauche »), vide sinon. */
    @Volatile
    var thenText: String = ""

    /** Petite flèche « puis » découpée à l'écran de Maps (blanche sur fond transparent). */
    @Volatile
    var thenBitmap: Bitmap? = null

    /** Dernière lecture de l'écran de Maps (le « puis » n'est fiable que si Maps est affiché). */
    @Volatile
    var screenSeen = 0L

    /** Flèches de voies découpées à l'écran de Maps (blanc = voie conseillée, gris = autre), null sinon. */
    @Volatile
    var lanesBitmap: Bitmap? = null

    fun onLanes(bitmap: Bitmap?) {
        lanesBitmap = bitmap
        service?.sendThen()
    }

    fun onThen(text: String, bitmap: Bitmap?) {
        thenText = text
        thenBitmap = bitmap
        service?.sendThen()
    }

    fun onNav(update: NavUpdate) {
        lastNav = update
        service?.sendNav(update)
    }

    /** Données de trajet de Google Maps (écran data de l'ESP32). */
    @Volatile
    var mapsInfo: MapsInfo? = null

    fun onMapsInfo(info: MapsInfo) {
        mapsInfo = info
        service?.sendData()
    }

    fun onNavEnded() {
        if (lastNav == null) return
        lastNav = null
        mapsInfo = null
        service?.sendNavEnd()
    }
}
