package ru.zugr09.redmond.wear

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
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
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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

    private var savedHost: String = ""
    private var savedToken: String = ""
    private var savedDockAction: String = "dock"
    private var sessionCookie: String = ""

    private var batteryPercent: Int = -1
    private var linkState: LinkState = LinkState.OFFLINE
    private var lastDiagnosticsLog: String = "Ожидание подключения..."
    private var isPollingActive: Boolean = false
    private var isScanningNetwork: Boolean = false
    private var lastCommandTimeMs: Long = 0L

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isPollingActive) return
            fetchRobotStatus()
            mainHandler.postDelayed(this, 2500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        savedHost = prefs.getString(KEY_HOST, "")?.trim().orEmpty()
        savedToken = prefs.getString(KEY_TOKEN, "")?.trim().orEmpty()
        savedDockAction = prefs.getString(KEY_DOCK_ACTION, "dock")?.trim().orEmpty()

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
            onStartClick = { handleCommandClick("clean") }
            onPauseClick = { handleCommandClick("pause") }
            onDockClick = { handleDockClick() }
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
        val statusText = when (linkState) {
            LinkState.ONLINE -> "В сети"
            LinkState.SLEEP -> "Сон"
            LinkState.OFFLINE -> "Нет связи"
        }
        watchCanvasView.updateState(
            battery = batteryPercent,
            state = linkState,
            statusLabel = statusText
        )
    }

    private fun buildBaseUrl(rawHost: String): String {
        val clean = rawHost.trim().removeSuffix("/")
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            return clean
        }
        return if (clean.contains(":")) {
            "http://" + clean
        } else {
            "http://" + clean + ":" + DEFAULT_PORT
        }
    }

    private fun applyAuthHeaders(conn: HttpURLConnection) {
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("X-Zigma-Request", "1")
        if (savedToken.isNotEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + savedToken)
            conn.setRequestProperty("X-Access-Key", savedToken)
        }
        if (sessionCookie.isNotEmpty()) {
            conn.setRequestProperty("Cookie", sessionCookie)
        }
    }

    private fun tryLoginSession(baseUrl: String) {
        if (savedToken.isEmpty()) return
        val loginPaths = listOf("/api/login", "/login", "/api/auth")
        val jsonBodies = listOf(
            JSONObject().put("password", savedToken).toString(),
            JSONObject().put("key", savedToken).toString(),
            JSONObject().put("token", savedToken).toString()
        )
        for (path in loginPaths) {
            for (bodyStr in jsonBodies) {
                try {
                    val conn = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 2500
                        readTimeout = 2500
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("X-Zigma-Request", "1")
                    }
                    conn.outputStream.use { it.write(bodyStr.toByteArray(Charsets.UTF_8)) }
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
                            sessionCookie = "session=" + tok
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
                var conn = (URL(baseUrl + "/api/status").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 3000
                    readTimeout = 3000
                    applyAuthHeaders(this)
                }

                var code = conn.responseCode
                if (code == 401 || code == 403) {
                    conn.disconnect()
                    tryLoginSession(baseUrl)
                    conn = (URL(baseUrl + "/api/status").openConnection() as HttpURLConnection).apply {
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
                        lastDiagnosticsLog = "HTTP " + code + " от " + savedHost
                        refreshWatchFace()
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    linkState = LinkState.OFFLINE
                    lastDiagnosticsLog = "Таймаут / сон: " + (e.message ?: "нет ответа")
                    refreshWatchFace()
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
                lastDiagnosticsLog = "OK (" + workingStatus.ifEmpty { "В сети" } + ")"
                refreshWatchFace()
            }
        } catch (e: Exception) {
            mainHandler.post {
                linkState = LinkState.ONLINE
                lastDiagnosticsLog = "Подключено (JSON: " + (e.message ?: "ok") + ")"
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

    private fun handleCommandClick(action: String) {
        val now = System.currentTimeMillis()
        if (now - lastCommandTimeMs < 400L) return
        lastCommandTimeMs = now

        if (savedHost.isEmpty()) {
            openSettingsOverlay(autoFocusToken = false)
            return
        }

        val payloadJson = JSONObject().put("action", action)
        if (action == "clean") {
            payloadJson.put("fan_power", 2)
        }
        val payloadStr = payloadJson.toString()

        executor.execute {
            sendPostCommand(payloadStr)
        }
    }

    private fun handleDockClick() {
        val now = System.currentTimeMillis()
        if (now - lastCommandTimeMs < 400L) return
        lastCommandTimeMs = now

        if (savedHost.isEmpty()) {
            openSettingsOverlay(autoFocusToken = false)
            return
        }

        val candidates = linkedSetOf(savedDockAction, "dock", "charge", "return", "go_home", "home")
        executor.execute {
            for (cmd in candidates) {
                val body = JSONObject().put("action", cmd).toString()
                val code = sendPostCommand(body)
                if (code in 200..299) {
                    if (cmd != savedDockAction) {
                        savedDockAction = cmd
                        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit()
                            .putString(KEY_DOCK_ACTION, cmd)
                            .apply()
                    }
                    break
                }
            }
        }
    }

    private fun sendPostCommand(payload: String): Int {
        val baseUrl = buildBaseUrl(savedHost)
        return try {
            var conn = (URL(baseUrl + "/api/commands").openConnection() as HttpURLConnection).apply {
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
                conn = (URL(baseUrl + "/api/commands").openConnection() as HttpURLConnection).apply {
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
                mainHandler.post {
                    linkState = LinkState.ONLINE
                    lastDiagnosticsLog = "Команда выполнена (HTTP " + code + ")"
                    refreshWatchFace()
                }
                fetchRobotStatus()
            } else {
                mainHandler.post {
                    lastDiagnosticsLog = "Ответ команды: HTTP " + code
                }
            }
            code
        } catch (e: Exception) {
            mainHandler.post {
                lastDiagnosticsLog = "Ошибка отправки: " + (e.message ?: "network")
            }
            -1
        }
    }

    private fun isActualZigmaVacuum(ip: String): Boolean {
        val baseUrl = "http://" + ip + ":" + DEFAULT_PORT
        return try {
            val conn = (URL(baseUrl + "/api/status").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 450
                readTimeout = 450
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val zigmaHeader = conn.getHeaderField("X-Zigma-Request") ?: ""
            val serverHeader = (conn.getHeaderField("Server") ?: "").lowercase()
            val bodySample = try {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.bufferedReader()?.use { it.readText() }?.take(200)?.lowercase().orEmpty()
            } catch (_: Exception) {
                ""
            }
            conn.disconnect()

            val looksLikeZigma = zigmaHeader.isNotEmpty() ||
                bodySample.contains("zigma") ||
                bodySample.contains("working_status") ||
                bodySample.contains("battery") ||
                bodySample.contains("fan_power") ||
                bodySample.contains("unauthorized") ||
                bodySample.contains("access key") ||
                serverHeader.contains("python") ||
                serverHeader.contains("uvicorn") ||
                serverHeader.contains("aiohttp")

            (code == 200 || code == 401 || code == 403) && looksLikeZigma
        } catch (_: Exception) {
            false
        }
    }

    private fun scanLocalNetworkForVacuum(autoOpenPasswordOnFound: Boolean, onDone: ((String?) -> Unit)? = null) {
        if (isScanningNetwork) return
        isScanningNetwork = true
        lastDiagnosticsLog = "Поиск пылесоса в сети..."

        executor.execute {
            val subnet = detectLocalSubnet()
            var foundIp: String? = null

            val scanPool = Executors.newFixedThreadPool(24)
            val lock = Any()

            for (i in 2..254) {
                val candidateIp = subnet + "." + i
                scanPool.execute {
                    synchronized(lock) {
                        if (foundIp != null) return@execute
                    }
                    if (isPortOpen(candidateIp, DEFAULT_PORT, 220)) {
                        if (isActualZigmaVacuum(candidateIp)) {
                            synchronized(lock) {
                                if (foundIp == null) {
                                    foundIp = candidateIp
                                }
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
                    lastDiagnosticsLog = "Найден пылесос: " + ip
                    onDone?.invoke(ip)
                    if (autoOpenPasswordOnFound && savedToken.isEmpty()) {
                        openSettingsOverlay(autoFocusToken = true)
                    } else {
                        startPolling()
                    }
                } else {
                    lastDiagnosticsLog = "Автопоиск не нашёл пылесос. Укажите IP вручную."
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
                if (b1 > 0) return b1.toString() + "." + b2 + "." + b3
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

        val diagInfo = TextView(this).apply {
            text = lastDiagnosticsLog
            setTextColor(Color.parseColor("#80CBC4"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, dp(4))
        }
        container.addView(diagInfo)

        val ipLabel = TextView(this).apply {
            text = "IP-адрес пылесоса"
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
            hint = "Введите пароль"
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
            setBackgroundColor(Color.parseColor("#26E6A5"))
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
                    diagInfo.text = lastDiagnosticsLog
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
                        statusView.text = "Ошибка GitHub (HTTP " + code + ")"
                        btn.isEnabled = true
                    }
                    return@execute
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val releases = JSONArray(body)
                var targetTag = ""
                var apkUrl = ""

                for (r in 0 until releases.length()) {
                    val rel = releases.getJSONObject(r)
                    if (rel.optBoolean("draft", false)) continue
                    val assets = rel.optJSONArray("assets") ?: continue
                    for (i in 0 until assets.length()) {
                        val item = assets.getJSONObject(i)
                        val name = item.optString("name", "")
                        if (name.endsWith(".apk")) {
                            apkUrl = item.optString("browser_download_url", "")
                            targetTag = rel.optString("tag_name", "").removePrefix("v")
                            break
                        }
                    }
                    if (apkUrl.isNotEmpty()) break
                }

                if (apkUrl.isEmpty()) {
                    mainHandler.post {
                        statusView.text = "Релиз с APK не найден"
                        btn.isEnabled = true
                    }
                    return@execute
                }

                mainHandler.post {
                    statusView.text = "Скачивание v" + targetTag + "..."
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
                    statusView.text = "Установка v" + targetTag + "..."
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
                    Uri.parse("package:" + packageName)
                )
                startActivity(permIntent)
                return
            }
            val uri = FileProvider.getUriForFile(this, packageName + ".fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            lastDiagnosticsLog = "Ошибка установки: " + (e.message ?: "install")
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

        private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#11161A")
            style = Paint.Style.STROKE
            strokeWidth = 2.0f
        }

        private val arcTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#152022")
            style = Paint.Style.STROKE
            strokeWidth = 3.8f
            strokeCap = Paint.Cap.ROUND
        }

        private val batteryArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.8f
            strokeCap = Paint.Cap.ROUND
        }

        private val bottomArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.6f
            strokeCap = Paint.Cap.ROUND
        }

        private val domeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val domeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }

        private val lowerBtnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val lowerBtnStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }

        private val lidarFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0A1210")
            style = Paint.Style.FILL
        }

        private val lidarStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }

        private val sweeperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val startTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#041610")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val subBtnTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        private val topBatteryTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.LEFT
            typeface = Typeface.DEFAULT_BOLD
        }

        private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#00E676")
            style = Paint.Style.FILL
        }

        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0D1314")
            style = Paint.Style.FILL
        }

        private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
        }

        private val pillDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.LEFT
            typeface = Typeface.DEFAULT_BOLD
        }

        private val startPath = Path()
        private val pausePath = Path()
        private val dockPath = Path()
        private val playTriangle = Path()
        private val housePath = Path()
        private val boltPath = Path()

        fun updateState(battery: Int, state: LinkState, statusLabel: String) {
            this.battery = battery
            this.linkState = state
            this.statusText = statusLabel
            invalidate()
        }

        private fun getAccentColor(): Int {
            return when (linkState) {
                LinkState.ONLINE -> Color.parseColor("#38E8B0")
                LinkState.SLEEP -> Color.parseColor("#FFC107")
                LinkState.OFFLINE -> Color.parseColor("#FF5252")
            }
        }

        private fun buildExactReferencePaths() {
            // Top Start Dome with rounded bottom corners
            startPath.reset()
            startPath.moveTo(48f, 113f)
            startPath.cubicTo(48f, 83f, 80f, 68f, 120f, 68f)
            startPath.cubicTo(160f, 68f, 192f, 83f, 192f, 113f)
            startPath.quadTo(192f, 119f, 185f, 119f)
            startPath.lineTo(55f, 119f)
            startPath.quadTo(48f, 119f, 48f, 113f)
            startPath.close()

            // Lower Left Button (Pause): square top-right & bottom-right, rounded outer arc
            pausePath.reset()
            pausePath.moveTo(52f, 125f)
            pausePath.lineTo(116f, 125f)
            pausePath.quadTo(118f, 125f, 118f, 127f)
            pausePath.lineTo(118f, 171f)
            pausePath.quadTo(118f, 173f, 115f, 173f)
            pausePath.lineTo(84f, 173f)
            pausePath.cubicTo(62f, 173f, 49f, 156f, 49f, 130f)
            pausePath.quadTo(49f, 125f, 52f, 125f)
            pausePath.close()

            // Lower Right Button (Dock): square top-left & bottom-left, rounded outer arc
            dockPath.reset()
            dockPath.moveTo(124f, 125f)
            dockPath.lineTo(188f, 125f)
            dockPath.quadTo(191f, 125f, 191f, 130f)
            dockPath.cubicTo(191f, 156f, 178f, 173f, 156f, 173f)
            dockPath.lineTo(125f, 173f)
            dockPath.quadTo(122f, 173f, 122f, 171f)
            dockPath.lineTo(122f, 127f)
            dockPath.quadTo(122f, 125f, 124f, 125f)
            dockPath.close()

            // Play triangle inside Start dome
            playTriangle.reset()
            playTriangle.moveTo(116f, 77f)
            playTriangle.lineTo(126f, 83f)
            playTriangle.lineTo(116f, 89f)
            playTriangle.close()

            // House outline inside Dock button
            housePath.reset()
            housePath.moveTo(150f, 142f)
            housePath.lineTo(156f, 137f)
            housePath.lineTo(162f, 142f)
            housePath.lineTo(162f, 148f)
            housePath.lineTo(150f, 148f)
            housePath.close()

            // Lightning bolt next to top percentage
            boltPath.reset()
            boltPath.moveTo(103f, 35f)
            boltPath.lineTo(99f, 40.5f)
            boltPath.lineTo(102f, 40.5f)
            boltPath.lineTo(100.5f, 45f)
            boltPath.lineTo(105f, 39.5f)
            boltPath.lineTo(102f, 39.5f)
            boltPath.close()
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

            val accentColor = getAccentColor()

            // Subtle outer bezel ring
            canvas.drawCircle(120f, 120f, 112f, outerRingPaint)

            // Top Battery Arc (220 deg to 320 deg -> 100 deg sweep) with Green -> Cyan-Blue gradient
            val arcRect = RectF(20f, 20f, 220f, 220f)
            canvas.drawArc(arcRect, 220f, 100f, false, arcTrackPaint)
            val pct = if (battery in 0..100) battery else 100
            batteryArcPaint.shader = LinearGradient(
                45f, 45f, 195f, 45f,
                intArrayOf(
                    Color.parseColor("#00E676"),
                    Color.parseColor("#26E6A5"),
                    Color.parseColor("#29B6F6")
                ),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawArc(arcRect, 220f, 100f * (pct / 100f), false, batteryArcPaint)

            // Top Lightning Bolt + Battery Percentage Text
            boltPaint.color = if (battery in 0..20) Color.parseColor("#FF5252") else Color.parseColor("#00E676")
            canvas.drawPath(boltPath, boltPaint)

            topBatteryTextPaint.textSize = 10.5f
            val batLabel = if (battery in 0..100) "$battery %" else "-- %"
            canvas.drawText(batLabel, 108f, 44f, topBatteryTextPaint)

            // Separate Lidar Capsule above the dome
            val lidarRect = RectF(104f, 52f, 136f, 60f)
            canvas.drawRoundRect(lidarRect, 4f, 4f, lidarFillPaint)
            lidarStrokePaint.color = accentColor
            canvas.drawRoundRect(lidarRect, 4f, 4f, lidarStrokePaint)

            // Side Chevron Sweepers (< and >)
            sweeperPaint.color = accentColor
            canvas.drawLine(32f, 117f, 40f, 123f, sweeperPaint)
            canvas.drawLine(40f, 123f, 32f, 129f, sweeperPaint)

            canvas.drawLine(208f, 117f, 200f, 123f, sweeperPaint)
            canvas.drawLine(200f, 123f, 208f, 129f, sweeperPaint)

            // Top Start Dome with Mint-Emerald Gradient
            val topGrad = if (pressedZone == 1) Color.parseColor("#38D3AD") else Color.parseColor("#5FF0C8")
            val botGrad = if (pressedZone == 1) Color.parseColor("#119E7A") else Color.parseColor("#16B68E")
            domeFillPaint.shader = LinearGradient(
                120f, 68f, 120f, 119f,
                topGrad,
                botGrad,
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(startPath, domeFillPaint)

            domeStrokePaint.color = if (linkState == LinkState.ONLINE) Color.parseColor("#8CF7DA") else accentColor
            canvas.drawPath(startPath, domeStrokePaint)

            // Play Triangle & Start Label
            iconFillPaint.color = Color.parseColor("#041610")
            canvas.drawPath(playTriangle, iconFillPaint)

            startTextPaint.textSize = 11.5f
            canvas.drawText("Старт", 120f, 104f, startTextPaint)

            // Lower Buttons: Pause & Dock
            lowerBtnStrokePaint.color = accentColor

            lowerBtnFillPaint.color = if (pressedZone == 2) Color.parseColor("#192624") else Color.parseColor("#0C1212")
            canvas.drawPath(pausePath, lowerBtnFillPaint)
            canvas.drawPath(pausePath, lowerBtnStrokePaint)

            lowerBtnFillPaint.color = if (pressedZone == 3) Color.parseColor("#192624") else Color.parseColor("#0C1212")
            canvas.drawPath(dockPath, lowerBtnFillPaint)
            canvas.drawPath(dockPath, lowerBtnStrokePaint)

            // Pause Yellow Bars Icon (||)
            iconFillPaint.color = Color.parseColor("#FFC107")
            canvas.drawRect(82f, 138f, 84.5f, 147f, iconFillPaint)
            canvas.drawRect(87.5f, 138f, 90f, 147f, iconFillPaint)

            // Dock House Icon
            iconStrokePaint.color = accentColor
            canvas.drawPath(housePath, iconStrokePaint)

            subBtnTextPaint.textSize = 9.5f
            canvas.drawText("Пауза", 86f, 161f, subBtnTextPaint)
            canvas.drawText("На базу", 156f, 161f, subBtnTextPaint)

            // Bottom Status Pill
            val pillRect = RectF(85f, 183f, 155f, 199f)
            pillFillPaint.color = if (pressedZone == 4) Color.parseColor("#192326") else Color.parseColor("#0C1213")
            pillStrokePaint.color = Color.argb(140, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
            canvas.drawRoundRect(pillRect, 8f, 8f, pillFillPaint)
            canvas.drawRoundRect(pillRect, 8f, 8f, pillStrokePaint)

            pillDotPaint.color = accentColor
            canvas.drawCircle(97f, 191f, 2.6f, pillDotPaint)

            pillTextPaint.textSize = 8.5f
            canvas.drawText(statusText, 104f, 194f, pillTextPaint)

            // Bottom Status Arc (50 deg to 130 deg -> 80 deg sweep)
            bottomArcPaint.color = accentColor
            canvas.drawArc(arcRect, 50f, 80f, false, bottomArcPaint)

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
            if (x in 68f..172f && y in 179f..212f) return 4
            if (x in 44f..196f && y in 62f..120f) return 1
            if (x in 44f..119f && y in 124f..176f) return 2
            if (x in 121f..196f && y in 124f..176f) return 3
            return 0
        }
    }
}
