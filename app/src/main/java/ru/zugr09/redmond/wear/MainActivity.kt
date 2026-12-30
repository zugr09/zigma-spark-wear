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
import java.net.URL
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

    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var rootContainer: FrameLayout
    private lateinit var watchCanvasView: RobotWatchView
    private var settingsOverlay: ScrollView? = null
    private var settingsDiagText: TextView? = null

    private var savedHost: String = ""
    private var savedToken: String = ""
    private var savedDockAction: String = ""
    private var sessionCookie: String = ""

    private var batteryPercent: Int = -1
    private var linkState: LinkState = LinkState.OFFLINE
    private var isPollingActive: Boolean = false
    private var isScanningNetwork: Boolean = false
    private var lastCommandTimeMs: Long = 0L
    private var lastDiagnosticInfo: String = "Ожидание подключения"

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isPollingActive) return
            fetchRobotStatus()
            mainHandler.postDelayed(this, 2200L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            lastDiagnosticInfo = "Сбой: " + (throwable.message ?: throwable.javaClass.simpleName)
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
            onStartClick = { handleCommandTap("clean") }
            onPauseClick = { handleCommandTap("pause") }
            onDockClick = { handleCommandTap("dock") }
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

    private fun updateDiagnosticLog(msg: String) {
        lastDiagnosticInfo = msg
        mainHandler.post {
            settingsDiagText?.text = msg
        }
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
                    conn.disconnect()
                    mainHandler.post {
                        linkState = LinkState.OFFLINE
                        refreshWatchFace()
                    }
                    updateDiagnosticLog("Статус HTTP $code ($savedHost)")
                }
            } catch (e: Exception) {
                mainHandler.post {
                    linkState = LinkState.OFFLINE
                    refreshWatchFace()
                }
                updateDiagnosticLog("Нет ответа от $savedHost")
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
                refreshWatchFace()
            }
            updateDiagnosticLog("Подключено: ${workingStatus.ifEmpty { "OK" }} (${if (extractedBattery >= 0) "$extractedBattery%" else "--"})")
        } catch (_: Exception) {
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

    private fun handleCommandTap(actionType: String) {
        val now = System.currentTimeMillis()
        if (now - lastCommandTimeMs < 450L) return
        lastCommandTimeMs = now

        if (savedHost.isEmpty()) {
            openSettingsOverlay(autoFocusToken = false)
            return
        }

        if (actionType == "dock") {
            sendDockCommandWithAutoDetect()
        } else {
            sendSingleCommand(actionType)
        }
    }

    private fun sendSingleCommand(action: String) {
        val baseUrl = buildBaseUrl(savedHost)
        val payload = if (action == "clean") {
            "{\"action\":\"clean\",\"fan_power\":2}"
        } else {
            "{\"action\":\"$action\"}"
        }

        executor.execute {
            val code = postCommandRequest(baseUrl, payload)
            if (code in 200..299) {
                mainHandler.post {
                    linkState = LinkState.ONLINE
                    refreshWatchFace()
                }
                updateDiagnosticLog("Команда $action выполнена (HTTP $code)")
                mainHandler.postDelayed({ fetchRobotStatus() }, 700L)
            } else {
                updateDiagnosticLog("Ошибка команды $action: HTTP $code")
            }
        }
    }

    private fun sendDockCommandWithAutoDetect() {
        val baseUrl = buildBaseUrl(savedHost)
        val candidates = mutableListOf<String>()
        if (savedDockAction.isNotEmpty()) {
            candidates.add(savedDockAction)
        }
        for (item in listOf("dock", "charge", "return", "go_home", "recharge", "home")) {
            if (!candidates.contains(item)) {
                candidates.add(item)
            }
        }

        executor.execute {
            for (candidate in candidates) {
                val payload = "{\"action\":\"$candidate\"}"
                val code = postCommandRequest(baseUrl, payload)
                if (code in 200..299) {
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
                    updateDiagnosticLog("Возврат на базу ($candidate): HTTP $code")
                    mainHandler.postDelayed({ fetchRobotStatus() }, 700L)
                    return@execute
                }
            }
            updateDiagnosticLog("Команда на базу отклонена сервером (HTTP 400)")
        }
    }

    private fun postCommandRequest(baseUrl: String, payload: String): Int {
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
            conn.disconnect()

            if (code == 401 || code == 403) {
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
                conn.disconnect()
            }
            code
        } catch (_: Exception) {
            -1
        }
    }

    private fun isZigmaVacuumHost(ip: String): Boolean {
        return try {
            val url = URL("http://$ip:$DEFAULT_PORT/api/status")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 350
                readTimeout = 350
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-Zigma-Request", "1")
                if (savedToken.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $savedToken")
                }
            }
            val code = conn.responseCode
            val contentType = conn.getHeaderField("Content-Type").orEmpty().lowercase()
            val bodySample = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.use { it.readText() }?.take(250).orEmpty().lowercase()
            } catch (_: Exception) {
                ""
            }
            conn.disconnect()

            val looksLikeJson = contentType.contains("application/json") ||
                bodySample.contains("working_status") ||
                bodySample.contains("zigma") ||
                bodySample.contains("unauthorized") ||
                bodySample.contains("token") ||
                bodySample.contains("detail")

            (code == 200 || code == 401 || code == 403) && looksLikeJson
        } catch (_: Exception) {
            false
        }
    }

    private fun scanLocalNetworkForVacuum(autoOpenPasswordOnFound: Boolean, onDone: ((String?) -> Unit)? = null) {
        if (isScanningNetwork) return
        isScanningNetwork = true
        updateDiagnosticLog("Умный поиск пылесоса в сети...")

        executor.execute {
            val subnet = detectLocalSubnet()
            var foundIp: String? = null

            val scanPool = Executors.newFixedThreadPool(24)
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
                    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_HOST, savedHost)
                        .apply()
                    updateDiagnosticLog("Найден пылесос: $ip")
                    onDone?.invoke(ip)
                    if (autoOpenPasswordOnFound && savedToken.isEmpty()) {
                        openSettingsOverlay(autoFocusToken = true)
                    } else {
                        startPolling()
                    }
                } else {
                    updateDiagnosticLog("Пылесос в сети не найден")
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

    private fun openSettingsOverlay(autoFocusToken: Boolean) {
        closeSettingsOverlay()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(22), dp(26), dp(36))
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

        val diagView = TextView(this).apply {
            text = lastDiagnosticInfo
            setTextColor(Color.parseColor("#80CBC4"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
        }
        settingsDiagText = diagView
        container.addView(diagView)

        val ipLabel = TextView(this).apply {
            text = "IP-адрес или домен"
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

        val btnParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }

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
        container.addView(saveBtn, btnParams)

        val scanBtn = Button(this).apply {
            text = "Найти пылесос по Wi-Fi"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E242E"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setOnClickListener {
                text = "Поиск пылесоса..."
                isEnabled = false
                scanLocalNetworkForVacuum(autoOpenPasswordOnFound = false) { found ->
                    text = "Найти пылесос по Wi-Fi"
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
        settingsDiagText = null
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
                        statusView.text = "Ошибка GitHub (HTTP $code)"
                        btn.isEnabled = true
                    }
                    return@execute
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val releasesArray = org.json.JSONArray(body)
                var latestTag = ""
                var apkUrl = ""

                for (r in 0 until releasesArray.length()) {
                    val rel = releasesArray.getJSONObject(r)
                    if (rel.optBoolean("draft", false)) continue
                    val assets = rel.optJSONArray("assets") ?: continue
                    for (a in 0 until assets.length()) {
                        val item = assets.getJSONObject(a)
                        val name = item.optString("name", "")
                        if (name.endsWith(".apk")) {
                            latestTag = rel.optString("tag_name", "").removePrefix("v")
                            apkUrl = item.optString("browser_download_url", "")
                            break
                        }
                    }
                    if (apkUrl.isNotEmpty()) break
                }

                if (apkUrl.isEmpty()) {
                    mainHandler.post {
                        statusView.text = "APK в релизах не найден"
                        btn.isEnabled = true
                    }
                    return@execute
                }

                val current = getCurrentVersionName().removePrefix("v")
                if (latestTag == current) {
                    mainHandler.post {
                        statusView.text = "У вас актуальная версия ($current)"
                        btn.isEnabled = true
                    }
                    return@execute
                }

                mainHandler.post {
                    statusView.text = "Скачивание v$latestTag..."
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
                    statusView.text = "Установка v$latestTag..."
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
            updateDiagnosticLog("Ошибка установки: " + (e.message ?: "install"))
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    /**
     * Точная 1-в-1 отрисовка эталонного шаблона 240x240 из index.html на нативном Canvas
     */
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
            strokeWidth = 7f
        }

        private val domeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val domeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

        private val lowerBtnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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

        private fun buildExactReferencePaths() {
            // Точные координаты SVG из эталонного шаблона index.html (viewBox="0 0 240 240")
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

            buildExactReferencePaths()

            val batColor = getBatteryColor()
            val statColor = getStatusColor()

            // Внешнее свечение контура при Сне / Офлайне
            if (linkState != LinkState.ONLINE) {
                glowPaint.color = Color.argb(65, Color.red(statColor), Color.green(statColor), Color.blue(statColor))
                canvas.drawPath(outlinePath, glowPaint)
            }

            // Верхняя дуга заряда батареи (от 215° до 325°, размах 110°)
            val topArcRect = RectF(18f, 18f, 222f, 222f)
            canvas.drawArc(topArcRect, 215f, 110f, false, arcTrackPaint)
            val pct = if (battery in 0..100) battery else 100
            batteryArcPaint.color = batColor
            canvas.drawArc(topArcRect, 215f, 110f * (pct / 100f), false, batteryArcPaint)

            // Боковые зелёные щёточки
            canvas.drawLine(45f, 117f, 26f, 107f, sweeperPaint)
            canvas.drawLine(45f, 117f, 24f, 118f, sweeperPaint)
            canvas.drawLine(45f, 117f, 28f, 129f, sweeperPaint)

            canvas.drawLine(195f, 117f, 214f, 107f, sweeperPaint)
            canvas.drawLine(195f, 117f, 216f, 118f, sweeperPaint)
            canvas.drawLine(195f, 117f, 212f, 129f, sweeperPaint)

            // Верхняя купольная кнопка «Старт»
            domeFillPaint.color = if (pressedZone == 1) Color.parseColor("#00BFA5") else Color.parseColor("#00E676")
            domeStrokePaint.color = statColor
            canvas.drawPath(startPath, domeFillPaint)
            if (linkState != LinkState.ONLINE) {
                canvas.drawPath(startPath, domeStrokePaint)
            }

            // Башенка лидара с процентом заряда внутри купола (как в эталоне)
            val lidarRect = RectF(93f, 47f, 147f, 67f)
            canvas.drawRoundRect(lidarRect, 10f, 10f, lidarFillPaint)
            lidarStrokePaint.color = batColor
            canvas.drawRoundRect(lidarRect, 10f, 10f, lidarStrokePaint)

            lidarTextPaint.color = batColor
            lidarTextPaint.textSize = 11f
            val batLabel = if (battery in 0..100) "$battery%" else "--%"
            canvas.drawText(batLabel, 120f, 61f, lidarTextPaint)

            // Надпись «Старт»
            startTextPaint.textSize = 19f
            canvas.drawText("Старт", 120f, 99f, startTextPaint)

            // Нижние кнопки «Пауза» и «На базу» с чётким кантом по статусу
            lowerBtnStrokePaint.color = statColor

            lowerBtnFillPaint.color = if (pressedZone == 2) Color.parseColor("#242D3A") else Color.parseColor("#131820")
            canvas.drawPath(pausePath, lowerBtnFillPaint)
            canvas.drawPath(pausePath, lowerBtnStrokePaint)

            lowerBtnFillPaint.color = if (pressedZone == 3) Color.parseColor("#242D3A") else Color.parseColor("#131820")
            canvas.drawPath(dockPath, lowerBtnFillPaint)
            canvas.drawPath(dockPath, lowerBtnStrokePaint)

            subBtnTextPaint.textSize = 12.5f
            canvas.drawText("Пауза", 85f, 152f, subBtnTextPaint)
            canvas.drawText("На базу", 155f, 152f, subBtnTextPaint)

            // Нижняя плашка статуса
            val pillRect = RectF(74f, 195f, 166f, 215f)
            pillFillPaint.color = if (pressedZone == 4) Color.parseColor("#232934") else Color.parseColor("#11141A")
            pillStrokePaint.color = statColor
            canvas.drawRoundRect(pillRect, 10f, 10f, pillFillPaint)
            canvas.drawRoundRect(pillRect, 10f, 10f, pillStrokePaint)

            pillTextPaint.color = statColor
            pillTextPaint.textSize = 10.5f
            canvas.drawText("● $statusText", 120f, 208.5f, pillTextPaint)

            // Нижняя дуга статуса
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
            if (x in 46f..194f && y in 36f..113f) return 1
            if (x in 46f..116f && y in 121f..186f) return 2
            if (x in 124f..194f && y in 121f..186f) return 3
            return 0
        }
    }
}
