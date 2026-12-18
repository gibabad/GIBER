package com.giber.mediasystem

import android.Manifest
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.DocumentsContract
import android.view.Gravity
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import java.util.UUID
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.json.JSONObject
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.Locale
import kotlin.math.roundToInt
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaCodecList
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.net.Inet4Address
import java.net.NetworkInterface
import android.view.Surface
import java.security.SecureRandom
import java.util.Collections
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wifi: WifiManager
    private lateinit var hotspotText: TextView
    private lateinit var serverText: TextView
    private lateinit var logText: TextView
    private lateinit var startAp: Button
    private lateinit var stopAp: Button
    private lateinit var startHttp: Button
    private lateinit var stopHttp: Button
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var pending = false
    private var generation = 0
    private var destroyed = false
    // GIBER_SECURITY_070: no plaintext remote control listener.
    private var serverEnabled = false
    // GIBER_SETUP_WIZARD_071: only onboarding progress is stored here.
    private val setupPrefs by lazy { getSharedPreferences("giber_setup", MODE_PRIVATE) }
    private var setupDialog: androidx.appcompat.app.AlertDialog? = null
    private var setupStatus: TextView? = null
    private var setupNext: Button? = null
    private var setupStep = 0
    private var setupStart: Button? = null
    private var setupExport: Button? = null
    private var revocationFailed = false
    private lateinit var audio: AudioManager
    private var brightness = 50
    private var restView: View? = null
    private var serverStarted = 0L
    private var secureServer: RemoteServer? = null
    private var directServer: RemoteServer? = null
    private val directWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var directEpoch = 0L
    private var directPending = false
    private var directRetryAt = 0L
    private var directRenewAt = 0L
    private val mdnsProbe by lazy { GiberMdnsProbe(applicationContext) }
    // GIBER_HARDWARE_072: never infer that an arbitrary private IPv4 is a hotspot.
    private val networkPrefs by lazy { getSharedPreferences("giber_network", MODE_PRIVATE) }
    private var hotspotIp: String? = null
    private val cameraFacings by lazy { GiberCamera.availableFacings() }
    private fun hasCamera(which: String) = which in cameraFacings
    private var nextNetworkCheck = 0L
    private val monitor by lazy { GiberCamera() }
    private var cameraAllowed = false
    private var cameraIndicator: TextView? = null
    private lateinit var monitorText: TextView
    private val monitorWatch = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (serverEnabled && SystemClock.elapsedRealtime() >= nextNetworkCheck) {
                nextNetworkCheck = SystemClock.elapsedRealtime() + 3000L
                reconcileMonitorNetwork()
            }
            if (monitor.expired()) { monitor.stop(); log("[CAM] Viewer disconnected") }
            updateCameraIndicator()
            visualLibrary.idle = foreground && mediaStatus == "idle" && monitor.state !in setOf("starting", "live")
            refreshDashboard()
            refreshSetupStatus()
            refreshKioskStatus()
            handler.postDelayed(this, 1000)
        }
    }
    private data class Clip(val id: String, val title: String, val uri: Uri)
    private val library = mutableListOf<Clip>()
    private val visualLibrary by lazy { GiberVisualLibrary(applicationContext) }
    private var canonicalKeys: Map<Uri, String> = emptyMap()
    private var indexedUris: List<Uri> = emptyList()
    private var indexGeneration = 0L
    private val favorites by lazy { getSharedPreferences("giber_media", MODE_PRIVATE).getStringSet("favorites", emptySet())?.toMutableSet() ?: mutableSetOf<String>() }
    private var folderLibrary: List<Clip> = emptyList()
    private val mediaFolders = linkedSetOf<Uri>()
    private var folderScanning = false
    private var folderRefreshPending = false
    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                mediaFolders.add(uri)
                saveMediaFolders()
                refreshFolderLibrary()
            } catch (e: Exception) { log("[MEDIA] Folder permission failed: ${e.javaClass.simpleName}") }
        }
    }
    private lateinit var libraryText: TextView
    private val mediaEngineDelegate = lazy { GiberMediaEngine(applicationContext) }
    private val mediaEngine by mediaEngineDelegate
    private var player: GiberMediaEngine.Session? = null
    private var playerFrame: FrameLayout? = null
    private var activeClip: Clip? = null
    private var mediaStatus = "idle"
    private var mediaError = ""
    private var foreground = false
    private var timerMinutes = 5
    private var timerDeadline = 0L
    private val timerStop = Runnable { stopMedia(); log("[MEDIA] Session timer expired") }
    private val pickVideos = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        var count = 0
        for (uri in uris) {
            if (library.any { it.uri == uri }) continue
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                } ?: "Video"
                library.add(Clip(UUID.randomUUID().toString(), name, uri)); count++
            } catch (e: Exception) { log("[MEDIA] Could not add document: ${e.javaClass.simpleName}") }
        }
        saveLibrary(); showLibrary(); log("[MEDIA] Added $count video(s)")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (appearance.light) setTheme(R.style.Theme_Giber_Appearance_Light)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        brightness = (Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) * 100f / 255).roundToInt().coerceIn(5,100)
        val bg = uiColor(16,21,28)
        val fg = uiColor(225,234,242)
        val muted = uiColor(170,185,202)
        val blue = uiColor(125,211,252)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bg); fitsSystemWindows = true; isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12),dp(6),dp(12),dp(12))
        }
        scroll.addView(root)
        dashboardRoot = scroll
        setContentView(scroll)
        onBackPressedDispatcher.addCallback(this,kioskBack)
        fun rounded(fill: Int, stroke: Int, radius: Int = 14) = android.graphics.drawable.GradientDrawable().apply {
            setColor(fill); cornerRadius = dp(radius).toFloat(); setStroke(dp(1),stroke)
        }
        fun label(parent: LinearLayout, value: String, size: Float = 15f, color: Int = fg, bold: Boolean = false): TextView = TextView(this).apply {
            text = value; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0,dp(2),0,dp(2)); parent.addView(this, LinearLayout.LayoutParams(-1,-2))
        }
        fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun card(parent: LinearLayout, title: String, sub: String, icon: Int): LinearLayout = column().apply {
            background = rounded(uiColor(32,40,50), uiColor(51,64,80))
            setPadding(dp(12),dp(6),dp(12),dp(10))
            parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(7) })
            val heading = label(this,title,18f,fg,true)
            heading.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,0,0,0)
            heading.compoundDrawablePadding = dp(8)
            if (sub.isNotEmpty()) label(this,sub,13f,muted)
        }
        fun button(parent: LinearLayout, value: String, secondary: Boolean = false, action: () -> Unit): Button = Button(this).apply {
            text = value; isAllCaps = false; textSize = 15f; minHeight = dp(48)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled),intArrayOf()),intArrayOf(uiColor(125,139,151),Color.WHITE)))
            backgroundTintList = null
            val states = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(-android.R.attr.state_enabled),rounded(uiColor(39,49,60),uiColor(51,64,80),10))
                addState(intArrayOf(android.R.attr.state_pressed),rounded(uiColor(54,91,115),blue,10))
                addState(intArrayOf(),rounded(if(secondary) uiColor(40,51,65) else uiColor(36,72,98),uiColor(76,101,124),10))
            }
            background = states; setPadding(dp(10),dp(8),dp(10),dp(8))
            setOnClickListener { action() }
            parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(5) })
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        root.addView(header, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(6) })
        val identity = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(identity, LinearLayout.LayoutParams(0,-2,1f))
        identity.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.giber_mark)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        },LinearLayout.LayoutParams(dp(44),dp(44)).apply { marginEnd = dp(8) })
        val brand = column()
        identity.addView(brand, LinearLayout.LayoutParams(0,-2,1f))
        label(brand,"GIBER",29f,fg,true)
        label(brand,appearance.name,16f,fg,true).apply { visibility = if (appearance.name == "GIBER") View.GONE else View.VISIBLE }
        label(brand,"Media & Monitor  /  v${GiberAppearance.installedVersion(this@MainActivity)}",12f,muted)
        val statusCol = column()
        header.addView(statusCol,LinearLayout.LayoutParams(0,-2,1f))
        dashboardStatus = label(statusCol,tr("Servidor detenido", "Server stopped"),15f,blue,true).apply { gravity = Gravity.END }
        dashboardTelemetry = label(statusCol,tr("Batería: —  |  Temperatura: —", "Battery: —  |  Temperature: —"),12f,muted).apply { gravity = Gravity.END }
        dashboardBattery = android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(uiColor(125,211,252))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(uiColor(51,64,80))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        statusCol.addView(dashboardBattery, LinearLayout.LayoutParams(-1,dp(6)).apply { topMargin = dp(2) })
        val cards = LinearLayout(this).apply { orientation = if(resources.configuration.screenWidthDp >= 600 || (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && resources.configuration.screenWidthDp >= 480)) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL }
        root.addView(cards,LinearLayout.LayoutParams(-1,-2))
        val left = column(); val right = column()
        if (cards.orientation == LinearLayout.HORIZONTAL) {
            cards.addView(left,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd = dp(5) })
            cards.addView(right,LinearLayout.LayoutParams(0,-2,1f).apply { marginStart = dp(5) })
        } else {
            cards.addView(left,LinearLayout.LayoutParams(-1,-2)); cards.addView(right,LinearLayout.LayoutParams(-1,-2))
        }
        fun actions(parent: LinearLayout): Pair<LinearLayout,LinearLayout> {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            parent.addView(row,LinearLayout.LayoutParams(-1,-2))
            val a = column(); val b = column()
            row.addView(a,LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd = dp(4) })
            row.addView(b,LinearLayout.LayoutParams(0,-2,1f).apply { marginStart = dp(4) })
            return Pair(a,b)
        }
        val serverCard = card(left,tr("Servidor local", "Local server"), tr("Control remoto desde tu navegador", "Remote control from your browser"),R.drawable.giber_icon_server)
        label(serverCard,"giber.local",23f,blue,true)
        label(serverCard,tr("HTTPS  •  Red local", "HTTPS  •  Local network"),13f,muted)
        // Retain the original detail view as a data holder, but never display bearer secrets by default.
        serverText = label(serverCard,tr("Servidor HTTPS detenido", "HTTPS server stopped"),13f,fg).apply { visibility = View.GONE }
        val (startCol, stopCol) = actions(serverCard)
        startHttp = button(startCol,tr("Iniciar", "Start")) { startServer() }
        stopHttp = button(stopCol,tr("Detener", "Stop"),true) { stopServer() }.apply { isEnabled = false }
        button(serverCard,tr("Conectar teléfono · QR", "Connect phone · QR"),true) { showPrivateConnection() }
        button(serverCard,tr("Seguridad / certificado", "Security / certificate"),true) { showSecurityOptions() }
        val network = card(left,tr("Red Wi-Fi", "Wi-Fi network"),tr("Hotspot nativo de Android", "Native Android hotspot"),R.drawable.giber_icon_wifi)
        button(network,tr("Configurar hotspot", "Configure hotspot")) { openHotspotSettings() }
        button(network,tr("Seleccionar red local", "Select local network"),true) { showNetworkSelection() }
        button(network,tr("Asistente de configuración", "Setup wizard"),true) { showSetupWizard(if (setupPrefs.getBoolean("complete",false)) 0 else setupPrefs.getInt("step",0)) }
        val media = card(right,tr("Biblioteca multimedia", "Media library"),tr("Memoria interna y microSD", "Internal storage and microSD"),R.drawable.giber_icon_media)
        libraryText = label(media,"0 videos",17f,fg,true)
        val (addCol, stopMediaCol) = actions(media)
        button(addCol,tr("Agregar videos", "Add videos")) { pickVideos.launch(arrayOf("video/*")) }
        button(stopMediaCol,tr("Detener", "Stop"),true) { stopMedia() }
        button(media,tr("Carpetas / actualizar", "Folders / refresh"),true) { showFolderOptions() }
        val cameraLabel = when {
            hasCamera("front") && hasCamera("rear") -> tr("Frontal / trasera • HTTPS", "Front / rear • HTTPS")
            hasCamera("front") -> tr("Frontal • HTTPS", "Front • HTTPS")
            hasCamera("rear") -> tr("Trasera • HTTPS", "Rear • HTTPS")
            else -> tr("Sin cámara compatible detectada", "No compatible camera detected")
        }
        val camera = card(right,"Baby Monitor",cameraLabel,R.drawable.giber_icon_camera)
        monitorText = label(camera,if (cameraFacings.isEmpty()) tr("Modo multimedia sin cámara", "Media-only mode") else tr("Monitor bloqueado", "Monitor locked"),15f,muted)
        val (enableCol, disableCol) = actions(camera)
        button(enableCol,tr("Habilitar", "Enable")) { enableMonitor() }.apply { isEnabled = cameraFacings.isNotEmpty() }
        button(disableCol,tr("Deshabilitar", "Disable"),true) { disableMonitor() }
        val automation = card(root,tr("Automatización", "Automation"),tr("Inicio y modo de uso", "Startup and usage mode"),R.drawable.giber_icon_tools)
        val (autoCol,kioskCol) = actions(automation)
        button(autoCol,tr("Arranque automático", "Automatic startup"),true) { showAutomation() }
        button(kioskCol,tr("Modo kiosco", "Kiosk mode"),true) { showKioskSetup() }
        val personalize = card(root,tr("Personalización","Personalization"),tr("Nombre, idioma y apariencia","Name, language and appearance"),R.drawable.giber_icon_tools)
        val (appearanceCol,aboutCol) = actions(personalize)
        button(appearanceCol,tr("Preferencias","Preferences"),true) { showAppearance() }
        button(aboutCol,tr("Acerca de GIBER","About GIBER"),true) { showAbout() }
        val advanced = column().apply { visibility = View.GONE }
        val toggle = button(root,tr("Modo ingeniería  ▾", "Engineering mode  ▾"),true) { }
        root.addView(advanced,LinearLayout.LayoutParams(-1,-2))
        toggle.setOnClickListener {
            val open = advanced.visibility != View.VISIBLE
            advanced.visibility = if(open) View.VISIBLE else View.GONE
            toggle.text = if(open) tr("Modo ingeniería  ▴", "Engineering mode  ▴") else tr("Modo ingeniería  ▾", "Engineering mode  ▾")
            if(open) scroll.post { scroll.smoothScrollTo(0,advanced.top) }
        }
        val engineering = card(advanced,tr("Diagnóstico", "Diagnostics"),tr("Opciones avanzadas y registro de eventos", "Advanced options and event log"),R.drawable.giber_icon_tools)
        label(engineering,"${Build.MODEL}  |  Android ${Build.VERSION.RELEASE}  |  API ${Build.VERSION.SDK_INT}",13f,muted)
        hotspotText = label(engineering,"App hotspot inactive (native Wi-Fi may be active)",14f,muted)
        startAp = button(engineering,tr("Iniciar hotspot de la app", "Start app hotspot"),true) { requestHotspot() }
        stopAp = button(engineering,tr("Detener hotspot de la app", "Stop app hotspot"),true) { stopHotspot() }.apply { isEnabled = false }
        button(engineering,tr("Actualizar direcciones", "Refresh addresses"),true) { showServer() }
        button(engineering,tr("Validar codecs", "Check codecs"),true) { codecs() }
        label(engineering,"SYSTEM LOG",16f,blue,true)
        logText = label(engineering,"[OK] Application initialized\n[--] Waiting for test execution...",13f,muted)
        logText.setTextIsSelectable(true)
        loadLibrary(); loadMediaFolders(); showLibrary(); refreshFolderLibrary()
        refreshDashboard()
        handler.post(monitorWatch)
        if (!setupPrefs.getBoolean("complete",false)) {
            handler.post { if (!destroyed && !isFinishing && setupDialog == null) showSetupWizard(setupPrefs.getInt("step",0)) }
        }
    }
    // GIBER_PERSONALIZATION_081: presentation preferences only.
    private val appearance by lazy { GiberAppearance.read(this) }
    private fun tr(es: String, en: String): String = if (appearance.english) en else es
    private fun uiColor(r: Int,g: Int,b: Int): Int = GiberAppearance.color(appearance.light,r,g,b)
    private fun showAppearance() {
        if (kioskView != null) return
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20),dp(10),dp(20),dp(10)) }
        fun label(value: String) { body.addView(TextView(this).apply { text = value; setTextColor(uiColor(225,234,242)); setPadding(0,dp(8),0,dp(4)) }) }
        val name = android.widget.EditText(this).apply {
            setSingleLine(true); filters = arrayOf(android.text.InputFilter.LengthFilter(40)); setText(appearance.name)
        }
        val langs = arrayOf("auto","es","en"); val themes = arrayOf("dark","light","auto")
        fun chooser(labels: Array<String>, index: Int): android.widget.Spinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, labels).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(index.coerceAtLeast(0))
        }
        val lang = chooser(arrayOf(tr("Automático (sistema)","Automatic (system)"),"Español","English"),langs.indexOf(appearance.language))
        val theme = chooser(arrayOf(tr("Oscuro","Dark"),tr("Claro","Light"),tr("Automático (sistema)","Automatic (system)")),themes.indexOf(appearance.theme))
        label(tr("Nombre del dispositivo","Device name")); body.addView(name)
        label(tr("Idioma de GIBER","GIBER language")); body.addView(lang)
        label(tr("Apariencia","Appearance")); body.addView(theme)
        label(tr("Los cambios reinician la interfaz y detienen video, cámara y HTTPS. Los certificados, QR y videos no cambian. Actualiza la página del teléfono después de reiniciar HTTPS.","Changes restart the interface and stop video, camera and HTTPS. Certificates, QR codes and videos do not change. Reload the phone page after restarting HTTPS."))
        val dialog = giberIdentityDialog().setTitle(tr("Personalización / idioma","Personalization / language"))
            .setView(ScrollView(this).apply { addView(body) }).setNegativeButton(tr("Cancelar","Cancel"),null)
            .setNeutralButton(tr("Restaurar","Reset"),null).setPositiveButton(tr("Guardar","Save"),null).create()
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener { name.setText("GIBER"); lang.setSelection(0); theme.setSelection(0) }
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val ok = getSharedPreferences(GiberAppearance.PREFS,MODE_PRIVATE).edit()
                .putString("name",GiberAppearance.cleanName(name.text.toString())).putString("language",langs[lang.selectedItemPosition.coerceIn(0,2)])
                .putString("theme",themes[theme.selectedItemPosition.coerceIn(0,2)]).commit()
            if (!ok) { toast(tr("No se pudo guardar la configuración","Could not save settings")); return@setOnClickListener }
            dialog.dismiss(); stopServer(); recreate()
        }
    }
    private fun showAbout() {
        val text = listOf("GIBER · v${GiberAppearance.installedVersion(this)}", "Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}", Build.MODEL,
            tr("Android mínimo: 13 (API 33)","Minimum Android: 13 (API 33)"),
            tr("Cámaras detectadas: ${cameraFacings.size}","Detected cameras: ${cameraFacings.size}"),
            tr("HTTPS local · Sin nube","Local HTTPS · No cloud"),
            tr("Licencia del código propio: MIT.", "Original GIBER code license: MIT."),
            tr("El monitor complementa, no sustituye la supervisión directa.","The monitor supplements, not replaces, direct supervision.")).joinToString("\n")
        giberIdentityDialog().setTitle(tr("Acerca de GIBER","About GIBER")).setMessage(text).setPositiveButton(tr("Cerrar","Close"),null).show()
    }

    // GIBER_AUTOMATION_080: opt-in only, no background activity launch or camera start.
    private val automationPrefs by lazy { getSharedPreferences("giber_automation", MODE_PRIVATE) }
    private var startupEvaluated = false
    private lateinit var dashboardRoot: ScrollView
    private var kioskView: FrameLayout? = null
    private var kioskStatus: TextView? = null
    private var kioskDigest: ByteArray? = null
    private var kioskSalt: ByteArray? = null
    private var kioskFailures = 0
    private var kioskRetryAt = 0L
    private var kioskRequestedPinning = false
    private var kioskDialog: androidx.appcompat.app.AlertDialog? = null
    private val kioskBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                playerFrame != null -> stopMedia()
                restView != null -> setRest(false)
                else -> requestKioskPin(true)
            }
        }
    }

    private fun toast(message: String) = android.widget.Toast.makeText(this,message,android.widget.Toast.LENGTH_LONG).show()
    private fun startupServer() {
        if (!foreground || destroyed || !setupPrefs.getBoolean("complete",false) ||
            !automationPrefs.getBoolean("auto_https",false) || networkPrefs.getString("interface",null).isNullOrBlank()) return
        if (!serverEnabled && !revocationFailed) {
            startServer(waitForNetwork = true)
            log("[AUTO] HTTPS armed for confirmed interface")
        }
    }
    private fun showAutomation() {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20),dp(10),dp(20),dp(10)) }
        fun note(value: String) { body.addView(TextView(this).apply { text = value; textSize = 14f; setTextColor(uiColor(225,234,242)); setPadding(0,dp(6),0,dp(6)) }) }
        fun action(value: String, f: () -> Unit) { body.addView(Button(this).apply { text = value; isAllCaps = false; setOnClickListener { f() } }) }
        val auto = android.widget.CheckBox(this).apply { text = tr("Iniciar HTTPS al abrir GIBER", "Start HTTPS when GIBER opens"); setTextColor(uiColor(225,234,242)); isChecked = automationPrefs.getBoolean("auto_https",false) }
        val boot = android.widget.CheckBox(this).apply { text = tr("Aviso después de reiniciar Android", "Notification after Android restarts"); setTextColor(uiColor(225,234,242)); isChecked = automationPrefs.getBoolean("boot_notice",false) }
        body.addView(auto); body.addView(boot)
        note(tr("HTTPS solo usa la interfaz confirmada. Si falta el hotspot, espera sin abrir puertos. Las cámaras y los videos no arrancan solos.", "HTTPS only uses the confirmed interface. If the hotspot is unavailable, it waits without opening ports. Cameras and videos never start automatically."))
        note(tr("Android limita el inicio de apps en segundo plano. El aviso de arranque abre GIBER con un toque. Para abrirlo como pantalla de inicio, selecciona GIBER explícitamente como app de inicio de Android (opcional).", "Android limits background app launches. Tap the boot notification to open GIBER. To use it as the home screen, explicitly select GIBER as the Android home app (optional)."))
        action(tr("Configurar app de inicio Android", "Configure Android home app")) { configureHomeApp() }
        action(tr("Ajustes de seguridad / fijar pantalla", "Security settings / screen pinning")) { runCatching { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }.onFailure { toast(tr("Abre los ajustes de seguridad de Android", "Open Android security settings")) } }
        val dialog = giberIdentityDialog().setTitle(tr("Automatización y arranque", "Automation and startup")).setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton(tr("Cancelar", "Cancel"),null).setPositiveButton(tr("Guardar", "Save"),null).create()
        dialog.show()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            if (auto.isChecked && (!setupPrefs.getBoolean("complete",false) || networkPrefs.getString("interface",null).isNullOrBlank())) {
                toast(tr("Finaliza el asistente y confirma la red local primero", "Complete setup and confirm the local network first")); return@setOnClickListener
            }
            if (!automationPrefs.edit().putBoolean("auto_https",auto.isChecked).putBoolean("boot_notice",boot.isChecked).commit()) {
                toast(tr("No se pudo guardar la configuración", "Could not save settings")); return@setOnClickListener
            }
            dialog.dismiss()
            if (boot.isChecked && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS),103)
            } else if (boot.isChecked && getSystemService(android.app.NotificationManager::class.java)?.areNotificationsEnabled() != true) {
                toast(tr("Habilita las notificaciones de GIBER en Android para recibir el aviso", "Enable GIBER notifications in Android to receive the notice"))
            }
            if (auto.isChecked) startupServer()
            if (!boot.isChecked) getSystemService(android.app.NotificationManager::class.java)?.cancel(800)
            log("[AUTO] Settings saved; auto HTTPS=${auto.isChecked}")
        }
    }
    private fun configureHomeApp() {
        giberIdentityDialog().setTitle(tr("App de inicio Android (opcional)", "Android home app (optional)"))
            .setMessage(tr("GIBER puede aparecer como opción de pantalla de inicio. Solo Android puede autorizar el cambio. Para volver al launcher original, regresa aquí y selecciónalo en los ajustes. Esto no activa el hotspot ni el kiosco automáticamente.", "GIBER can appear as a home screen option. Only Android can authorize the change. To restore the original launcher, return here and select it in settings. This does not start the hotspot or kiosk automatically."))
            .setNegativeButton(tr("Cancelar", "Cancel"),null).setPositiveButton(tr("Abrir selector", "Open selector")) { _,_ ->
                runCatching {
                    packageManager.setComponentEnabledSetting(android.content.ComponentName(packageName,"$packageName.GiberHome"),
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,PackageManager.DONT_KILL_APP)
                    startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                }.onFailure { toast(tr("Selecciona la app de inicio manualmente en Ajustes de Android", "Select the home app manually in Android Settings")) }
            }.show()
    }
    private fun syncImmersive() {
        if (destroyed) return
        val controller = androidx.core.view.WindowCompat.getInsetsController(window,window.decorView)
        if (kioskView != null || playerFrame != null || restView != null) {
            controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) syncImmersive()
    }
    private fun pinField(hintText: String) = android.widget.EditText(this).apply {
        hint = hintText; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        filters = arrayOf(android.text.InputFilter.LengthFilter(6)); setSingleLine(true)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }
    private fun pinHash(pin: String, salt: ByteArray): ByteArray = java.security.MessageDigest.getInstance("SHA-256").run {
        update(salt); digest(pin.toByteArray(Charsets.UTF_8))
    }
    private fun showKioskSetup() {
        if (kioskView != null || !foreground) return
        if (!setupPrefs.getBoolean("complete",false)) { toast(tr("Finaliza el asistente primero", "Complete setup first")); return }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20),dp(8),dp(20),dp(12)) }
        val first = pinField(tr("PIN de adulto (6 dígitos)", "Adult PIN (6 digits)")); val second = pinField(tr("Confirmar PIN", "Confirm PIN"))
        val pinScreen = android.widget.CheckBox(this).apply { text = tr("Solicitar fijación de pantalla de Android", "Request Android screen pinning"); setTextColor(uiColor(225,234,242)) }
        body.addView(TextView(this).apply { text = tr("El PIN protege el panel GIBER durante esta sesión. Para impedir la salida a otras apps, habilita la fijación de pantalla y su requisito de desbloqueo en Android. El PIN de GIBER se pierde al cerrar el proceso.", "The PIN protects the GIBER dashboard during this session. To prevent switching apps, enable Android screen pinning and require device unlock to exit. The GIBER PIN is lost when the process ends."); setTextColor(uiColor(225,234,242)) })
        body.addView(first); body.addView(second); body.addView(pinScreen)
        val dialog = giberIdentityDialog().setTitle(tr("Modo kiosco", "Kiosk mode")).setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton(tr("Cancelar", "Cancel"),null).setPositiveButton(tr("Entrar", "Enter"),null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show(); dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val pin = first.text.toString()
            if (!pin.matches(Regex("[0-9]{6}")) || pin != second.text.toString()) { second.error = tr("Los PIN deben coincidir y tener 6 dígitos", "PINs must match and contain 6 digits"); return@setOnClickListener }
            val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }
            kioskSalt = salt; kioskDigest = pinHash(pin,salt); kioskFailures = 0; kioskRetryAt = 0L
            first.text.clear(); second.text.clear(); dialog.dismiss()
            enterKiosk(pinScreen.isChecked)
        }
    }
    private fun enterKiosk(requestPinning: Boolean) {
        stopMedia(); setRest(false)
        dashboardRoot.visibility = View.INVISIBLE
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); isClickable = true }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(20),dp(12),dp(20),dp(12)) }
        fun label(value: String, size: Float) = TextView(this).apply { text = value; textSize = size; gravity = Gravity.CENTER; setTextColor(Color.rgb(225,234,242)); body.addView(this,LinearLayout.LayoutParams(-1,-2)) }
        fun action(value: String, f: () -> Unit) = Button(this).apply { text = value; isAllCaps = false; setOnClickListener { f() }; body.addView(this,LinearLayout.LayoutParams(-2,-2)) }
        label("GIBER",36f); kioskStatus = label(tr("Esperando control desde tu teléfono", "Waiting for control from your phone"),15f)
        action(tr("Autorizar cámara · PIN", "Authorize camera · PIN")) { requestKioskPin(false) }.isEnabled = cameraFacings.isNotEmpty()
        action(tr("Salir del kiosco · PIN", "Exit kiosk · PIN")) { requestKioskPin(true) }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(body,ViewGroup.LayoutParams(-1,-2)) }
        frame.addView(scroll,FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        kioskView = frame; kioskBack.isEnabled = true; addContentView(frame,ViewGroup.LayoutParams(-1,-1))
        syncImmersive(); updateCameraIndicator(); refreshKioskStatus()
        if (requestPinning) {
            val am = getSystemService(android.app.ActivityManager::class.java)
            val dpm = getSystemService(android.app.admin.DevicePolicyManager::class.java)
            if (am?.lockTaskModeState == android.app.ActivityManager.LOCK_TASK_MODE_NONE && dpm?.isLockTaskPermitted(packageName) == false) {
                kioskRequestedPinning = runCatching { startLockTask(); true }.getOrElse { toast(tr("Android no permitió fijar la pantalla; kiosco visual activo", "Android did not allow screen pinning; visual kiosk is active")); false }
            }
        }
        log("[KIOSK] Entered; app PIN active")
    }
    private fun refreshKioskStatus() {
        kioskStatus?.text = when {
            secureServer != null && directServer != null -> tr("HTTPS listo · controla desde tu teléfono", "HTTPS ready · control from your phone")
            serverEnabled -> tr("Esperando hotspot autorizado…", "Waiting for authorized hotspot…")
            else -> tr("Servidor detenido · sal del kiosco para configurarlo", "Server stopped · exit kiosk to configure")
        }
    }
    private fun requestKioskPin(exit: Boolean) {
        if (kioskView == null || kioskDialog?.isShowing == true) return
        if (SystemClock.elapsedRealtime() < kioskRetryAt) { toast(tr("Demasiados intentos. Espera 30 segundos.", "Too many attempts. Wait 30 seconds.")); return }
        val field = pinField(tr("PIN de adulto", "Adult PIN"))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20),dp(8),dp(20),dp(8)); addView(field) }
        val dialog = giberIdentityDialog().setTitle(if(exit) tr("Salir del kiosco", "Exit kiosk") else tr("Autorizar cámara", "Authorize camera")).setView(box)
            .setNegativeButton(tr("Cancelar", "Cancel"),null).setPositiveButton(tr("Confirmar", "Confirm"),null).create()
        kioskDialog = dialog; dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { field.text.clear(); if (kioskDialog === dialog) kioskDialog = null }
        dialog.show(); dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val salt = kioskSalt; val expected = kioskDigest
            val entered = field.text.toString(); field.text.clear()
            if (salt == null || expected == null || !entered.matches(Regex("[0-9]{6}")) || !java.security.MessageDigest.isEqual(expected,pinHash(entered,salt))) {
                kioskFailures++
                if (kioskFailures >= 5) { kioskFailures = 0; kioskRetryAt = SystemClock.elapsedRealtime()+30_000L; dialog.dismiss(); toast(tr("Demasiados intentos. Espera 30 segundos.", "Too many attempts. Wait 30 seconds.")) }
                else field.error = tr("PIN incorrecto", "Incorrect PIN")
                return@setOnClickListener
            }
            kioskFailures = 0; kioskRetryAt = 0L; dialog.dismiss()
            if (exit) exitKiosk() else enableMonitor()
        }
    }
    private fun exitKiosk() {
        disableMonitor(); stopMedia(); setRest(false)
        if (kioskRequestedPinning && getSystemService(android.app.ActivityManager::class.java)?.lockTaskModeState == android.app.ActivityManager.LOCK_TASK_MODE_PINNED) {
            runCatching { stopLockTask() }.onFailure { toast(tr("Usa la salida de fijación de pantalla de Android", "Use Android's screen unpinning action")) }
        }
        kioskRequestedPinning = false
        kioskView?.let { (it.parent as? ViewGroup)?.removeView(it) }; kioskView = null; kioskStatus = null; kioskBack.isEnabled = false
        kioskSalt?.fill(0); kioskDigest?.fill(0); kioskSalt = null; kioskDigest = null
        dashboardRoot.visibility = View.VISIBLE; syncImmersive(); log("[KIOSK] Exited by adult")
    }

    private fun refreshSetupStatus() {
        if (setupDialog?.isShowing != true) return
        val ip = currentHotspotIp()
        val ready = serverEnabled && secureServer != null && directServer != null && ip != null && ip == hotspotIp
        val status = when (setupStep) {
            0 -> tr("Tus archivos y credenciales existentes se conservan.", "Your existing files and credentials are preserved.")
            1 -> if (ip != null) tr("Red local confirmada: $ip", "Local network confirmed: $ip") else tr("Activa el hotspot y presiona Seleccionar red local.", "Enable the hotspot and tap Select local network.")
            2 -> when {
                ready -> tr("HTTPS listo. Exporta únicamente el certificado público.", "HTTPS ready. Export only the public certificate.")
                serverEnabled -> tr("Preparando certificados y HTTPS…", "Preparing certificates and HTTPS…")
                else -> tr("Servidor detenido. Presiona Iniciar HTTPS.", "Server stopped. Tap Start HTTPS.")
            }
            3 -> if (ready) tr("HTTPS listo. Comprueba el acceso desde tu teléfono.", "HTTPS ready. Check access from your phone.") else tr("HTTPS no disponible. Regresa al paso Seguridad.", "HTTPS unavailable. Return to the Security step.")
            4 -> tr("${mediaFolders.size} carpeta(s) autorizada(s) · ${allClips().size} video(s)", "${mediaFolders.size} authorized folder(s) · ${allClips().size} video(s)") + if (folderScanning) tr(" · Escaneando…", " · Scanning…") else ""
            else -> if (ready) tr("HTTPS disponible · ${allClips().size} video(s)", "HTTPS available · ${allClips().size} video(s)") else tr("Configuración guardada; el servidor no está listo.", "Settings saved; server not ready.")
        }
        setupStatus?.text = status
        setupNext?.isEnabled = when (setupStep) { 1 -> ip != null; 2,3 -> ready; else -> true }
        setupStart?.isEnabled = !serverEnabled && ip != null
        setupExport?.isEnabled = ready
    }

    private fun showSetupWizard(requestedStep: Int = 0) {
        if (destroyed || isFinishing) return
        setupDialog?.dismiss()
        setupStep = requestedStep.coerceIn(0,5)
        // Reopening a completed wizard does not clear completion or existing configuration.
        setupPrefs.edit().putInt("step",setupStep).apply()
        val titles = arrayOf(tr("Bienvenido a GIBER", "Welcome to GIBER"), tr("Red local", "Local network"), tr("Seguridad HTTPS", "HTTPS security"), tr("Vincula tu teléfono", "Connect your phone"), tr("Biblioteca multimedia", "Media library"), tr("Configuración lista", "Setup complete"))
        val details = arrayOf(
            tr("Controla videos y cámaras desde tu teléfono, sin nube ni suscripciones. El asistente no borra tu biblioteca ni cambia tus accesos existentes.", "Control videos and cameras from your phone, without cloud services or subscriptions. Setup does not delete your library or change existing access."),
            tr("Abre los ajustes del hotspot de Android. Configura una contraseña Wi-Fi fuerte y conecta el teléfono. Regresa a GIBER y confirma la interfaz cuya IP coincide con el router del teléfono. No necesitas internet.", "Open Android hotspot settings. Set a strong Wi-Fi password and connect your phone. Return to GIBER and confirm the interface whose IP matches your phone's gateway. Internet is not required."),
            tr("Inicia HTTPS para crear o reutilizar la identidad privada de esta instalación. Exporta Giber-Local-CA.cer a Descargas o a la microSD y transfiere solo ese archivo a tu teléfono por un medio de confianza.", "Start HTTPS to create or reuse this installation's private identity. Export Giber-Local-CA.cer to Downloads or microSD and transfer only that file to your phone using a trusted method."),
            tr("iPhone: instala la CA y activa su confianza en Configuración › General › Información › Configuración de confianza de certificados. Android: instala como Certificado de CA en Seguridad / Cifrado y credenciales. Conéctate al hotspot, abre el QR correspondiente y confirma que HTTPS no muestra advertencias. Si cambia la IP, Android puede necesitar un nuevo QR.", "iPhone: install the CA and enable trust in Settings › General › About › Certificate Trust Settings. Android: install as a CA certificate under Security / Encryption and credentials. Connect to the hotspot, open the appropriate QR and confirm there are no HTTPS warnings. If the IP changes, Android may need a new QR."),
            tr("Selecciona una carpeta de videos en la memoria interna o microSD. GIBER conserva el permiso de lectura. Puedes omitir este paso y agregar contenido después; no se copian ni borran archivos.", "Select a video folder on internal storage or microSD. GIBER retains read permission. You may skip this step and add content later; files are not copied or deleted."),
            tr("Finaliza para volver al panel. Si quieres usar las cámaras, habilita el monitor expresamente en la tablet y concede el permiso de Android. No se activan cámaras automáticamente. Puedes repetir este asistente desde Red Wi-Fi.", "Finish to return to the dashboard. To use cameras, explicitly enable the monitor on the tablet and grant Android permission. Cameras never start automatically. You can repeat setup from Wi-Fi network.")
        )
        val blue = uiColor(125,211,252)
        val fg = uiColor(225,234,242)
        val muted = uiColor(170,185,202)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20),dp(6),dp(20),dp(14))
        }
        fun text(value: String, size: Float, color: Int, bold: Boolean = false): TextView = TextView(this).apply {
            this.text = value; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface,android.graphics.Typeface.BOLD)
            setPadding(0,dp(6),0,dp(6))
            body.addView(this,LinearLayout.LayoutParams(-1,-2))
        }
        fun action(title: String, click: () -> Unit): Button = Button(this).apply {
            this.text = title; isAllCaps = false; textSize = 15f; minHeight = dp(48)
            setTextColor(Color.WHITE)
            backgroundTintList = android.content.res.ColorStateList.valueOf(uiColor(36,72,98))
            setOnClickListener { click() }
            body.addView(this,LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(4) })
        }
        text(tr("GIBER  /  PASO ${setupStep+1} DE 6", "GIBER  /  STEP ${setupStep+1} OF 6"),13f,blue,true)
        body.addView(android.widget.ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            max = 6; progress = setupStep+1; progressTintList = android.content.res.ColorStateList.valueOf(blue)
        },LinearLayout.LayoutParams(-1,dp(6)))
        text(titles[setupStep],22f,fg,true)
        text(details[setupStep],15f,fg)
        setupStatus = text("",14f,blue,true)
        setupStart = null; setupExport = null
        when (setupStep) {
            1 -> {
                action(tr("Abrir ajustes del hotspot", "Open hotspot settings")) { openHotspotSettings() }
                action(tr("Seleccionar red local", "Select local network")) { showNetworkSelection() }
            }
            2 -> {
                setupStart = action(tr("Iniciar HTTPS", "Start HTTPS")) { startServer(); refreshSetupStatus() }
                setupExport = action(tr("Exportar certificado público (.cer)", "Export public certificate (.cer)")) {
                    if (secureServer != null && directServer != null) exportCa.launch("Giber-Local-CA.cer")
                }
            }
            3 -> {
                action("QR · iPhone / hostname") { showPrivateConnection(false) }
                action("QR · Android / IP") { showPrivateConnection(true) }
            }
            4 -> action(tr("Agregar carpeta de videos", "Add video folder")) { pickFolder.launch(null) }
        }
        val scroll = ScrollView(this).apply { addView(body) }
        val dialog = giberIdentityDialog().setView(scroll)
            .setNegativeButton(if(setupStep == 0) tr("Cerrar", "Close") else tr("Anterior", "Back"),null)
            .setNeutralButton(tr("Más tarde", "Later"),null)
            .setPositiveButton(when(setupStep) { 3 -> tr("Ya conecté mi teléfono", "I connected my phone"); 5 -> tr("Finalizar", "Finish"); else -> tr("Continuar", "Continue") },null)
            .create()
        setupDialog = dialog
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener {
            if (setupDialog === dialog) {
                setupDialog = null; setupStatus = null; setupNext = null; setupStart = null; setupExport = null
            }
        }
        dialog.show()
        setupNext = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).apply {
            setOnClickListener {
                if (setupStep == 5) {
                    if (setupPrefs.edit().putBoolean("complete",true).putInt("step",0).commit()) {
                        dialog.dismiss(); log("[SETUP] Wizard completed")
                    } else android.widget.Toast.makeText(this@MainActivity,tr("No se pudo guardar. Reintenta.", "Could not save. Try again."),android.widget.Toast.LENGTH_LONG).show()
                } else showSetupWizard(setupStep+1)
            }
        }
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setOnClickListener {
            if (setupStep == 0) dialog.dismiss() else showSetupWizard(setupStep-1)
        }
        dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener { dialog.dismiss() }
        for (which in intArrayOf(android.content.DialogInterface.BUTTON_POSITIVE,android.content.DialogInterface.BUTTON_NEUTRAL,android.content.DialogInterface.BUTTON_NEGATIVE)) {
            dialog.getButton(which)?.setTextColor(blue)
        }
        refreshSetupStatus()
    }

    private lateinit var dashboardStatus: TextView
    private lateinit var dashboardTelemetry: TextView
    private lateinit var dashboardBattery: android.widget.ProgressBar
    private fun refreshDashboard() {
        if (destroyed || !::dashboardStatus.isInitialized || !::dashboardTelemetry.isInitialized) return
        dashboardStatus.text = when {
            secureServer != null && directServer != null -> tr("Servidor activo · HTTPS disponible", "Server active · HTTPS available")
            serverEnabled -> tr("Preparando HTTPS · activa el hotspot", "Preparing HTTPS · enable hotspot")
            else -> tr("Servidor detenido", "Server stopped")
        }
        dashboardStatus.setTextColor(if (secureServer != null) uiColor(134,239,172) else uiColor(125,211,252))
        val b = registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1
        val temp = b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Int.MIN_VALUE) ?: Int.MIN_VALUE
        val charge = if ((b?.getIntExtra(BatteryManager.EXTRA_PLUGGED,0) ?: 0) != 0) tr(" · Con alimentación", " · Charging") else ""
        val percent = if (level >= 0 && scale > 0) "${(level*100f/scale).roundToInt()}%" else "—"
        val thermal = if(temp != Int.MIN_VALUE) String.format(Locale.getDefault(),"%.1f °C",temp/10.0) else "—"
        dashboardTelemetry.text = "$percent$charge · $thermal (bat.)"
        if (::dashboardBattery.isInitialized) {
            val p = if(level >= 0 && scale > 0) (level*100f/scale).roundToInt().coerceIn(0,100) else 0
            dashboardBattery.progress = p
            dashboardBattery.progressTintList = android.content.res.ColorStateList.valueOf(
                if (level < 0 || scale <= 0) uiColor(125,139,151) else if(p <= 15) uiColor(252,165,165) else uiColor(134,239,172))
        }
    }

    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()
    private fun log(s: String) {
        if (destroyed) return
        logText.append("\n$s")
        android.util.Log.i("GiberLab", s)
    }
    private fun requestHotspot() {
        if (checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), 101)
        } else beginHotspot()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 102) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                cameraAllowed = true; updateCameraIndicator(); log("[CAM] Locally enabled")
            } else log("[CAM] Permission denied")
        }
        if (requestCode == 101) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginHotspot()
            else log("[FAIL] Nearby devices permission denied")
        }
    }
    private fun beginHotspot() {
        if (pending || reservation != null || destroyed) return
        pending = true; startAp.isEnabled = false; hotspotText.text = "Starting..."
        val attempt = ++generation
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    if (destroyed || attempt != generation) { r.close(); return }
                    pending = false; reservation = r
                    val cfg = r.softApConfiguration
                    hotspotText.text = "ACTIVE\nSSID: ${cfg.ssid}\nPassword: ${cfg.passphrase ?: "(none)"}"
                    stopAp.isEnabled = true; startHttp.isEnabled = !serverEnabled
                    log("[PASS] LocalOnlyHotspot onStarted")
                }
                override fun onStopped() {
                    if (destroyed || attempt != generation) return
                    reservation = null; pending = false
                    resetHotspot(); showServer(); log("[INFO] Hotspot stopped")
                }
                override fun onFailed(reason: Int) {
                    if (destroyed || attempt != generation) return
                    reservation = null; pending = false
                    resetHotspot(); log("[FAIL] Hotspot reason=$reason")
                }
            }, handler)
        } catch (e: Exception) {
            pending = false; resetHotspot(); log("[FAIL] Hotspot: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
    private fun resetHotspot() {
        hotspotText.text = "App hotspot inactive (native Wi-Fi may be active)"; startAp.isEnabled = true; stopAp.isEnabled = false; startHttp.isEnabled = !serverEnabled
    }
    private fun stopHotspot() {
        generation++; val old = reservation; reservation = null; old?.close(); resetHotspot(); showServer()
        log("[INFO] Hotspot released")
    }
    private fun persistentServerToken(key: String = "server_token"): String {
        val prefs = getSharedPreferences("giber_security", MODE_PRIVATE)
        val saved = prefs.getString(key, null)
        if (saved != null && saved.matches(Regex("[0-9a-f]{32}"))) {
            return saved
        }
        val token = ByteArray(16)
            .also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(prefs.edit().putString(key, token).commit())
        return token
    }

    private fun startServer(waitForNetwork: Boolean = false) {
        if (serverEnabled) return
        if (waitForNetwork && networkPrefs.getString("interface",null).isNullOrBlank()) return
        if (!waitForNetwork && currentHotspotIp() == null) { showNetworkSelection(startAfter = true); return }
        if (revocationFailed) { log("[TLS] Retry credential revocation before starting"); return }
        try {
            serverStarted = SystemClock.elapsedRealtime()
            serverEnabled = true
            startHttp.isEnabled = false; stopHttp.isEnabled = true
            reconcileMonitorNetwork()
            showServer(); log("[TLS] Starting secure endpoints")
        } catch (e: Exception) { stopServer(); log("[FAIL] TLS startup: ${e.javaClass.simpleName}") }
    }
    private fun currentHotspotIp(): String? = GiberNetwork.selected(
        GiberNetwork.candidates(applicationContext), networkPrefs.getString("interface",null))?.ip

    private fun openHotspotSettings() {
        val opened = runCatching { startActivity(Intent("android.settings.TETHER_SETTINGS")); true }.getOrDefault(false)
        if (!opened) runCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }.onFailure {
            android.widget.Toast.makeText(this,"Abre manualmente los ajustes de red de Android",android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private fun showNetworkSelection(startAfter: Boolean = false) {
        val options = GiberNetwork.candidates(applicationContext)
        if (options.isEmpty()) {
            giberIdentityDialog().setTitle(tr("Red local no disponible", "Local network unavailable"))
                .setMessage(tr("Activa el hotspot nativo. GIBER no selecciona la red Wi-Fi de entrada, datos móviles ni VPN como sustituto. Si el sistema no expone una interfaz candidata, este dispositivo aún no es compatible.", "Enable the native hotspot. GIBER does not select upstream Wi-Fi, mobile data or VPN as a substitute. If Android exposes no candidate interface, this device is not yet supported."))
                .setPositiveButton(tr("Ajustes", "Settings")) { _,_ -> openHotspotSettings() }
                .setNegativeButton(tr("Cerrar", "Close"),null).show()
            return
        }
        val selected = networkPrefs.getString("interface",null)
        val names = options.map { "${it.name} · ${it.ip}" + if (it.name == selected) tr(" (guardada)", " (saved)") else "" }.toTypedArray()
        giberIdentityDialog().setTitle(tr("Selecciona el hotspot local", "Select the local hotspot"))
            .setItems(names) { _, index ->
                val choice = options[index]
                giberIdentityDialog().setTitle(tr("Confirmar red privada", "Confirm private network"))
                    .setMessage(tr("${choice.name} · ${choice.ip}\n\nConfirma que esta IP coincide con Router / Puerta de enlace en el teléfono conectado al hotspot de la tablet. No selecciones una interfaz de otra red. GIBER conservará esta selección mientras siga siendo válida.", "${choice.name} · ${choice.ip}\n\nConfirm this IP matches Router / Gateway on the phone connected to the tablet hotspot. Do not select an interface from another network. GIBER retains this selection while it remains valid."))
                    .setNegativeButton(tr("Cancelar", "Cancel"),null)
                    .setPositiveButton(tr("Confirmar", "Confirm")) { _,_ ->
                        val fresh = GiberNetwork.selected(GiberNetwork.candidates(applicationContext), choice.name)
                        if (fresh != choice) {
                            android.widget.Toast.makeText(this,tr("La red cambió. Selecciona nuevamente.", "Network changed. Select again."),android.widget.Toast.LENGTH_LONG).show()
                        } else {
                            val running = serverEnabled
                            if (running) stopServer()
                            if (networkPrefs.edit().putString("interface",choice.name).commit()) {
                                log("[NET] Confirmed local interface ${choice.name} · ${choice.ip}")
                                if (running || startAfter) startServer()
                                refreshSetupStatus(); refreshDashboard()
                            } else android.widget.Toast.makeText(this,tr("No se pudo guardar la selección", "Could not save selection"),android.widget.Toast.LENGTH_LONG).show()
                        }
                    }.show()
            }.setNegativeButton(tr("Cancelar", "Cancel"),null).show()
    }

    private fun reconcileMonitorNetwork() {
        if (!serverEnabled || destroyed) return
        val ip = currentHotspotIp()
        val changed = ip != hotspotIp
        if (changed) {
            // Never carry an active camera or local authorization across a network change.
            disableMonitor()
            closeDirectServer()
            secureServer?.close(); secureServer = null
            hotspotIp = ip
            if (ip == null) mdnsProbe.stop() else mdnsProbe.start(ip)
        }
        if (ip == null) {
            if (changed) { log("[NET] Waiting for confirmed local interface"); showServer() }
            return
        }
        reconcileDirectServer(ip)
    }

    // Both endpoints use the same per-installation CA and freshly issued leaf.
    private fun closeDirectServer() {
        directEpoch++; directPending = false; directRetryAt = 0L; directRenewAt = 0L
        secureServer?.close(); secureServer = null
        directServer?.close(); directServer = null
    }
    private fun reconcileDirectServer(ip: String) {
        val now = SystemClock.elapsedRealtime()
        if (directServer != null && now >= directRenewAt) {
            disableMonitor(); closeDirectServer()
        }
        if (directServer != null || directPending || now < directRetryAt) return
        directPending = true
        val epoch = directEpoch
        val context = applicationContext
        directWorker.execute {
            val result = runCatching { GiberDirectTls.context(context, ip) }
            handler.post {
                if (!destroyed && serverEnabled && epoch == directEpoch && hotspotIp == ip && currentHotspotIp() == ip) {
                    directPending = false
                    try {
                        val tls = result.getOrThrow()
                        secureServer = RemoteServer(8443, persistentServerToken("monitor_token"), { command -> onMain(command, epoch) },
                            tls = tls, bindHost = ip, frameSource = { monitor.frame() }, metadataSource = { id -> visualLibrary.metadata(id) }, appearance = appearance, appVersion = GiberAppearance.installedVersion(this@MainActivity))
                        directServer = RemoteServer(8444, persistentServerToken("direct_monitor_token"), { command -> onMain(command, epoch) },
                            tls = tls, bindHost = ip, frameSource = { monitor.frame() }, metadataSource = { id -> visualLibrary.metadata(id) }, appearance = appearance, appVersion = GiberAppearance.installedVersion(this@MainActivity))
                        directRenewAt = SystemClock.elapsedRealtime() + 24L * 60 * 60 * 1000
                        log("[TLS] Unified HTTPS ready on $ip:8443 and :8444")
                    } catch (e: Exception) {
                        disableMonitor(); closeDirectServer()
                        directRetryAt = SystemClock.elapsedRealtime() + 15000L
                        log("[TLS] HTTPS unavailable: ${e.javaClass.simpleName}")
                    }
                    showServer()
                } else if (epoch == directEpoch) { directPending = false }
            }
        }
    }

    private val exportCa = registerForActivityResult(ActivityResultContracts.CreateDocument("application/x-x509-ca-cert")) { uri ->
        if (uri != null) {
            try {
                val cert = GiberDirectTls.publicCertificate(applicationContext)
                val out = contentResolver.openOutputStream(uri, "w") ?: error("Output unavailable")
                out.use { it.write(cert) }
                log("[TLS] Public CA exported")
                android.widget.Toast.makeText(this,tr("Certificado público exportado", "Public certificate exported"),android.widget.Toast.LENGTH_LONG).show()
            } catch (e: Exception) { log("[TLS] Export failed: ${e.javaClass.simpleName}") }
        }
    }

    private fun showSecurityOptions() {
        val items = arrayOf(tr("Exportar certificado público (.cer)", "Export public certificate (.cer)"), tr("Regenerar acceso de todos los teléfonos", "Regenerate access for all phones"))
        giberIdentityDialog().setTitle(tr("Seguridad HTTPS", "HTTPS security"))
            .setItems(items) { _, index ->
                if (index == 0) {
                    if (!java.io.File(noBackupFilesDir, "giber_direct_root.cer").isFile) {
                        android.widget.Toast.makeText(this,tr("Inicia el servidor con el hotspot activo primero", "Start the server with the hotspot enabled first"),android.widget.Toast.LENGTH_LONG).show()
                    } else exportCa.launch("Giber-Local-CA.cer")
                } else confirmRotateAccess()
            }.setNegativeButton(tr("Cerrar", "Close"),null).show()
    }
    private fun confirmRotateAccess() {
        giberIdentityDialog().setTitle(tr("Regenerar credenciales", "Regenerate credentials"))
            .setMessage(tr("Se detendrán el servidor, la cámara y el video. Todas las URL y QR anteriores dejarán de funcionar. El certificado no cambia. Tendrás que iniciar el servidor y vincular todos los teléfonos otra vez.", "The server, camera and video will stop. All previous URLs and QR codes will become invalid. The certificate stays the same. Start the server and reconnect all phones."))
            .setNegativeButton(tr("Cancelar", "Cancel"),null)
            .setPositiveButton(tr("Regenerar", "Regenerate")) { _, _ ->
                stopServer()
                // Revocation always requires explicit restart, even when auto-start was enabled.
                if (!automationPrefs.edit().putBoolean("auto_https",false).commit()) {
                    revocationFailed = true; toast(tr("No se pudo desactivar el arranque automático. Reintenta la revocación.", "Could not disable automatic startup. Retry revocation.")); return@setPositiveButton
                }
                val prefs = getSharedPreferences("giber_security", MODE_PRIVATE)
                val ok = prefs.edit().remove("server_token").remove("monitor_token").remove("direct_monitor_token").commit()
                revocationFailed = !ok
                if (ok) log("[TLS] All access tokens revoked; restart server for new QR")
                else log("[TLS] Revocation storage failed; server stopped, retry before restarting")
                android.widget.Toast.makeText(this,if(ok) tr("Accesos revocados. Inicia el servidor.", "Access revoked. Start the server.") else tr("Error al guardar. Reintenta antes de iniciar.", "Save failed. Retry before starting."),android.widget.Toast.LENGTH_LONG).show()
            }.show()
    }
    private fun giberIdentityDialog() = androidx.appcompat.app.AlertDialog.Builder(this, if (appearance.light) androidx.appcompat.R.style.Theme_AppCompat_Light_Dialog_Alert else androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)

    private fun showPrivateConnection(direct: Boolean = false) {
        if (!serverEnabled) {
            android.widget.Toast.makeText(this,tr("Inicia el servidor primero", "Start the server first"),android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        showServer()
        val secure = if (direct) directServer else secureServer
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18),dp(6),dp(18),dp(10))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        fun message(value: String) {
            content.addView(TextView(this).apply {
                text = value; textSize = 13f; gravity = Gravity.CENTER; setTextColor(uiColor(225,234,242))
                setPadding(0,dp(5),0,dp(5))
            },LinearLayout.LayoutParams(-1,-2))
        }
        if (secure != null) {
            val url = if (direct) "https://${hotspotIp}:8444/${secure.token}" else "https://giber.local:8443/${secure.token}"
            message(if (direct) tr("Android / conexión directa por IP", "Android / direct IP connection") else tr("iOS / hostname permanente", "iOS / persistent hostname"))
            try {
                val bits = com.google.zxing.qrcode.QRCodeWriter().encode(url,com.google.zxing.BarcodeFormat.QR_CODE,512,512)
                val pixels = IntArray(bits.width * bits.height)
                for (y in 0 until bits.height) for (x in 0 until bits.width) {
                    pixels[y * bits.width + x] = if (bits.get(x,y)) Color.BLACK else Color.WHITE
                }
                val bitmap = android.graphics.Bitmap.createBitmap(pixels,bits.width,bits.height,android.graphics.Bitmap.Config.ARGB_8888)
                val size = minOf(dp(220),resources.displayMetrics.heightPixels / 2)
                content.addView(android.widget.ImageView(this).apply {
                    setImageBitmap(bitmap)
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    contentDescription = tr("Código QR privado para conexión HTTPS", "Private QR code for HTTPS connection")
                },LinearLayout.LayoutParams(size,size))
                message(if (direct) tr("Escanea de nuevo si cambia la IP. Usa la CA exportada en Seguridad.", "Scan again if the IP changes. Use the CA exported in Security.") else tr("Conecta tu teléfono al hotspot y escanea el QR. Usa la misma CA que Android.", "Connect your phone to the hotspot and scan the QR. Use the same CA as Android."))
            } catch (_: Exception) {
                message(tr("No se pudo generar el QR. Usa Ver dirección.", "Could not generate QR. Use View address."))
            }
        } else {
            message(tr("HTTPS no disponible. Activa el hotspot nativo y espera a que el servidor esté listo.", "HTTPS unavailable. Enable the native hotspot and wait until the server is ready."))
        }
        message(tr("Solo para personas autorizadas. El QR contiene una credencial privada. El teléfono necesita confiar en el certificado local.", "Authorized people only. The QR contains a private credential. The phone must trust the local certificate."))
        val scroll = ScrollView(this).apply { addView(content) }
        val dialog = giberIdentityDialog()
            .setTitle(if (direct) tr("Conexión directa · Android", "Direct connection · Android") else tr("Conexión privada · iOS", "Private connection · iOS"))
            .setNegativeButton(if (direct) "Hostname / iOS" else "IP / Android") { _, _ -> showPrivateConnection(!direct) }
            .setView(scroll)
            .setNeutralButton(tr("Ver dirección", "View address")) { _, _ -> showPrivateAddresses() }
            .setPositiveButton(tr("Cerrar", "Close"),null).create()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        for (which in intArrayOf(android.content.DialogInterface.BUTTON_POSITIVE,android.content.DialogInterface.BUTTON_NEUTRAL,android.content.DialogInterface.BUTTON_NEGATIVE)) {
            dialog.getButton(which)?.setTextColor(uiColor(125,211,252))
        }
    }

    private fun showPrivateAddresses() {
        if (!serverEnabled) return
        showServer()
        val scroll = ScrollView(this)
        scroll.addView(TextView(this).apply {
            text = serverText.text; textSize = 14f; setTextIsSelectable(true); setTextColor(uiColor(225,234,242))
            setPadding(dp(20),dp(12),dp(20),dp(12))
        })
        val dialog = giberIdentityDialog()
            .setTitle(tr("Direcciones privadas", "Private addresses"))
            .setView(scroll)
            .setPositiveButton(tr("Cerrar", "Close"),null).create()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        for (which in intArrayOf(android.content.DialogInterface.BUTTON_POSITIVE,android.content.DialogInterface.BUTTON_NEUTRAL)) {
            dialog.getButton(which)?.setTextColor(uiColor(125,211,252))
        }
    }

    private fun showServer() {
        if (!serverEnabled) return
        serverText.text = tr("HTTPS · Red privada", "HTTPS · Private network")
        val secure = secureServer
        if (secure != null) serverText.append("\nhttps://giber.local:8443/${secure.token}")
        val direct = directServer
        if (direct != null && hotspotIp != null) serverText.append("\nhttps://${hotspotIp}:8444/${direct.token}")
        if (secure == null || direct == null) serverText.append(tr("\nPreparando HTTPS / activa el hotspot", "\nPreparing HTTPS / enable hotspot"))
        serverText.setTextIsSelectable(true)
    }
    private fun stopServer() {
        serverEnabled = false
        closeDirectServer()
        hotspotIp = null; nextNetworkCheck = 0L
        mdnsProbe.stop()
        disableMonitor(); secureServer?.close(); secureServer = null
        stopMedia()
        if (!destroyed) {
            serverText.text = tr("Servidor HTTPS detenido", "HTTPS server stopped"); stopHttp.isEnabled = false; startHttp.isEnabled = true; setRest(false)
        }
    }
    // Remote requests are executed on the UI thread. No system-wide brightness writes.
    private fun onMain(command: String, epoch: Long): String {
        val task = FutureTask<String> {
            check(!destroyed && serverEnabled && epoch == directEpoch) { "Server stopped or access revoked" }
            when {
                command == "state" -> Unit
                command == "camera/stop" -> { monitor.stop(); updateCameraIndicator() }
                command in setOf("camera/front", "camera/rear") -> {
                    check(hasCamera(command.substringAfter('/'))) { "Camera unavailable" }
                    check((secureServer != null || directServer != null) && cameraAllowed && foreground && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) { "Monitor not locally enabled" }
                    val degrees = when (display?.rotation) {
                        Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0
                    }
                    visualLibrary.idle = false
                    monitor.start(command.substringAfter('/'), degrees); updateCameraIndicator()
                }
                command.startsWith("volume/") -> {
                    val value = command.substringAfter('/').toInt().coerceIn(0,50)
                    val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, (max * value / 100f).toInt(), 0)
                    log("[REMOTE] Media volume set")
                }
                command.startsWith("brightness/") -> {
                    brightness = command.substringAfter('/').toInt().coerceIn(5,100)
                    if (restView == null) applyBrightness(brightness / 100f)
                    log("[REMOTE] App brightness set")
                }
                command == "rest/on" -> setRest(true)
                command.startsWith("media/play/") -> playClip(command.substringAfter("media/play/"))
                command.startsWith("media/favorite/") -> {
                    val id = command.substringAfterLast('/')
                    check(allClips().any { it.id == id }) { "Video not approved" }
                    if (!favorites.add(id)) favorites.remove(id)
                    getSharedPreferences("giber_media", MODE_PRIVATE).edit().putStringSet("favorites", favorites.toSet()).apply()
                }
                command == "media/pause" -> {
                    if (mediaStatus == "playing") { player?.pause(); mediaStatus = "paused" }
                }
                command == "media/resume" -> {
                    check(foreground && restView == null) { "Player not visible" }
                    if (mediaStatus == "paused") { player?.start(); mediaStatus = "playing" }
                }
                command == "media/stop" -> stopMedia()
                command.startsWith("media/seek/") -> {
                    val v = player
                    if (v != null && mediaStatus in setOf("playing", "paused") && v.duration > 0) {
                        val target = (command.substringAfterLast('/').toLong() * 1000).coerceIn(0L, v.duration.toLong()).toInt()
                        v.seekTo(target)
                    }
                }
                command.startsWith("media/timer/") -> {
                    timerMinutes = command.substringAfterLast('/').toInt().coerceIn(1,15)
                }
                command == "rest/off" -> setRest(false)
                else -> error("Invalid command")
            }
            stateJson()
        }
        check(handler.post(task))
        return try { task.get(2, TimeUnit.SECONDS) } catch (e: Exception) { task.cancel(false); throw e }
    }
    private fun enableMonitor() {
        if (cameraFacings.isEmpty()) { log("[CAM] No compatible camera detected"); return }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 102)
        } else { cameraAllowed = true; updateCameraIndicator(); log("[CAM] Locally enabled") }
    }
    private fun disableMonitor() {
        cameraAllowed = false; monitor.stop(); updateCameraIndicator()
    }
    private fun updateCameraIndicator() {
        if (destroyed || !::monitorText.isInitialized) return
        monitorText.text = when {
            cameraFacings.isEmpty() -> tr("Modo multimedia sin cámara", "Media-only mode")
            !cameraAllowed -> tr("Monitor bloqueado", "Monitor locked")
            monitor.state == "live" -> tr("Cámara activa · ", "Camera active · ") + (if (monitor.facing == "front") tr("Frontal", "Front") else tr("Trasera", "Rear"))
            monitor.state == "starting" -> tr("Iniciando cámara…", "Starting camera…")
            monitor.state == "off" -> tr("Habilitado · cámara apagada", "Enabled · camera off")
            else -> tr("Habilitado · ", "Enabled · ") + monitor.state + " " + monitor.detail
        }
        val active = monitor.state in setOf("starting", "live")
        if (active) {
            val indicator = cameraIndicator ?: TextView(this).apply {
                textSize = 14f; setTextColor(Color.WHITE); setBackgroundColor(Color.rgb(145, 30, 30))
                setPadding(dp(12),dp(8),dp(12),dp(8)); isClickable = true
                setOnClickListener { disableMonitor() }
                addContentView(this, FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END).apply { topMargin = dp(30); marginEnd = dp(8) })
                cameraIndicator = this
            }
            indicator.text = "CAM ${monitor.facing.uppercase(Locale.ROOT)} • STOP"
            indicator.bringToFront()
        } else {
            cameraIndicator?.let { (it.parent as? ViewGroup)?.removeView(it) }; cameraIndicator = null
        }
    }
    private fun applyBrightness(value: Float) {
        val attrs = window.attributes
        attrs.screenBrightness = value
        window.attributes = attrs
    }
    private fun setRest(on: Boolean) {
        if (on && restView == null) {
            stopMedia()
            val black = FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                isClickable = true
                contentDescription = "Rest mode. Tap to return to controls."
                setOnClickListener { setRest(false) }
            }
            addContentView(black, ViewGroup.LayoutParams(-1,-1))
            restView = black
            updateCameraIndicator()
            applyBrightness(0.01f)
            syncImmersive()
            log("[REMOTE] Rest mode on")
        } else if (!on && restView != null) {
            restView?.let { (it.parent as? ViewGroup)?.removeView(it) }
            restView = null
            applyBrightness(brightness / 100f)
            syncImmersive()
            log("[INFO] Rest mode off")
        }
    }
    private fun loadLibrary() {
        val saved = getSharedPreferences("giber_media", MODE_PRIVATE).getString("library", "[]") ?: "[]"
        val granted = contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()
        runCatching {
            val arr = JSONArray(saved)
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i); val uri = Uri.parse(item.getString("uri"))
                if (uri in granted) library.add(Clip(item.getString("id"), item.getString("title"), uri))
            }
        }.onFailure { log("[MEDIA] Library could not be loaded") }
    }
    private fun saveLibrary() {
        val arr = JSONArray()
        library.forEach { arr.put(JSONObject().put("id",it.id).put("title",it.title).put("uri",it.uri.toString())) }
        getSharedPreferences("giber_media", MODE_PRIVATE).edit().putString("library", arr.toString()).apply()
    }
    private fun clipKey(uri: Uri): String = runCatching {
        "${uri.authority}:${DocumentsContract.getDocumentId(uri)}"
    }.getOrElse { uri.toString() }
    private fun allClips(): List<Clip> = (library + folderLibrary).distinctBy { clipKey(it.uri) }.distinctBy { canonicalKeys[it.uri] ?: clipKey(it.uri) }
    private fun updateVisualIndex() {
        val uris = (library + folderLibrary).map { it.uri }.distinct()
        if (uris != indexedUris) {
            indexedUris = uris
            val generation = ++indexGeneration
            visualLibrary.canonicalize(uris) { keys -> handler.post {
                if (!destroyed && generation == indexGeneration) {
                    canonicalKeys = keys
                    showLibrary()
                }
            } }
        }
        visualLibrary.update(allClips().associate { it.id to it.uri })
    }
    private fun showLibrary() {
        updateVisualIndex()
        val suffix = if (folderScanning) tr(" · actualizando", " · refreshing") else ""
        libraryText.text = tr("${allClips().size} videos autorizados$suffix", "${allClips().size} authorized videos$suffix")
    }
    private fun loadMediaFolders() {
        val granted = contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()
        val stored = getSharedPreferences("giber_media", MODE_PRIVATE).getString("folders", "[]") ?: "[]"
        runCatching {
            val arr = JSONArray(stored)
            for (i in 0 until arr.length()) {
                val uri = Uri.parse(arr.getString(i))
                if (uri in granted) mediaFolders.add(uri)
            }
        }.onFailure { log("[MEDIA] Folder list could not be loaded") }
    }
    private fun saveMediaFolders() {
        val arr = JSONArray()
        mediaFolders.forEach { arr.put(it.toString()) }
        getSharedPreferences("giber_media", MODE_PRIVATE).edit().putString("folders", arr.toString()).apply()
    }
    private fun showFolderOptions() {
        androidx.appcompat.app.AlertDialog.Builder(this, if (appearance.light) androidx.appcompat.R.style.Theme_AppCompat_Light_Dialog_Alert else androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle(tr("Carpetas multimedia (${mediaFolders.size})", "Media folders (${mediaFolders.size})"))
            .setItems(arrayOf(tr("Agregar carpeta", "Add folder"), tr("Actualizar biblioteca", "Refresh library"), tr("Quitar carpeta", "Remove folder"))) { _, index ->
                when (index) {
                    0 -> pickFolder.launch(null)
                    1 -> refreshFolderLibrary()
                    2 -> {
                        val choices = mediaFolders.toList()
                        if (choices.isNotEmpty()) {
                            val labels = choices.map { runCatching { DocumentsContract.getTreeDocumentId(it) }.getOrDefault(it.lastPathSegment ?: tr("Carpeta", "Folder")) }.toTypedArray()
                            androidx.appcompat.app.AlertDialog.Builder(this, if (appearance.light) androidx.appcompat.R.style.Theme_AppCompat_Light_Dialog_Alert else androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
                                .setTitle(tr("Quitar acceso (no borra archivos)", "Remove access (does not delete files)"))
                                .setItems(labels) { _, selected ->
                                    val tree = choices[selected]
                                    stopMedia()
                                    mediaFolders.remove(tree)
                                    folderLibrary = emptyList()
                                    saveMediaFolders()
                                    runCatching { contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                                    refreshFolderLibrary()
                                }.setNegativeButton(tr("Cancelar", "Cancel"), null).show()
                        }
                    }
                }
            }.setNegativeButton(tr("Cerrar", "Close"), null).show()
    }
    private fun refreshFolderLibrary() {
        if (destroyed) return
        if (folderScanning) { folderRefreshPending = true; return }
        if (mediaFolders.isEmpty()) { folderLibrary = emptyList(); showLibrary(); return }
        val trees = mediaFolders.toList()
        folderScanning = true; showLibrary()
        Thread({
            val found = mutableListOf<Clip>()
            var failures = 0
            for (tree in trees) {
                try {
                    val root = DocumentsContract.getTreeDocumentId(tree)
                    val pending = java.util.ArrayDeque<String>()
                    val visited = mutableSetOf<String>()
                    pending.add(root)
                    while (!pending.isEmpty()) {
                        val dir = pending.removeFirst()
                        if (!visited.add(dir)) continue
                        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir)
                        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
                        val cursor = contentResolver.query(children, columns, null, null, null) ?: error("Cannot read directory")
                        cursor.use { c ->
                            while (c.moveToNext()) {
                                val docId = c.getString(0) ?: continue
                                val name = c.getString(1) ?: "Video"
                                val mime = c.getString(2) ?: ""
                                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                    if (!visited.contains(docId)) pending.add(docId)
                                } else if (mime.startsWith("video/") || name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in setOf("mp4","m4v","mkv","webm","mov","avi","3gp","mpeg","mpg")) {
                                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                                    val id = UUID.nameUUIDFromBytes(clipKey(uri).toByteArray(Charsets.UTF_8)).toString()
                                    found.add(Clip(id, name, uri))
                                }
                            }
                        }
                    }
                } catch (e: Exception) { failures++ }
            }
            handler.post {
                if (!destroyed) {
                    folderScanning = false
                    if (trees == mediaFolders.toList()) {
                        folderLibrary = found.distinctBy { clipKey(it.uri) }.sortedBy { it.title.lowercase(java.util.Locale.ROOT) }
                        log("[MEDIA] Folder videos: ${folderLibrary.size}; unavailable folders: $failures")
                    }
                    showLibrary()
                    if (folderRefreshPending) { folderRefreshPending = false; refreshFolderLibrary() }
                }
            }
        }, "GiberFolderScan").start()
    }
    private fun playClip(id: String) {
        check(foreground) { "Open Giber on tablet first" }
        val clip = allClips().firstOrNull { it.id == id } ?: error("Video not approved")
        visualLibrary.idle = false
        stopMedia(); setRest(false)
        // Set a conservative starting index, never increase existing volume.
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, minOf(current, max / 4), 0)
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); isClickable = true }
        val video = mediaEngine.create(this, clip.uri) { session, state, detail ->
            if (player === session) {
                when (state) {
                    "playing" -> if (foreground && restView == null) mediaStatus = "playing" else stopMedia()
                    "completed" -> { stopMedia(); log("[MEDIA] Completed") }
                    "error" -> { stopMedia(); mediaStatus = "error"; mediaError = detail; log("[MEDIA] $mediaError") }
                }
            }
        }
        if (video == null) {
            mediaStatus = "error"; mediaError = "Previous media worker still busy; retry or restart GIBER"
            log("[MEDIA] $mediaError"); return
        }
        frame.addView(video.view, FrameLayout.LayoutParams(-1,-1,Gravity.CENTER))
        val exit = Button(this).apply { text = "Stop / Exit"; isAllCaps = false; setOnClickListener { stopMedia() } }
        frame.addView(exit, FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(12),dp(12),dp(12),dp(24)) })
        playerFrame = frame; player = video; activeClip = clip; mediaStatus = "loading"; mediaError = ""
        timerDeadline = SystemClock.elapsedRealtime() + timerMinutes * 60_000L
        handler.postDelayed(timerStop, timerMinutes * 60_000L)
        addContentView(frame, ViewGroup.LayoutParams(-1,-1))
        updateCameraIndicator()
        syncImmersive()
        log("[MEDIA] Playback requested (worker)")
    }
    private fun stopMedia() {
        handler.removeCallbacks(timerStop); timerDeadline = 0L
        val old = player; player = null
        old?.let { runCatching { it.stopPlayback() } }
        playerFrame?.let { (it.parent as? ViewGroup)?.removeView(it) }
        playerFrame = null; activeClip = null; mediaStatus = "idle"; mediaError = ""
        syncImmersive()
    }
    override fun onResume() {
        super.onResume(); foreground = true
        getSystemService(android.app.NotificationManager::class.java)?.cancel(800)
        if (!startupEvaluated) { startupEvaluated = true; startupServer() }
        syncImmersive()
    }
    override fun onPause() { foreground = false; visualLibrary.idle = false; disableMonitor(); stopMedia(); super.onPause() }
    private fun stateJson(): String {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1
        val temp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val volume = (audio.getStreamVolume(AudioManager.STREAM_MUSIC)*100f/max).roundToInt()
        val ips = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces()).flatMap { nic ->
                Collections.list(nic.inetAddresses).filterIsInstance<Inet4Address>()
                    .filter { !it.isLoopbackAddress && it.isSiteLocalAddress }.mapNotNull { it.hostAddress }
            }.joinToString(", ")
        }.getOrDefault("")
        return JSONObject().apply {
            if (level >= 0 && scale > 0) put("battery", (level*100f/scale).roundToInt()) else put("battery", JSONObject.NULL)
            if (temp != Int.MIN_VALUE) put("temp", temp/10.0) else put("temp", JSONObject.NULL)
            put("deviceName", appearance.name)
            put("charging", (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED,0) ?: 0) != 0)
            put("volume", volume); put("brightness", brightness); put("rest", restView != null)
            put("ips", ips); put("uptime", (SystemClock.elapsedRealtime()-serverStarted)/1000)
            put("library", JSONArray().apply { allClips().forEach { put(JSONObject().put("id",it.id).put("title",it.title)) } })
            put("favorites", JSONArray(favorites.toList().sorted()))
            put("mediaId", activeClip?.id ?: "")
            put("mediaStatus", mediaStatus); put("mediaError", mediaError); put("mediaTitle", activeClip?.title ?: "")
            put("position", runCatching { (player?.currentPosition ?: 0).coerceAtLeast(0)/1000 }.getOrDefault(0))
            put("duration", runCatching { (player?.duration ?: 0).coerceAtLeast(0)/1000 }.getOrDefault(0))
            put("cameraFrontAvailable", hasCamera("front")); put("cameraRearAvailable", hasCamera("rear"))
            put("cameraAllowed", cameraAllowed); put("cameraState", monitor.state)
            put("cameraFacing", monitor.facing); put("cameraDetail", monitor.detail)
            put("cameraRotation", monitor.rotation); put("cameraResolution", monitor.resolution)
            put("timerMinutes", timerMinutes)
            put("remaining", if (timerDeadline == 0L) 0 else ((timerDeadline-SystemClock.elapsedRealtime()).coerceAtLeast(0L)+999)/1000)
        }.toString()
    }
    private fun codecs() {
        thread(name = "giber-codecs") {
            val report = try {
                val infos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
                infos.filter { it.isEncoder && !it.isAlias && it.supportedTypes.any { t -> t.startsWith("video/") } }
                    .joinToString("\n") { c ->
                        val types = c.supportedTypes.filter { it.startsWith("video/") }
                        val details = types.joinToString { t ->
                            val hd = runCatching { c.getCapabilitiesForType(t).videoCapabilities?.areSizeAndRateSupported(1280,720,30.0) == true }.getOrDefault(false)
                            "$t 720p30=$hd"
                        }
                        "${c.name} | HW=${c.isHardwareAccelerated} | $details"
                    }.ifBlank { "No video encoders found" }
            } catch (e: Exception) { "[FAIL] Codec query: ${e.message}" }
            handler.post { log(report) }
        }
    }
    override fun onDestroy() {
        setupDialog?.dismiss(); kioskDialog?.dismiss()
        kioskSalt?.fill(0); kioskDigest?.fill(0); kioskSalt = null; kioskDigest = null
        closeDirectServer(); directWorker.shutdownNow()
        visualLibrary.close()
        mdnsProbe.close()
        disableMonitor(); monitor.close(); handler.removeCallbacks(monitorWatch); secureServer?.close(); secureServer = null
        stopMedia(); if (mediaEngineDelegate.isInitialized()) mediaEngine.close(); destroyed = true; serverEnabled = false; reservation?.close(); reservation = null
        super.onDestroy()
    }
}
