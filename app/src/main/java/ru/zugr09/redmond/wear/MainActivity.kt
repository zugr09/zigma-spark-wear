package ru.zugr09.redmond.wear

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {

    companion object {
        private const val PREFS_NAME = "zigma_wear_prefs"
        private const val KEY_HOST = "saved_host"
        private const val KEY_TOKEN = "saved_token"
        private const val KEY_DOCK_ACTION = "saved_dock_action"
        private const val DEFAULT_PORT = 8765
        private const val GITHUB_API_RELEASES = "https://api.github.com/repos/zugr09/zigma-spark-wear/releases"
    }

    enum class LinkState {
        ONLINE,
        SLEEP,
        OFFLINE
    }

    data class Strings(
        val btnStart: String,
        val btnPause: String,
        val btnDock: String,
        val statusOnline: String,
        val statusSleep: String,
        val statusOffline: String,
        val diagWaiting: String,
        val diagSearching: String,
        val diagFound: String,
        val diagNotFound: String,
        val settingsTitle: String,
        val ipLabel: String,
        val tokenLabel: String,
        val tokenHint: String,
        val saveBtn: String,
        val scanBtn: String,
        val scanningBtn: String,
        val versionPrefix: String,
        val checkUpdateBtn: String,
        val checkingGithub: String,
        val upToDate: String,
        val noApkFound: String,
        val downloadingPrefix: String,
        val installingPrefix: String,
        val closeBtn: String
    )

    private fun resolveStrings(): Strings {
        return when (Locale.getDefault().language.lowercase()) {
            "ru" -> Strings(
                btnStart = "Старт",
                btnPause = "Пауза",
                btnDock = "На базу",
                statusOnline = "В сети",
                statusSleep = "Сон",
                statusOffline = "Нет связи",
                diagWaiting = "Ожидание подключения",
                diagSearching = "Поиск пылесоса в Wi-Fi...",
                diagFound = "Найден пылесос: ",
                diagNotFound = "Пылесос в Wi-Fi не найден",
                settingsTitle = "Настройки пылесоса",
                ipLabel = "IP-адрес или домен",
                tokenLabel = "Ключ доступа (пароль)",
                tokenHint = "Введите пароль панели",
                saveBtn = "Сохранить и подключить",
                scanBtn = "Найти пылесос по Wi-Fi",
                scanningBtn = "Поиск пылесоса...",
                versionPrefix = "Версия: ",
                checkUpdateBtn = "Проверить обновление",
                checkingGithub = "Проверка GitHub...",
                upToDate = "Установлена последняя версия",
                noApkFound = "Релиз с APK не найден",
                downloadingPrefix = "Скачивание ",
                installingPrefix = "Установка ",
                closeBtn = "Закрыть"
            )
            "de" -> Strings(
                btnStart = "Start",
                btnPause = "Pause",
                btnDock = "Basis",
                statusOnline = "Online",
                statusSleep = "Schlaf",
                statusOffline = "Offline",
                diagWaiting = "Warte auf Verbindung",
                diagSearching = "Suche im WLAN...",
                diagFound = "Gefunden: ",
                diagNotFound = "Kein Roboter im WLAN",
                settingsTitle = "Roboter-Einstellungen",
                ipLabel = "IP-Adresse oder Domain",
                tokenLabel = "Zugangsschlüssel (Passwort)",
                tokenHint = "Passwort eingeben",
                saveBtn = "Speichern & Verbinden",
                scanBtn = "Im WLAN suchen",
                scanningBtn = "Suche läuft...",
                versionPrefix = "Version: ",
                checkUpdateBtn = "Nach Update suchen",
                checkingGithub = "Prüfe GitHub...",
                upToDate = "Aktuelle Version installiert",
                noApkFound = "Kein APK-Release gefunden",
                downloadingPrefix = "Lade herunter ",
                installingPrefix = "Installiere ",
                closeBtn = "Schließen"
            )
            "es" -> Strings(
                btnStart = "Iniciar",
                btnPause = "Pausa",
                btnDock = "Base",
                statusOnline = "En línea",
                statusSleep = "Reposo",
                statusOffline = "Sin red",
                diagWaiting = "Esperando conexión",
                diagSearching = "Buscando en Wi-Fi...",
                diagFound = "Encontrado: ",
                diagNotFound = "Robot no encontrado en Wi-Fi",
                settingsTitle = "Ajustes del robot",
                ipLabel = "Dirección IP o dominio",
                tokenLabel = "Clave de acceso (contraseña)",
                tokenHint = "Introduce la contraseña",
                saveBtn = "Guardar y conectar",
                scanBtn = "Buscar robot por Wi-Fi",
                scanningBtn = "Buscando...",
                versionPrefix = "Versión: ",
                checkUpdateBtn = "Buscar actualización",
                checkingGithub = "Comprobando GitHub...",
                upToDate = "Última versión instalada",
                noApkFound = "No se encontró APK",
                downloadingPrefix = "Descargando ",
                installingPrefix = "Instalando ",
                closeBtn = "Cerrar"
            )
            "pl" -> Strings(
                btnStart = "Start",
                btnPause = "Pauza",
                btnDock = "Baza",
                statusOnline = "Online",
                statusSleep = "Uśpienie",
                statusOffline = "Brak sieci",
                diagWaiting = "Oczekiwanie na połączenie",
                diagSearching = "Szukanie w Wi-Fi...",
                diagFound = "Znaleziono: ",
                diagNotFound = "Nie znaleziono w Wi-Fi",
                settingsTitle = "Ustawienia robota",
                ipLabel = "Adres IP lub domena",
                tokenLabel = "Klucz dostępu (hasło)",
                tokenHint = "Wpisz hasło panelu",
                saveBtn = "Zapisz i połącz",
                scanBtn = "Szukaj robota w Wi-Fi",
                scanningBtn = "Szukanie...",
                versionPrefix = "Wersja: ",
                checkUpdateBtn = "Sprawdź aktualizację",
                checkingGithub = "Sprawdzanie GitHub...",
                upToDate = "Zainstalowano najnowszą wersję",
                noApkFound = "Nie znaleziono pliku APK",
                downloadingPrefix = "Pobieranie ",
                installingPrefix = "Instalacja ",
                closeBtn = "Zamknij"
            )
            "fr" -> Strings(
                btnStart = "Démarrer",
                btnPause = "Pause",
                btnDock = "Base",
                statusOnline = "En ligne",
                statusSleep = "Veille",
                statusOffline = "Hors ligne",
                diagWaiting = "En attente de connexion",
                diagSearching = "Recherche Wi-Fi...",
                diagFound = "Trouvé : ",
                diagNotFound = "Aucun robot sur le Wi-Fi",
                settingsTitle = "Paramètres du robot",
                ipLabel = "Adresse IP ou domaine",
                tokenLabel = "Clé d'accès (mot de passe)",
                tokenHint = "Entrez le mot de passe",
                saveBtn = "Enregistrer et connecter",
                scanBtn = "Chercher sur le Wi-Fi",
                scanningBtn = "Recherche...",
                versionPrefix = "Version : ",
                checkUpdateBtn = "Vérifier les mises à jour",
                checkingGithub = "Vérification GitHub...",
                upToDate = "Dernière version installée",
                noApkFound = "Aucun APK trouvé",
                downloadingPrefix = "Téléchargement ",
                installingPrefix = "Installation ",
                closeBtn = "Fermer"
            )
            else -> Strings(
                btnStart = "Start",
                btnPause = "Pause",
                btnDock = "Dock",
                statusOnline = "Online",
                statusSleep = "Sleep",
                statusOffline = "Offline",
                diagWaiting = "Waiting for connection",
                diagSearching = "Scanning Wi-Fi...",
                diagFound = "Found vacuum: ",
                diagNotFound = "Vacuum not found on Wi-Fi",
                settingsTitle = "Vacuum Settings",
                ipLabel = "IP Address or Domain",
                tokenLabel = "Access Key (Password)",
                tokenHint = "Enter panel password",
                saveBtn = "Save & Connect",
                scanBtn = "Find Vacuum on Wi-Fi",
                scanningBtn = "Scanning...",
                versionPrefix = "Version: ",
                checkUpdateBtn = "Check for Update",
                checkingGithub = "Checking GitHub...",
                upToDate = "Latest version installed",
                noApkFound = "No APK release found",
                downloadingPrefix = "Downloading ",
                installingPrefix = "Installing ",
                closeBtn = "Close"
            )
        }
    }
    private lateinit var str: Strings

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var rootContainer: FrameLayout
    private lateinit var watchCanvasView: RobotWatchView
    private var settingsOverlay: ScrollView? = null

    private var savedHost: String = ""
    private var savedToken: String = ""
    private var savedDockAction: String = ""
    private var sessionCookie: String = ""

    private var batteryPercent: Int = -1
    private var linkState: LinkState = LinkState.OFFLINE
    private var lastDiagMessage: String = ""
    private var isPollingActive: Boolean = false
    private var isScanningNetwork: Boolean = false
    private var lastCommandTimestamp: Long = 0L

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isPollingActive) return
            fetchRobotStatus()
            mainHandler.postDelayed(this, 2500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        str = resolveStrings()
        lastDiagMessage = str.diagWaiting

        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            val msg = throwable.message ?: throwable.javaClass.simpleName
            lastDiagMessage = "Error: $msg"
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        savedHost = prefs.getString(KEY_HOST, "")?.trim().orEmpty()
        savedToken = prefs.getString(KEY_TOKEN, "")?.trim().orEmpty()
        savedDockAction = prefs.getString(KEY_DOCK_ACTION, "")?.trim().orEmpty()

        buildMainUi()

        if (savedHost.isEmpty()) {
            scanLocalNetworkForVacuum(autoOpenPasswordOnFound = true)
        }
    }

    override fun onResume() {
        super.onResume()
        str = resolveStrings()
        if (savedHost.isNotEmpty()) {
            startPolling()
        }
    }

    override fun onPause() {
        super.onPause()
        stopPolling()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopPolling()
        executor.shutdownNow()
    }

    private fun buildMainUi() {
        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        watchCanvasView = RobotWatchView(this).apply {
            setLabels(str.btnStart, str.btnPause, str.btnDock)
            onStartClick = { sendRobotCommand("clean") }
            onPauseClick = { sendRobotCommand("pause") }
            onDockClick = { sendDockCommandWithFallback() }
            onStatusPillClick = { openSettingsOverlay(autoFocusToken = false) }
        }

        rootContainer.addView(
            watchCanvasView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootContainer)
        refreshWatchFace()
    }

    private fun startPolling() {
        if (isPollingActive) return
        isPollingActive = true
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.post(pollRunnable)
    }

    private fun stopPolling() {
        isPollingActive = false
        mainHandler.removeCallbacks(pollRunnable)
    }

    private fun refreshWatchFace() {
        watchCanvasView.setLabels(str.btnStart, str.btnPause, str.btnDock)
        watchCanvasView.updateState(
            battery = batteryPercent,
            state = linkState,
            statusLabel = when (linkState) {
                LinkState.ONLINE -> str.statusOnline
                LinkState.SLEEP -> str.statusSleep
                LinkState.OFFLINE -> str.statusOffline
            }
        )
    }

    private fun buildBaseUrl(rawHost: String): String {
        val clean = rawHost.trim().removeSuffix("/")
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            return clean
        }
        return if (clean.contains(":")) {
            "http://$clean"
        } else {
            "http://$clean:$DEFAULT_PORT"
        }
    }

    private fun applyAuthHeaders(conn: HttpURLConnection) {
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("X-Zigma-Request", "1")
        if (savedToken.isNotEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer $savedToken")
            conn.setRequestProperty("X-Access-Key", savedToken)
        }
        if (sessionCookie.isNotEmpty()) {
            conn.setRequestProperty("Cookie", sessionCookie)
        }
    }

    private fun tryLoginSession(baseUrl: String) {
        if (savedToken.isEmpty()) return
        val loginPaths = listOf("/api/login", "/login", "/api/auth")
        val payloads = listOf(
            JSONObject().put("password", savedToken).toString(),
            JSONObject().put("key", savedToken).toString(),
            JSONObject().put("token", savedToken).toString()
        )
        for (path in loginPaths) {
            for (body in payloads) {
                try {
                    val conn = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 2500
                        readTimeout = 2500
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("X-Zigma-Request", "1")
                    }
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val setCookie = conn.getHeaderField("Set-Cookie")
                    if (!setCookie.isNullOrEmpty()) {
                        sessionCookie = setCookie.substringBefore(";")
                    }
                    if (code in 200..299) {
                        val respText = conn.inputStream.bufferedReader().use { it.readText() }
                        val json = JSONObject(respText)
                        val tok = json.optString("token", json.optString("access_token", ""))
                        if (tok.isNotEmpty() && sessionCookie.isEmpty()) {
                            sessionCookie = "session=$tok"
                        }
                        conn.disconnect()
                        return
                    }
                    conn.disconnect()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun fetchRobotStatus() {
        if (savedHost.isEmpty()) return
        val baseUrl = buildBaseUrl(savedHost)

        executor.execute {
            try {
                var conn = (URL("$baseUrl/api/status").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3000
                    readTimeout = 3000
                    applyAuthHeaders(this)
                }

                var code = conn.responseCode
                if (code == 401 || code == 403) {
                    conn.disconnect()
                    tryLoginSession(baseUrl)
                    conn = (URL("$baseUrl/api/status").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 3000
                        readTimeout = 3000
                        applyAuthHeaders(this)
                    }
                    code = conn.responseCode
                }

                if (code in 200..299) {
                    val raw = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
                    conn.disconnect()
                    parseStatusJson(raw)
                } else {
                    conn.disconnect()
                    lastDiagMessage = "HTTP $code ($savedHost)"
                    mainHandler.post {
                        linkState = LinkState.OFFLINE
                        refreshWatchFace()
                    }
                }
            } catch (e: Exception) {
                lastDiagMessage = "Offline ($savedHost): ${e.message ?: e.javaClass.simpleName}"
                mainHandler.post {
                    linkState = LinkState.OFFLINE
                    refreshWatchFace()
                }
            }
        }
    }

    private fun parseStatusJson(raw: String) {
        try {
            val root = JSONObject(raw)
            val extractedBattery = findBatteryRecursive(root)
            val workingStatus = findStringRecursive(
                root,
                listOf("working_status", "state", "status_text", "robot_state", "status")
            )
            val coreActive = root.optBoolean("core_active", true)

            mainHandler.post {
                if (extractedBattery in 0..100) {
                    batteryPercent = extractedBattery
                }
                val lower = workingStatus.lowercase()
                linkState = when {
                    lower.contains("sleep") || lower.contains("standby") || lower.contains("idle") || !coreActive -> LinkState.SLEEP
                    else -> LinkState.ONLINE
                }
                lastDiagMessage = "OK ($savedHost): ${workingStatus.ifEmpty { str.statusOnline }}"
                refreshWatchFace()
            }
        } catch (e: Exception) {
            lastDiagMessage = "JSON: ${e.message ?: "format"}"
            mainHandler.post {
                linkState = LinkState.ONLINE
                refreshWatchFace()
            }
        }
    }

    private fun findBatteryRecursive(obj: JSONObject): Int {
        val candidateKeys = listOf(
            "battery", "battery_percent", "battery_level", "battery_soc",
            "soc", "power", "charge", "elec", "electricity"
        )
        for (key in candidateKeys) {
            if (obj.has(key)) {
                val v = obj.optInt(key, -1)
                if (v in 0..100) return v
            }
        }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val child = obj.optJSONObject(k)
            if (child != null) {
                val nested = findBatteryRecursive(child)
                if (nested in 0..100) return nested
            }
        }
        return -1
    }

    private fun findStringRecursive(obj: JSONObject, targetKeys: List<String>): String {
        for (key in targetKeys) {
            if (obj.has(key)) {
                val v = obj.optString(key, "")
                if (v.isNotEmpty() && !v.startsWith("{")) return v
            }
        }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val child = obj.optJSONObject(k)
            if (child != null) {
                val nested = findStringRecursive(child, targetKeys)
                if (nested.isNotEmpty()) return nested
            }
        }
        return ""
    }

    private fun sendRobotCommand(action: String) {
        val now = System.currentTimeMillis()
        if (now - lastCommandTimestamp < 400L) return
        lastCommandTimestamp = now

        if (savedHost.isEmpty()) {
            openSettingsOverlay(autoFocusToken = false)
            return
        }

        val payloadObj = JSONObject().put("action", action)
        if (action == "clean") {
            payloadObj.put("fan_power", 2)
        }
        val payload = payloadObj.toString()

        executor.execute {
            val ok = executeCommandRequest(payload)
            if (ok) {
                mainHandler.post {
                    linkState = LinkState.ONLINE
                    refreshWatchFace()
                }
                fetchRobotStatus()
            }
        }
    }

    private fun sendDockCommandWithFallback() {
        val now = System.currentTimeMillis()
        if (now - lastCommandTimestamp < 400L) return
        lastCommandTimestamp = now

        if (savedHost.isEmpty()) {
            openSettingsOverlay(autoFocusToken = false)
            return
        }

        executor.execute {
            val candidates = if (savedDockAction.isNotEmpty()) {
                listOf(savedDockAction, "dock", "charge", "return", "go_home", "home").distinct()
            } else {
                listOf("dock", "charge", "return", "go_home", "home")
            }

            for (candidate in candidates) {
                val payload = JSONObject().put("action", candidate).toString()
                if (executeCommandRequest(payload)) {
                    if (savedDockAction != candidate) {
                        savedDockAction = candidate
                        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putString(KEY_DOCK_ACTION, candidate)
                            .apply()
                    }
                    mainHandler.post {
                        linkState = LinkState.ONLINE
                        refreshWatchFace()
                    }
                    fetchRobotStatus()
                    return@execute
                }
            }
        }
    }

    private fun executeCommandRequest(payload: String): Boolean {
        val baseUrl = buildBaseUrl(savedHost)
        return try {
            var conn = (URL("$baseUrl/api/commands").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 4000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                applyAuthHeaders(this)
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

            var code = conn.responseCode
            if (code == 401 || code == 403) {
                conn.disconnect()
                tryLoginSession(baseUrl)
                conn = (URL("$baseUrl/api/commands").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4000
                    readTimeout = 4000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    applyAuthHeaders(this)
                }
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                code = conn.responseCode
            }

            conn.disconnect()
            if (code in 200..299) {
                lastDiagMessage = "OK: $payload"
                true
            } else {
                lastDiagMessage = "HTTP $code: $payload"
                false
            }
        } catch (e: Exception) {
            lastDiagMessage = "Net: ${e.message ?: "error"}"
            false
        }
    }

    private fun isZigmaVacuumHost(ip: String): Boolean {
        if (!isPortOpen(ip, DEFAULT_PORT, 240)) return false
        return try {
            val conn = (URL("http://$ip:$DEFAULT_PORT/api/status").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 450
                readTimeout = 450
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-Zigma-Request", "1")
            }
            val code = conn.responseCode
            val serverHeader = conn.getHeaderField("Server").orEmpty().lowercase()
            val contentType = conn.getHeaderField("Content-Type").orEmpty().lowercase()
            val bodySample = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.use { it.readText() }?.take(200).orEmpty().lowercase()
            } catch (_: Exception) {
                ""
            }
            conn.disconnect()

            when {
                bodySample.contains("battery") || bodySample.contains("working_status") || bodySample.contains("zigma") -> true
                (code == 401 || code == 403) && (contentType.contains("json") || bodySample.contains("auth") || bodySample.contains("token") || serverHeader.contains("uvicorn") || serverHeader.contains("aiohttp") || serverHeader.contains("python")) -> true
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun scanLocalNetworkForVacuum(autoOpenPasswordOnFound: Boolean, onDone: ((String?) -> Unit)? = null) {
        if (isScanningNetwork) return
        isScanningNetwork = true
        lastDiagMessage = str.diagSearching

        executor.execute {
            val subnet = detectLocalSubnet()
            var foundIp: String? = null

            val scanPool = Executors.newFixedThreadPool(28)
            val lock = Any()

            for (i in 2..254) {
                val candidateIp = "$subnet.$i"
                scanPool.execute {
                    synchronized(lock) {
                        if (foundIp != null) return@execute
                    }
                    if (isZigmaVacuumHost(candidateIp)) {
                        synchronized(lock) {
                            if (foundIp == null) {
                                foundIp = candidateIp
                            }
                        }
                    }
                }
            }

            scanPool.shutdown()
            try {
                scanPool.awaitTermination(6, TimeUnit.SECONDS)
            } catch (_: Exception) {
            }

            mainHandler.post {
                isScanningNetwork = false
                val ip = foundIp
                if (ip != null) {
                    savedHost = ip
                    lastDiagMessage = str.diagFound + ip
                    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_HOST, savedHost)
                        .apply()
                    onDone?.invoke(ip)
                    if (autoOpenPasswordOnFound && savedToken.isEmpty()) {
                        openSettingsOverlay(autoFocusToken = true)
                    } else {
                        startPolling()
                    }
                } else {
                    lastDiagMessage = str.diagNotFound
                    onDone?.invoke(null)
                }
            }
        }
    }

    private fun detectLocalSubnet(): String {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                val b1 = ipInt and 0xff
                val b2 = (ipInt shr 8) and 0xff
                val b3 = (ipInt shr 16) and 0xff
                if (b1 > 0) return "$b1.$b2.$b3"
            }
        } catch (_: Exception) {
        }
        return "10.10.0"
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun openSettingsOverlay(autoFocusToken: Boolean) {
        closeSettingsOverlay()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(24), dp(26), dp(36))
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val title = TextView(this).apply {
            text = str.settingsTitle
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        container.addView(title)

        val diagInfo = TextView(this).apply {
            text = lastDiagMessage
            setTextColor(Color.parseColor("#80CBC4"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
        }
        container.addView(diagInfo)

        val ipLabel = TextView(this).apply {
            text = str.ipLabel
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(8), 0, dp(4))
        }
        container.addView(ipLabel)

        val ipInput = EditText(this).apply {
            setText(savedHost)
            hint = "10.10.0.56"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#546E7A"))
            setBackgroundColor(Color.parseColor("#161A22"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isSingleLine = true
        }
        container.addView(ipInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val tokenLabel = TextView(this).apply {
            text = str.tokenLabel
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(10), 0, dp(4))
        }
        container.addView(tokenLabel)

        val tokenInput = EditText(this).apply {
            setText(savedToken)
            hint = str.tokenHint
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#546E7A"))
            setBackgroundColor(Color.parseColor("#161A22"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isSingleLine = true
        }
        container.addView(tokenInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val saveBtn = Button(this).apply {
            text = str.saveBtn
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.parseColor("#00E676"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener {
                savedHost = ipInput.text.toString().trim()
                savedToken = tokenInput.text.toString().trim()
                sessionCookie = ""
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_HOST, savedHost)
                    .putString(KEY_TOKEN, savedToken)
                    .apply()
                closeSettingsOverlay()
                if (savedHost.isNotEmpty()) {
                    startPolling()
                    fetchRobotStatus()
                }
            }
        }
        val btnParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }
        container.addView(saveBtn, btnParams)

        val scanBtn = Button(this).apply {
            text = str.scanBtn
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E242E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener {
                text = str.scanningBtn
                isEnabled = false
                scanLocalNetworkForVacuum(autoOpenPasswordOnFound = false) { found ->
                    text = str.scanBtn
                    isEnabled = true
                    diagInfo.text = lastDiagMessage
                    if (found != null) {
                        ipInput.setText(found)
                    }
                }
            }
        }
        container.addView(scanBtn, btnParams)

        val updateStatusText = TextView(this).apply {
            text = str.versionPrefix + getCurrentVersionName()
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
        }
        container.addView(updateStatusText)

        val updateBtn = Button(this).apply {
            text = str.checkUpdateBtn
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E242E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener {
                checkAndInstallUpdate(updateStatusText, this)
            }
        }
        container.addView(updateBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val closeBtn = Button(this).apply {
            text = str.closeBtn
            setTextColor(Color.parseColor("#B0BEC5"))
            setBackgroundColor(Color.parseColor("#12151B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener { closeSettingsOverlay() }
        }
        container.addView(closeBtn, btnParams)

        scroll.addView(container)
        settingsOverlay = scroll
        rootContainer.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        if (autoFocusToken) {
            tokenInput.requestFocus()
        }
    }

    private fun closeSettingsOverlay() {
        settingsOverlay?.let {
            rootContainer.removeView(it)
        }
        settingsOverlay = null
    }

    private fun getCurrentVersionName(): String {
        return try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.2"
        } catch (_: Exception) {
            "1.0.2"
        }
    }

    private fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = remoteTag.trim().removePrefix("v").removePrefix("V")
            .substringBefore("-").split(".").mapNotNull { it.toIntOrNull() }
        val localParts = currentVersion.trim().removePrefix("v").removePrefix("V")
            .substringBefore("-").split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }

    private fun checkAndInstallUpdate(statusView: TextView, btn: Button) {
        btn.isEnabled = false
        statusView.text = str.checkingGithub

        executor.execute {
            try {
                val conn = (URL(GITHUB_API_RELEASES).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "ZigmaSparkWear")
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    conn.disconnect()
                    mainHandler.post {
                        statusView.text = "GitHub HTTP $code"
                        btn.isEnabled = true
                    }
                    return@execute
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val releasesArray = JSONArray(body)
                var targetRelease: JSONObject? = null
                var apkUrl = ""

                for (r in 0 until releasesArray.length()) {
                    val rel = releasesArray.getJSONObject(r)
                    if (rel.optBoolean("draft", false)) continue
                    val assets = rel.optJSONArray("assets") ?: continue
                    for (i in 0 until assets.length()) {
                        val item = assets.getJSONObject(i)
                        val name = item.optString("name", "")
                        if (name.endsWith(".apk")) {
                            apkUrl = item.optString("browser_download_url", "")
                            targetRelease = rel
                            break
                        }
                    }
                    if (apkUrl.isNotEmpty()) break
                }

                if (targetRelease == null || apkUrl.isEmpty()) {
                    mainHandler.post {
                        statusView.text = str.noApkFound
                        btn.isEnabled = true
                    }
                    return@execute
                }

                val tag = targetRelease.optString("tag_name", "").removePrefix("v").removePrefix("V")
                val currentVer = getCurrentVersionName()

                if (!isNewerVersion(tag, currentVer)) {
                    mainHandler.post {
                        statusView.text = "${str.upToDate} ($currentVer)"
                        btn.isEnabled = true
                    }
                    return@execute
                }

                mainHandler.post {
                    statusView.text = str.downloadingPrefix + tag + "..."
                }

                val dlConn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 10000
                    readTimeout = 15000
                }
                val apkFile = File(cacheDir, "zigma-update.apk")
                dlConn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        input.copyTo(output)
                    }
                }
                dlConn.disconnect()

                mainHandler.post {
                    statusView.text = str.installingPrefix + tag + "..."
                    btn.isEnabled = true
                    installApkFile(apkFile)
                }
            } catch (e: Exception) {
                mainHandler.post {
                    statusView.text = "Error: ${e.message ?: "network"}"
                    btn.isEnabled = true
                }
            }
        }
    }

    private fun installApkFile(apkFile: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                startActivity(permIntent)
                return
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private class RobotWatchView(context: Context) : View(context) {

        var onStartClick: (() -> Unit)? = null
        var onPauseClick: (() -> Unit)? = null
        var onDockClick: (() -> Unit)? = null
        var onStatusPillClick: (() -> Unit)? = null

        private var labelStart: String = "Старт"
        private var labelPause: String = "Пауза"
        private var labelDock: String = "На базу"

        private var battery: Int = -1
        private var linkState: LinkState = LinkState.OFFLINE
        private var statusText: String = "Нет связи"
        private var pressedZone: Int = 0

        fun setLabels(start: String, pause: String, dock: String) {
            this.labelStart = start
            this.labelPause = pause
            this.labelDock = dock
        }

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }

        private val arcTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#182026")
            style = Paint.Style.STROKE
            strokeWidth = 4.6f
            strokeCap = Paint.Cap.ROUND
        }

        private val batteryArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4.6f
            strokeCap = Paint.Cap.ROUND
        }

        private val bottomArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4.2f
            strokeCap = Paint.Cap.ROUND
        }

        private val domeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val domeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }

        private val subBtnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val subBtnStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }

        private val lidarFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0A1214")
            style = Paint.Style.FILL
        }

        private val lidarStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }

        private val sweeperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val batteryTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val startTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#051A14")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val subBtnTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0C1214")
            style = Paint.Style.FILL
        }

        private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
        }

        private val pillDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.LEFT
            typeface = Typeface.DEFAULT_BOLD
        }

        private val startDomePath = Path()
        private val pauseBtnPath = Path()
        private val dockBtnPath = Path()
        private val playTrianglePath = Path()
        private val houseIconPath = Path()
        private val boltIconPath = Path()

        fun updateState(battery: Int, state: LinkState, statusLabel: String) {
            this.battery = battery
            this.linkState = state
            this.statusText = statusLabel
            invalidate()
        }

        private fun getAccentColor(): Int {
            return when (linkState) {
                LinkState.ONLINE -> Color.parseColor("#1DE9B6")
                LinkState.SLEEP -> Color.parseColor("#FFC107")
                LinkState.OFFLINE -> Color.parseColor("#FF5252")
            }
        }

        private fun buildShapes() {
            startDomePath.reset()
            startDomePath.moveTo(46f, 114f)
            startDomePath.quadTo(37f, 114f, 38f, 104f)
            startDomePath.cubicTo(42f, 70f, 80f, 56f, 120f, 56f)
            startDomePath.cubicTo(160f, 56f, 198f, 70f, 202f, 104f)
            startDomePath.quadTo(203f, 114f, 194f, 114f)
            startDomePath.lineTo(46f, 114f)
            startDomePath.close()

            pauseBtnPath.reset()
            pauseBtnPath.moveTo(42f, 120f)
            pauseBtnPath.lineTo(116.5f, 120f)
            pauseBtnPath.lineTo(116.5f, 174f)
            pauseBtnPath.lineTo(84f, 174f)
            pauseBtnPath.cubicTo(55f, 174f, 40f, 155f, 39f, 126f)
            pauseBtnPath.quadTo(39f, 120f, 42f, 120f)
            pauseBtnPath.close()

            dockBtnPath.reset()
            dockBtnPath.moveTo(123.5f, 120f)
            dockBtnPath.lineTo(198f, 120f)
            dockBtnPath.quadTo(201f, 120f, 201f, 126f)
            dockBtnPath.cubicTo(200f, 155f, 185f, 174f, 156f, 174f)
            dockBtnPath.lineTo(123.5f, 174f)
            dockBtnPath.lineTo(123.5f, 120f)
            dockBtnPath.close()

            playTrianglePath.reset()
            playTrianglePath.moveTo(116f, 67f)
            playTrianglePath.lineTo(116f, 80f)
            playTrianglePath.lineTo(127f, 73.5f)
            playTrianglePath.close()

            houseIconPath.reset()
            houseIconPath.moveTo(154f, 141f)
            houseIconPath.lineTo(160f, 135.5f)
            houseIconPath.lineTo(166f, 141f)
            houseIconPath.lineTo(166f, 147.5f)
            houseIconPath.lineTo(154f, 147.5f)
            houseIconPath.close()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            val minDim = minOf(width, height).toFloat()
            val scale = minDim / 240f
            val dx = (width - 240f * scale) / 2f
            val dy = (height - 240f * scale) / 2f

            canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)

            buildShapes()

            val accentColor = getAccentColor()

            val outerArcRect = RectF(3.3f, 3.3f, 236.7f, 236.7f)
            canvas.drawArc(outerArcRect, 222f, 96f, false, arcTrackPaint)

            val pct = if (battery in 0..100) battery else 100
            val isLow = battery in 0..25
            val isMed = battery in 26..50

            val batMainColor = when {
                isLow -> Color.parseColor("#FF1744")
                isMed -> Color.parseColor("#FFD600")
                else -> Color.parseColor("#00E676")
            }

            val batGradientColors = when {
                isLow -> intArrayOf(
                    Color.parseColor("#FF1744"),
                    Color.parseColor("#FF5252"),
                    Color.parseColor("#D50000"),
                    Color.parseColor("#FF1744")
                )
                isMed -> intArrayOf(
                    Color.parseColor("#FFD600"),
                    Color.parseColor("#FFEA00"),
                    Color.parseColor("#FFC400"),
                    Color.parseColor("#FFD600")
                )
                else -> intArrayOf(
                    Color.parseColor("#00E676"),
                    Color.parseColor("#1DE9B6"),
                    Color.parseColor("#29B6F6"),
                    Color.parseColor("#00E676")
                )
            }

            batteryArcPaint.shader = SweepGradient(
                120f,
                120f,
                batGradientColors,
                floatArrayOf(0.55f, 0.72f, 0.88f, 1.0f)
            )
            canvas.drawArc(outerArcRect, 222f, 96f * (pct / 100f), false, batteryArcPaint)
            batteryArcPaint.shader = null

            val batStr = if (battery in 0..100) "$battery %" else "-- %"
            batteryTextPaint.textSize = 12.5f
            val textWidth = batteryTextPaint.measureText(batStr)
            val totalRowWidth = 10f + textWidth
            val startX = 120f - totalRowWidth / 2f

            boltIconPath.reset()
            boltIconPath.moveTo(startX + 4.5f, 20f)
            boltIconPath.lineTo(startX + 0.5f, 25.5f)
            boltIconPath.lineTo(startX + 3.8f, 25.5f)
            boltIconPath.lineTo(startX + 2.5f, 30.5f)
            boltIconPath.lineTo(startX + 7.2f, 24.5f)
            boltIconPath.lineTo(startX + 3.8f, 24.5f)
            boltIconPath.close()
            iconFillPaint.color = batMainColor
            canvas.drawPath(boltIconPath, iconFillPaint)

            canvas.drawText(batStr, startX + 10f + textWidth / 2f, 29.5f, batteryTextPaint)

            val lidarRect = RectF(100f, 38.5f, 140f, 46.5f)
            canvas.drawRoundRect(lidarRect, 4f, 4f, lidarFillPaint)
            lidarStrokePaint.color = if (isLow || isMed) batMainColor else accentColor
            canvas.drawRoundRect(lidarRect, 4f, 4f, lidarStrokePaint)

            sweeperPaint.color = accentColor
            canvas.drawLine(21f, 111f, 31f, 117.5f, sweeperPaint)
            canvas.drawLine(31f, 117.5f, 21f, 124f, sweeperPaint)

            canvas.drawLine(219f, 111f, 209f, 117.5f, sweeperPaint)
            canvas.drawLine(209f, 117.5f, 219f, 124f, sweeperPaint)

            val topC = if (pressedZone == 1) Color.parseColor("#26A69A") else Color.parseColor("#5EF2CC")
            val botC = if (pressedZone == 1) Color.parseColor("#00897B") else Color.parseColor("#18B892")
            domeFillPaint.shader = LinearGradient(
                120f, 56f, 120f, 114f,
                topC, botC, Shader.TileMode.CLAMP
            )
            canvas.drawPath(startDomePath, domeFillPaint)
            domeFillPaint.shader = null

            domeStrokePaint.color = Color.parseColor("#A7FFEB")
            canvas.drawPath(startDomePath, domeStrokePaint)

            iconFillPaint.color = Color.parseColor("#051A14")
            canvas.drawPath(playTrianglePath, iconFillPaint)
            startTextPaint.textSize = 15.5f
            canvas.drawText(labelStart, 120f, 99f, startTextPaint)

            subBtnStrokePaint.color = accentColor

            subBtnFillPaint.color = if (pressedZone == 2) Color.parseColor("#1B262C") else Color.parseColor("#0E1518")
            canvas.drawPath(pauseBtnPath, subBtnFillPaint)
            canvas.drawPath(pauseBtnPath, subBtnStrokePaint)

            subBtnFillPaint.color = if (pressedZone == 3) Color.parseColor("#1B262C") else Color.parseColor("#0E1518")
            canvas.drawPath(dockBtnPath, subBtnFillPaint)
            canvas.drawPath(dockBtnPath, subBtnStrokePaint)

            iconFillPaint.color = Color.parseColor("#FFD54F")
            canvas.drawRoundRect(RectF(75.5f, 136f, 78.5f, 147.5f), 1f, 1f, iconFillPaint)
            canvas.drawRoundRect(RectF(81.5f, 136f, 84.5f, 147.5f), 1f, 1f, iconFillPaint)

            iconStrokePaint.color = accentColor
            canvas.drawPath(houseIconPath, iconStrokePaint)

            subBtnTextPaint.textSize = 11.5f
            canvas.drawText(labelPause, 80f, 162f, subBtnTextPaint)
            canvas.drawText(labelDock, 160f, 162f, subBtnTextPaint)

            val pillRect = RectF(82f, 188f, 158f, 207f)
            pillFillPaint.color = if (pressedZone == 4) Color.parseColor("#1B262C") else Color.parseColor("#0C1214")
            pillStrokePaint.color = accentColor
            canvas.drawRoundRect(pillRect, 9.5f, 9.5f, pillFillPaint)
            canvas.drawRoundRect(pillRect, 9.5f, 9.5f, pillStrokePaint)

            pillDotPaint.color = accentColor
            canvas.drawCircle(96f, 197.5f, 3.2f, pillDotPaint)

            pillTextPaint.textSize = 10.5f
            canvas.drawText(statusText, 105f, 201f, pillTextPaint)

            bottomArcPaint.color = accentColor
            canvas.drawArc(outerArcRect, 50f, 80f, false, bottomArcPaint)

            canvas.restore()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val minDim = minOf(width, height).toFloat()
            val scale = minDim / 240f
            val dx = (width - 240f * scale) / 2f
            val dy = (height - 240f * scale) / 2f

            val vx = (event.x - dx) / scale
            val vy = (event.y - dy) / scale

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    pressedZone = detectZone(vx, vy)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val zone = detectZone(vx, vy)
                    if (zone != 0 && zone == pressedZone) {
                        when (zone) {
                            1 -> onStartClick?.invoke()
                            2 -> onPauseClick?.invoke()
                            3 -> onDockClick?.invoke()
                            4 -> onStatusPillClick?.invoke()
                        }
                    }
                    pressedZone = 0
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressedZone = 0
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun detectZone(x: Float, y: Float): Int {
            if (x in 65f..175f && y in 182f..235f) return 4
            if (x in 34f..206f && y in 50f..115f) return 1
            if (x in 34f..117f && y in 119f..178f) return 2
            if (x in 123f..206f && y in 119f..178f) return 3
            return 0
        }
    }
}
