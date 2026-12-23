package fr.meudo.motoesp32.indicateur

import fr.meudo.motoesp32.R

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.text.DateFormat
import java.util.Date

/**
 * Réglages et diagnostic (menu de l'écran d'accueil) : accorder les autorisations une fois, ensuite
 * tout est automatique (le service tourne en arrière-plan et redémarre avec le téléphone).
 */
class IndicateurReglagesActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var btnPerms: Button
    private lateinit var btnNotif: Button
    private lateinit var btnRestricted: Button
    private lateinit var restrictedHint: TextView
    private lateinit var btnOverlay: Button
    private lateinit var btnBackground: Button
    private lateinit var btnBattery: Button

    private lateinit var diagText: TextView
    private lateinit var diagIcon: ImageView
    private lateinit var diagViewImages: LinearLayout
    private lateinit var diagDump: TextView
    private lateinit var screenStatus: TextView
    private lateinit var btnScreenReader: Button
    private lateinit var screenShot: ImageView
    private lateinit var thenImage: ImageView
    private lateinit var lanesImage: ImageView
    private lateinit var screenDump: TextView
    private var shownViewImages: List<android.graphics.Bitmap>? = null
    private val handler = Handler(Looper.getMainLooper())
    private val diagTick = object : Runnable {
        override fun run() {
            refreshDiagnostic()
            handler.postDelayed(this, 2000)
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Réglages et diagnostic"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        status = TextView(this).apply { textSize = 16f; setPadding(0, 0, 0, pad) }
        col.addView(status)

        btnPerms = button(col, "1. Autoriser Bluetooth, position et notifications") {
            permLauncher.launch(Permissions.runtimeList().toTypedArray())
        }
        btnNotif = button(col, "2. Autoriser la lecture des notifications (Google Maps)") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        // Android 13+ bloque cet accès pour les applis installées depuis un APK (« paramètre restreint »).
        restrictedHint = TextView(this).apply {
            text = "Si Android répond « paramètre indisponible » ou « restreint » : ouvrez la fiche de l'appli " +
                "ci-dessous, touchez ⋮ en haut à droite puis « Autoriser les paramètres restreints », " +
                "et revenez toucher le bouton 2."
            setPadding(0, pad / 2, 0, pad / 2)
            col.addView(this)
        }
        btnRestricted = button(col, "Ouvrir la fiche de l'appli (paramètres restreints)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        btnOverlay = button(col, "3. Autoriser l'ouverture automatique de Google Maps") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        btnBackground = button(col, "4. Position « Toujours autoriser » (conseillé)") {
            if (Build.VERSION.SDK_INT >= 29) permLauncher.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
        }
        btnBattery = button(col, "5. Ne pas restreindre la batterie (conseillé)") { askBattery() }
        button(col, "Ouvrir Google Maps") {
            val intent = packageManager.getLaunchIntentForPackage(Protocol.MAPS_PACKAGE)
            if (intent != null) startActivity(intent)
            else startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${Protocol.MAPS_PACKAGE}")))
        }

        addDiagnostic(col, pad)
        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onResume() {
        super.onResume()
        refresh()
        handler.post(diagTick)
    }

    override fun onPause() {
        handler.removeCallbacks(diagTick)
        super.onPause()
    }

    // ------------------------------------------------------------ Diagnostic

    /** Ce que l'appli reçoit de Google Maps et envoie à l'ESP32, pour vérifier sur le terrain. */
    private fun addDiagnostic(col: LinearLayout, pad: Int) {
        col.addView(TextView(this).apply {
            text = "Diagnostic"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, pad * 2, 0, pad / 2)
        })
        diagText = TextView(this).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        col.addView(diagText)
        col.addView(caption("Image du carrefour reçue de Google Maps", pad))
        diagIcon = square(pad).apply { setBackgroundColor(Color.GRAY) }  // flèche claire ou foncée : visible dans les deux cas
        col.addView(diagIcon)
        col.addView(caption("Images de l'affichage de la notification", pad))
        diagViewImages = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(diagViewImages)
        col.addView(caption("Contenu complet de la notification", pad))
        diagDump = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        col.addView(diagDump)

        // Lecture de l'écran de Maps (flèches de voies, « puis ») : facultative, à activer par l'utilisateur.
        col.addView(caption("Écran de Google Maps (flèches de voies, « puis »)", pad))
        screenStatus = TextView(this).apply { textSize = 13f }
        col.addView(screenStatus)
        btnScreenReader = button(col, "Activer la lecture de l'écran de Maps (Accessibilité)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        thenImage = ImageView(this).apply {
            val size = (72 * resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size)
            setBackgroundColor(Color.DKGRAY)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        col.addView(thenImage)
        lanesImage = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (64 * resources.displayMetrics.density).toInt())
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        col.addView(lanesImage)
        screenShot = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_START
        }
        col.addView(screenShot)
        screenDump = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        col.addView(screenDump)
    }

    private fun caption(label: String, pad: Int) = TextView(this).apply {
        text = label
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, pad, 0, pad / 4)
    }

    private fun square(pad: Int): ImageView {
        val size = (240 * resources.displayMetrics.density).toInt()
        return ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(size, size)
            setBackgroundColor(Color.BLACK)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(pad / 4, pad / 4, pad / 4, pad / 4)
        }
    }

    private fun refreshDiagnostic() {
        val fmt = DateFormat.getTimeInstance(DateFormat.MEDIUM)
        fun time(t: Long) = if (t == 0L) "" else " (à ${fmt.format(Date(t))})"
        val nav = NavBridge.lastNav
        diagText.text = buildString {
            appendLine("Bluetooth : ${NavBridge.bleStatus}")
            appendLine("Guidage en cours : ${if (nav != null) "oui, ${nav.dist} ${nav.unit}" else "non"}")
            appendLine()
            appendLine("Dernière notification Google Maps${time(NavBridge.lastRawTime)} :")
            append(NavBridge.lastRaw)
        }
        diagIcon.setImageBitmap(NavBridge.lastIconBitmap)
        diagDump.text = NavBridge.lastDump.ifEmpty { "Aucune notification de guidage reçue." }
        val on = NavBridge.screenReaderOn
        btnScreenReader.visibility = if (on) View.GONE else View.VISIBLE
        screenStatus.text = if (on) {
            "✅ Lecture active. Laissez Google Maps affiché pendant un guidage" +
                (if (NavBridge.screenDumpTime != 0L) ", dernier relevé${time(NavBridge.screenDumpTime)}." else ".")
        } else {
            "Désactivée. Touchez le bouton, choisissez « Indicateur MAPs » dans Applications installées et " +
                "activez-le. Si c'est grisé : Réglages > Applications > Indicateur MAPs, ⋮ en haut à droite, " +
                "« Autoriser les paramètres restreints », puis réessayez."
        }
        if (on) screenStatus.append("\nPuis : " + NavBridge.thenText.ifEmpty { "aucun" } +
            if (NavBridge.thenText.isNotEmpty() && NavBridge.thenBitmap == null) " (flèche non trouvée)" else "")
        thenImage.setImageBitmap(NavBridge.thenBitmap)
        thenImage.visibility = if (NavBridge.thenBitmap != null) View.VISIBLE else View.GONE
        lanesImage.setImageBitmap(NavBridge.lanesBitmap)
        lanesImage.visibility = if (NavBridge.lanesBitmap != null) View.VISIBLE else View.GONE
        screenShot.setImageBitmap(NavBridge.screenShot)
        screenDump.text = NavBridge.screenDump
        val images = NavBridge.lastViewImages
        if (images !== shownViewImages) {
            shownViewImages = images
            diagViewImages.removeAllViews()
            val size = (72 * resources.displayMetrics.density).toInt()
            for (b in images) diagViewImages.addView(ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply { rightMargin = size / 8 }
                setBackgroundColor(Color.GRAY)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(b)
            })
        }
    }

    private fun button(parent: LinearLayout, label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            setOnClickListener { onClick() }
            parent.addView(this)
        }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        )
    }

    private fun refresh() {
        val perms = Permissions.runtimeGranted(this)
        val notif = Permissions.notificationAccessGranted(this)
        val overlay = Permissions.overlayGranted(this)
        val bg = Permissions.backgroundLocationGranted(this)
        val battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

        btnPerms.visibility = if (perms) View.GONE else View.VISIBLE
        btnNotif.visibility = if (notif) View.GONE else View.VISIBLE
        val restricted = if (!notif && Build.VERSION.SDK_INT >= 33) View.VISIBLE else View.GONE
        restrictedHint.visibility = restricted
        btnRestricted.visibility = restricted
        btnOverlay.visibility = if (overlay) View.GONE else View.VISIBLE
        btnBackground.visibility = if (bg || !perms) View.GONE else View.VISIBLE
        btnBattery.visibility = if (battery) View.GONE else View.VISIBLE

        if (Permissions.bluetoothGranted(this)) NavBleService.start(this)

        fun ok(b: Boolean) = if (b) "✅" else "❌"
        status.text = buildString {
            appendLine("Indicateur de direction Google Maps")
            appendLine()
            appendLine("${ok(perms)} Bluetooth / position / notifications")
            appendLine("${ok(notif)} Lecture des notifications Google Maps")
            appendLine("${ok(overlay)} Ouverture automatique de Google Maps")
            appendLine("${ok(bg)} Position en arrière-plan")
            appendLine("${ok(battery)} Pas de restriction batterie")
            appendLine()
            if (perms && notif) {
                append("Le service tourne : allumez l'ESP32, il trouvera ce téléphone tout seul. ")
                append("Lancez un itinéraire dans Google Maps pour voir les indications.")
            } else {
                append("Accordez les autorisations ci-dessous.")
            }
        }
    }
}
