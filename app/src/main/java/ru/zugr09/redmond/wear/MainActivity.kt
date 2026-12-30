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
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {

    companion object {
        private const val PREFS_NAME = "zigma_wear_prefs"
        private const val KEY_HOST = "saved_host"
        private const val KEY_TOKEN = "saved_token"
        private const val DEFAULT_PORT = 8765
        private const val GITHUB_API_LATEST = "https://api.github.com/repos/zugr09/zigma-spark-wear/releases/latest"
    }

    enum class LinkState {
        ONLINE,
        SLEEP,
        OFFLINE
    }

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var rootContainer: FrameLayout
    private lateinit var watchCanvasView: RobotWatchView
    private lateinit var diagCard: LinearLayout
    private lateinit var diagTextView: TextView
    private var settingsOverlay: ScrollView? = null

    private var savedHost: String = ""
    private var savedToken: String = ""
    private var sessionCookie: String = ""

    private var batteryPercent: Int = -1
    private var linkState: LinkState = LinkState.OFFLINE
    private var robotStatusText: String = "Поиск..."
    private var isPollingActive: Boolean = false
    private var isScanningNetwork: Boolean = false
    private var diagDismissedForError: String = ""
    private var lastServerError: String = ""

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isPollingActive) return
            fetchRobotStatus()
            mainHandler.postDelayed(this, 2000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            val msg = throwable.message ?: throwable.javaClass.simpleName
            mainHandler.post {
                showDiagnostics("Сбой приложения: " + msg)
            }
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        savedHost = prefs.getString(KEY_HOST, "")?.trim().orEmpty()
        savedToken = prefs.getString(KEY_TOKEN, "")?.trim().orEmpty()

        buildMainUi()

        if (savedHost.isEmpty()) {
            scanLocalNetworkForVacuum(autoOpenPasswordOnFound = true)
        }
    }

    override fun onResume() {
        super.onResume()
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
            onStartClick = { sendRobotCommand("clean") }
            onPauseClick = { sendRobotCommand("pause") }
            onDockClick = { sendRobotCommand("home") }
            onStatusPillClick = { openSettingsOverlay(autoFocusToken = false) }
        }
        rootContainer.addView(
            watchCanvasView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        diagCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E61A1D24"))
            setPadding(dp(16), dp(12), dp(16), dp(12))
            gravity = Gravity.CENTER
            visibility = View.GONE
            isClickable = true
            setOnClickListener {
                diagDismissedForError = lastServerError
                visibility = View.GONE
            }
        }

        diagTextView = TextView(this).apply {
            setTextColor(Color.parseColor("#FFD54F"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
        }
        diagCard.addView(diagTextView)

        val diagCloseHint = TextView(this).apply {
            text = "Нажмите, чтобы скрыть"
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        diagCard.addView(diagCloseHint)

        val diagParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            leftMargin = dp(24)
            rightMargin = dp(24)
        }
        rootContainer.addView(diagCard, diagParams)

        setContentView(rootContainer)
        refreshWatchFace()
    }

    private fun showDiagnostics(message: String) {
        lastServerError = message
        if (message.isEmpty()) {
            diagCard.visibility = View.GONE
            return
        }
        if (message == diagDismissedForError) return
        diagTextView.text = message
        diagCard.visibility = View.VISIBLE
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
        watchCanvasView.updateState(
            battery = batteryPercent,
            state = linkState,
            statusLabel = when (linkState) {
                LinkState.ONLINE -> "В сети"
                LinkState.SLEEP -> "Сон"
                LinkState.OFFLINE -> "Нет связи"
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
            "{\"password\":\"$savedToken\"}",
            "{\"key\":\"$savedToken\"}",
            "{\"token\":\"$savedToken\"}"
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
                    val errBody = try {
                        conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(90).orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    conn.disconnect()
                    mainHandler.post {
                        linkState = LinkState.OFFLINE
                        refreshWatchFace()
                        val hint = if (code == 401 || code == 403) {
                            "Ошибка доступа (HTTP $code). Нажмите на нижнюю плашку и проверьте ключ."
                        } else {
                            "Ответ сервера: HTTP $code $errBody"
                        }
                        showDiagnostics(hint)
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    linkState = LinkState.OFFLINE
                    refreshWatchFace()
                    val reason = e.message ?: e.javaClass.simpleName
                    showDiagnostics("Нет ответа от $savedHost: $reason")
                }
            }
        }
    }

    private fun parseStatusJson(raw: String) {
        try {
            val root = JSONObject(raw)
            val extractedBattery = findBatteryRecursive(root)
            val workingStatus = findStringRecursive(root, listOf("working_status", "state", "status_text", "robot_state"))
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
                robotStatusText = workingStatus.ifEmpty { "В сети" }
                diagDismissedForError = ""
                showDiagnostics("")
                refreshWatchFace()
            }
        } catch (e: Exception) {
            mainHandler.post {
                linkState = LinkState.ONLINE
                refreshWatchFace()
                showDiagnostics("Ошибка чтения JSON: " + (e.message ?: "format"))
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
        if (savedHost.isEmpty()) {
            openSettingsOverlay(autoFocusToken = false)
            return
        }
        val baseUrl = buildBaseUrl(savedHost)
        val payload = if (action == "clean") {
            "{\"action\":\"clean\",\"fan_power\":2}"
        } else {
            "{\"action\":\"$action\"}"
        }

        val actionName = when (action) {
            "clean" -> "Старт уборки"
            "pause" -> "Пауза"
            else -> "Возврат на базу"
        }
        showDiagnostics("Отправка: $actionName...")

        executor.execute {
            try {
                var conn = (URL("$baseUrl/api/commands").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 3500
                    readTimeout = 3500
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
                        connectTimeout = 3500
                        readTimeout = 3500
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        applyAuthHeaders(this)
                    }
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    code = conn.responseCode
                }

                if (code in 200..299) {
                    conn.disconnect()
                    mainHandler.post {
                        diagDismissedForError = ""
                        showDiagnostics("")
                        linkState = LinkState.ONLINE
                        refreshWatchFace()
                    }
                    fetchRobotStatus()
                } else {
                    val errText = try {
                        conn.errorStream?.bufferedReader()?.use { it.readText() }?.take(80).orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    conn.disconnect()
                    mainHandler.post {
                        showDiagnostics("Команда отклонена (HTTP $code): $errText")
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    showDiagnostics("Ошибка отправки: " + (e.message ?: "network"))
                }
            }
        }
    }

    private fun scanLocalNetworkForVacuum(autoOpenPasswordOnFound: Boolean, onDone: ((String?) -> Unit)? = null) {
        if (isScanningNetwork) return
        isScanningNetwork = true
        showDiagnostics("Поиск пылесоса в Wi-Fi (порт $DEFAULT_PORT)...")

        executor.execute {
            val subnet = detectLocalSubnet()
            var foundIp: String? = null

            val scanPool = Executors.newFixedThreadPool(24)
            val lock = Any()

            for (i in 1..254) {
                val candidateIp = "$subnet.$i"
                scanPool.execute {
                    synchronized(lock) {
                        if (foundIp != null) return@execute
                    }
                    if (isPortOpen(candidateIp, DEFAULT_PORT, 220)) {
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
                scanPool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: Exception) {
            }

            mainHandler.post {
                isScanningNetwork = false
                val ip = foundIp
                if (ip != null) {
                    savedHost = ip
                    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_HOST, savedHost)
                        .apply()
                    showDiagnostics("")
                    onDone?.invoke(ip)
                    if (autoOpenPasswordOnFound && savedToken.isEmpty()) {
                        openSettingsOverlay(autoFocusToken = true)
                    } else {
                        startPolling()
                    }
                } else {
                    onDone?.invoke(null)
                    showDiagnostics("Пылесос в Wi-Fi не найден. Нажмите на нижнюю плашку для ввода IP.")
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
            text = "Настройки пылесоса"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        container.addView(title)

        val ipLabel = TextView(this).apply {
            text = "IP-адрес или домен"
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(10), 0, dp(4))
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
            text = "Ключ доступа (пароль)"
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(10), 0, dp(4))
        }
        container.addView(tokenLabel)

        val tokenInput = EditText(this).apply {
            setText(savedToken)
            hint = "Введите пароль панели"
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
            text = "Сохранить и подключить"
            setTextColor(Color.BLACK)
            setBackgroundColor(Color.parseColor("#00E676"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setOnClickListener {
                savedHost = ipInput.text.toString().trim()
                savedToken = tokenInput.text.toString().trim()
                sessionCookie = ""
                diagDismissedForError = ""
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
            text = "Поиск по Wi-Fi (8765)"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E242E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener {
                text = "Сканирование..."
                isEnabled = false
                scanLocalNetworkForVacuum(autoOpenPasswordOnFound = false) { found ->
                    text = "Поиск по Wi-Fi (8765)"
                    isEnabled = true
                    if (found != null) {
                        ipInput.setText(found)
                    }
                }
            }
        }
        container.addView(scanBtn, btnParams)

        val updateStatusText = TextView(this).apply {
            text = "Версия: " + getCurrentVersionName()
            setTextColor(Color.parseColor("#90A4AE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(4))
        }
        container.addView(updateStatusText)

        val updateBtn = Button(this).apply {
            text = "Проверить обновление"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E242E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener {
                checkAndInstallUpdate(updateStatusText, this)
            }
        }
        container.addView(updateBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val closeBtn = Button(this).apply {
            text = "Закрыть"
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
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.3"
        } catch (_: Exception) {
            "1.0.3"
        }
    }

    private fun checkAndInstallUpdate(statusView: TextView, btn: Button) {
        btn.isEnabled = false
        statusView.text = "Проверка GitHub..."

        executor.execute {
            try {
                val conn = (URL(GITHUB_API_LATEST).openConnection() as HttpURLConnection).apply {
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
                        statusView.text = "Нет опубликованных релизов (HTTP $code)"
                        btn.isEnabled = true
                    }
                    return@execute
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").removePrefix("v")
                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val item = assets.getJSONObject(i)
                        val name = item.optString("name", "")
                        if (name.endsWith(".apk")) {
                            apkUrl = item.optString("browser_download_url", "")
                            break
                        }
                    }
                }

                if (apkUrl.isEmpty()) {
                    mainHandler.post {
                        statusView.text = "APK в релизе не найден"
                        btn.isEnabled = true
                    }
                    return@execute
                }

                val current = getCurrentVersionName().removePrefix("v")
                if (tag == current) {
                    mainHandler.post {
                        statusView.text = "У вас актуальная версия ($current)"
                        btn.isEnabled = true
                    }
                    return@execute
                }

                mainHandler.post {
                    statusView.text = "Скачивание v$tag..."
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
                    statusView.text = "Запуск установки v$tag..."
                    btn.isEnabled = true
                    installApkFile(apkFile)
                }
            } catch (e: Exception) {
                mainHandler.post {
                    statusView.text = "Ошибка: " + (e.message ?: "network")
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
        } catch (e: Exception) {
            showDiagnostics("Ошибка установки: " + (e.message ?: "install"))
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

        private var battery: Int = -1
        private var linkState: LinkState = LinkState.OFFLINE
        private var statusText: String = "Нет связи"
        private var pressedZone: Int = 0

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }

        private val arcTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1A2220")
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
        }

        private val batteryArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeCap = Paint.Cap.ROUND
        }

        private val bottomArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5.5f
            strokeCap = Paint.Cap.ROUND
        }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 8f
        }

        private val domeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val domeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
        }

        private val lowerBtnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#11151B")
            style = Paint.Style.FILL
        }

        private val lowerBtnStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
        }

        private val lidarFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0B0E13")
            style = Paint.Style.FILL
        }

        private val lidarStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
        }

        private val sweeperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00E676")
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
        }

        private val startTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#04130D")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val subBtnTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val lidarTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#11141A")
            style = Paint.Style.FILL
        }

        private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }

        private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val startPath = Path()
        private val pausePath = Path()
        private val dockPath = Path()
        private val outlinePath = Path()

        fun updateState(battery: Int, state: LinkState, statusLabel: String) {
            this.battery = battery
            this.linkState = state
            this.statusText = statusLabel
            invalidate()
        }

        private fun getBatteryColor(): Int {
            return when {
                battery < 0 -> Color.parseColor("#00E676")
                battery > 30 -> Color.parseColor("#00E676")
                battery >= 15 -> Color.parseColor("#FFC107")
                else -> Color.parseColor("#FF3B30")
            }
        }

        private fun getStatusColor(): Int {
            return when (linkState) {
                LinkState.ONLINE -> Color.parseColor("#00E676")
                LinkState.SLEEP -> Color.parseColor("#FFC107")
                LinkState.OFFLINE -> Color.parseColor("#FF3B30")
            }
        }

        private fun buildPaths() {
            startPath.reset()
            startPath.moveTo(46f, 114f)
            startPath.cubicTo(46f, 67f, 80f, 38f, 120f, 38f)
            startPath.cubicTo(160f, 38f, 194f, 67f, 194f, 114f)
            startPath.lineTo(46f, 114f)
            startPath.close()

            pausePath.reset()
            pausePath.moveTo(46f, 120f)
            pausePath.lineTo(117f, 120f)
            pausePath.lineTo(117f, 186f)
            pausePath.cubicTo(79f, 184f, 48f, 157f, 46f, 120f)
            pausePath.close()

            dockPath.reset()
            dockPath.moveTo(123f, 120f)
            dockPath.lineTo(194f, 120f)
            dockPath.cubicTo(192f, 157f, 161f, 184f, 123f, 186f)
            dockPath.lineTo(123f, 120f)
            dockPath.close()

            outlinePath.reset()
            outlinePath.addCircle(120f, 112f, 75f, Path.Direction.CW)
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

            buildPaths()

            val batColor = getBatteryColor()
            val statColor = getStatusColor()

            if (linkState != LinkState.ONLINE) {
                glowPaint.color = Color.argb(65, Color.red(statColor), Color.green(statColor), Color.blue(statColor))
                canvas.drawPath(outlinePath, glowPaint)
            }

            val topArcRect = RectF(18f, 18f, 222f, 222f)
            canvas.drawArc(topArcRect, 215f, 110f, false, arcTrackPaint)
            val pct = if (battery in 0..100) battery else 100
            batteryArcPaint.color = batColor
            canvas.drawArc(topArcRect, 215f, 110f * (pct / 100f), false, batteryArcPaint)

            canvas.drawLine(45f, 117f, 26f, 107f, sweeperPaint)
            canvas.drawLine(45f, 117f, 24f, 118f, sweeperPaint)
            canvas.drawLine(45f, 117f, 28f, 129f, sweeperPaint)

            canvas.drawLine(195f, 117f, 214f, 107f, sweeperPaint)
            canvas.drawLine(195f, 117f, 216f, 118f, sweeperPaint)
            canvas.drawLine(195f, 117f, 212f, 129f, sweeperPaint)

            domeFillPaint.color = if (pressedZone == 1) Color.parseColor("#00BFA5") else Color.parseColor("#00E676")
            domeStrokePaint.color = statColor
            canvas.drawPath(startPath, domeFillPaint)
            if (linkState != LinkState.ONLINE) {
                canvas.drawPath(startPath, domeStrokePaint)
            }

            val lidarRect = RectF(93f, 47f, 147f, 67f)
            canvas.drawRoundRect(lidarRect, 10f, 10f, lidarFillPaint)
            lidarStrokePaint.color = batColor
            canvas.drawRoundRect(lidarRect, 10f, 10f, lidarStrokePaint)

            lidarTextPaint.color = batColor
            lidarTextPaint.textSize = 11f
            val batLabel = if (battery in 0..100) "$battery%" else "--%"
            canvas.drawText(batLabel, 120f, 61f, lidarTextPaint)

            startTextPaint.textSize = 19f
            canvas.drawText("Старт", 120f, 98f, startTextPaint)

            lowerBtnStrokePaint.color = if (linkState == LinkState.ONLINE) Color.parseColor("#2A323D") else statColor

            lowerBtnFillPaint.color = if (pressedZone == 2) Color.parseColor("#222A36") else Color.parseColor("#11151B")
            canvas.drawPath(pausePath, lowerBtnFillPaint)
            canvas.drawPath(pausePath, lowerBtnStrokePaint)

            lowerBtnFillPaint.color = if (pressedZone == 3) Color.parseColor("#222A36") else Color.parseColor("#11151B")
            canvas.drawPath(dockPath, lowerBtnFillPaint)
            canvas.drawPath(dockPath, lowerBtnStrokePaint)

            subBtnTextPaint.textSize = 12.5f
            canvas.drawText("Пауза", 85f, 152f, subBtnTextPaint)
            canvas.drawText("На базу", 155f, 152f, subBtnTextPaint)

            val pillRect = RectF(74f, 195f, 166f, 215f)
            pillFillPaint.color = if (pressedZone == 4) Color.parseColor("#232934") else Color.parseColor("#11141A")
            pillStrokePaint.color = statColor
            canvas.drawRoundRect(pillRect, 10f, 10f, pillFillPaint)
            canvas.drawRoundRect(pillRect, 10f, 10f, pillStrokePaint)

            pillTextPaint.color = statColor
            pillTextPaint.textSize = 10.5f
            canvas.drawText("● $statusText", 120f, 208.5f, pillTextPaint)

            bottomArcPaint.color = statColor
            canvas.drawArc(topArcRect, 52f, 76f, false, bottomArcPaint)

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
            if (x in 56f..184f && y in 188f..234f) return 4
            if (x in 42f..198f && y in 34f..116f) return 1
            if (x in 42f..119f && y in 118f..188f) return 2
            if (x in 121f..198f && y in 118f..188f) return 3
            return 0
        }
    }
}
