package com.giber.mediasystem

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

internal object GiberAppearance {
    // GIBER_RELEASE_092: source of truth is the installed APK manifest.
    fun installedVersion(context: Context): String =
        runCatching {
            context.packageManager.getPackageInfo(
                context.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0L)
            ).versionName ?: "—"
        }.getOrDefault("—")
    const val PREFS = "giber_appearance"
    data class Settings(val name: String, val language: String, val theme: String, val english: Boolean, val light: Boolean)
    fun cleanName(value: String): String = value.filterNot { Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() }.trim().take(40).ifBlank { "GIBER" }
    fun read(context: Context): Settings {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lang = p.getString("language", "auto").takeIf { it in listOf("auto", "es", "en") } ?: "auto"
        val theme = p.getString("theme", "dark").takeIf { it in listOf("auto", "dark", "light") } ?: "dark"
        val config = context.resources.configuration
        val english = lang == "en" || (lang == "auto" && config.locales[0].language != "es")
        val light = theme == "light" || (theme == "auto" && (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES)
        return Settings(cleanName(p.getString("name", "GIBER") ?: "GIBER"), lang, theme, english, light)
    }
    fun color(light: Boolean, r: Int, g: Int, b: Int): Int {
        val value = Color.rgb(r,g,b)
        if (!light) return value
        return when(value) {
            Color.rgb(16,21,28) -> Color.rgb(245,248,251)
            Color.rgb(225,234,242) -> Color.rgb(25,39,52)
            Color.rgb(170,185,202) -> Color.rgb(70,88,104)
            Color.rgb(125,211,252) -> Color.rgb(0,87,130)
            Color.rgb(32,40,50) -> Color.WHITE
            Color.rgb(51,64,80) -> Color.rgb(203,215,226)
            Color.rgb(125,139,151) -> Color.rgb(100,115,128)
            Color.rgb(39,49,60) -> Color.rgb(228,234,240)
            Color.rgb(54,91,115) -> Color.rgb(30,79,114)
            Color.rgb(40,51,65) -> Color.rgb(54,76,97)
            Color.rgb(36,72,98) -> Color.rgb(20,81,120)
            Color.rgb(76,101,124) -> Color.rgb(89,116,140)
            Color.rgb(134,239,172) -> Color.rgb(22,110,59)
            Color.rgb(252,165,165) -> Color.rgb(173,40,40)
            else -> value
        }
    }
    // Only replace exact static markup or quoted JS display strings. Never translate API paths or media identifiers.
    fun web(input: String, settings: Settings): String {
        var html = input
        if (settings.english) {
            html = html.replace("<html lang=\"es\">", "<html lang=\"en\">")
            for ((es,en) in webText) {
                html = html.replace(">$es<", ">$en<").replace(">$es<span", ">$en<span")
                    .replace("aria-label=\"$es\"", "aria-label=\"$en\"")
                    .replace("placeholder=\"$es\"", "placeholder=\"$en\"")
                    .replace("'$es'", "'$en'")
            }
        }
        if (settings.light) html = html.replace("</style>", lightCss + "</style>")
        return html
    }
    private val webText = listOf(
        "Conectando..." to "Connecting...",
        "Inicio" to "Home",
        "Batería" to "Battery",
        "Temperatura batería" to "Battery temperature",
        "No es temperatura CPU" to "Not CPU temperature",
        "Accesos rápidos" to "Quick access",
        "Biblioteca" to "Library",
        "Direcciones IP" to "IP addresses",
        "Tiempo del servidor" to "Server uptime",
        "Solo red privada. Panel HTTPS. Sin audio ni grabación. Monitor complementario." to "Private network only. HTTPS panel. No audio or recording. Supplementary monitor.",
        "Reproducción" to "Playback",
        "Progreso " to "Progress ",
        "Límite para el próximo video" to "Time limit for next video",
        "Videos locales" to "Local videos",
        "Añade archivos desde la tablet. No hay reproducción automática." to "Add files from the tablet. No autoplay.",
        "Buscar video" to "Search videos",
        "Nombre del video…" to "Video name…",
        "Todos" to "All",
        "Favoritos" to "Favorites",
        "Cargando biblioteca…" to "Loading library…",
        "Anterior" to "Previous",
        "Siguiente" to "Next",
        "Conexión segura requerida" to "Secure connection required",
        "Abre la dirección HTTPS o escanea el QR seguro de la tablet para utilizar las cámaras." to "Open the HTTPS address or scan the secure QR on the tablet to use cameras.",
        "Volumen multimedia " to "Media volume ",
        "Límite de prueba: 50% del índice de volumen." to "Test limit: 50% of the volume index.",
        "Brillo de la app " to "App brightness ",
        "Modo descanso " to "Rest mode ",
        "Activar descanso" to "Enable rest mode",
        "Pantalla negra y brillo mínimo; toca la tablet para salir." to "Black screen and minimum brightness; tap the tablet to exit.",
        "Controles de reproducción" to "Playback controls",
        "Sin reproducción" to "No playback",
        "Progreso" to "Progress",
        "Video anterior" to "Previous video",
        "Pausar" to "Pause",
        "Continuar" to "Resume",
        "Video siguiente" to "Next video",
        "■ Detener" to "■ Stop",
        "Apagar cámara" to "Turn off camera",
        "Navegación principal" to "Main navigation",
        "Conectando…" to "Connecting…",
        "Frontal" to "Front",
        "Trasera" to "Rear",
        "Detener cámara" to "Stop camera",
        "Habilita el monitor en la tablet." to "Enable the monitor on the tablet.",
        "Sin conexión — control no disponible" to "Disconnected — control unavailable",
        "Monitor: sin conexión" to "Monitor: disconnected",
        "Duración no disponible" to "Duration unavailable",
        " de " to " of ",
        " en biblioteca" to " in library",
        "No hay coincidencias" to "No matches",
        "No hay videos autorizados" to "No authorized videos",
        "Miniatura pendiente" to "Thumbnail pending",
        "Vista previa solo en HTTPS" to "Preview only over HTTPS",
        "Favorito: " to "Favorite: ",
        "Tiempo restante de sesión: " to "Session time remaining: ",
        "Con alimentación" to "Charging",
        "Sin alimentación" to "Not charging",
        "Activo" to "Active",
        "Inactivo" to "Inactive",
        "Restaurar pantalla" to "Restore screen",
        "Conectado a GIBER" to "Connected to GIBER",
        "Sin conexión. Reintentando…" to "Disconnected. Retrying…",
        "No se confirmó el comando" to "Command not confirmed",
        "Sin cámara compatible — modo multimedia" to "No compatible camera — media-only mode",
        "Bloqueado en tablet — " to "Locked on tablet — ",
        "El resto de GIBER sigue disponible." to "Other GIBER features remain available.",
        "Hasta 5 imágenes/s; sin grabación." to "Up to 5 frames/s; no recording.",
        "Monitor iniciando" to "Monitor starting",
        "Monitor activo · " to "Monitor active · "
    )
    private val lightCss = """
        :root{color-scheme:light}body{background:#f5f8fb;color:#192734}p,small{color:#465868}.card{background:#fff;border-color:#cbd7e2}hr{border-color:#cbd7e2}
        #transport{background:#fff;border-color:#aabccb;box-shadow:0 -4px 20px #19344a22}#transport #playing{color:#192734}#librarySearch,#timer{background:#fff;color:#192734;border-color:#59748c}
        #library button{background:#e6eef5;color:#192734}#library button[aria-current=true]{background:#cde5f5;border-color:#005782}#library .clipduration,#library .favorite{color:#465868}#library .favorite[aria-pressed=true]{color:#855600}
        .ok,#cameraDock{color:#166e3b}.bad{color:#ad2828}#giberNav{border-color:#cbd7e2}#giberNav button{color:#465868}#giberNav button[aria-current=page]{color:#005782;background:#dbeaf4;border-color:#8cacc4}
        input{accent-color:#005782}#transportFill{background:#005782}button:focus-visible{outline-color:#005782}
    """.trimIndent()
}
