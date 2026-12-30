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
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private val prefs by lazy { getSharedPreferences("zigma_wear_prefs", Context.MODE_PRIVATE) }
    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var rootContainer: FrameLayout
    private lateinit var watchView: RobotWatchView
    private lateinit var diagOverlay: LinearLayout
    private lateinit var diagTextView: TextView
    private lateinit var settingsOverlay: ScrollView
    private lateinit var passwordOverlay: ScrollView

    private var currentIp: String = ""
    private var accessKey: String = ""
    private var sessionCookie: String = ""
    private var sessionToken: String = ""

    private var batteryPercent: Int = -1
    private var connectionState: String = "offline" // "online", "sleep", "offline"
    private var lastDiagMessage: String = ""
    private var diagDismissed: Boolean = false
    private var isPolling: Boolean = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isPolling) return
            if (currentIp.isNotEmpty()) {
                fetchRobotStatus()
            }
            mainHandler.postDelayed(this, 2000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            mainHandler.post {
                showFatalErrorScreen(throwable)
            }
        }

        // Не держим экран включенным вечно, чтобы не сажать батарею часов
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        currentIp = prefs.getString("saved_ip", "")?.trim() ?: ""
        accessKey = prefs.getString("access_key", "")?.trim() ?: ""

        buildUi()
        setContentView(rootContainer)

        if (currentIp.isEmpty()) {
            startAutoDiscovery()
        } else {
            fetchRobotStatus()
        }
    }

    override fun onResume() {
        super.onResume()
        isPolling = true
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.post(pollRunnable)
    }

    override fun onPause() {
        super.onPause()
        isPolling = false
        mainHandler.removeCallbacks(pollRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        isPolling = false
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private fun buildUi() {
        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        watchView = RobotWatchView(this).apply {
            onStartClick = { sendRobotCommand("clean") }
            onPauseClick = { sendRobotCommand("pause") }
            onDockClick = { sendRobotCommand("home") }
            onStatusClick = { openSettingsOverlay() }
        }
        rootContainer.addView(
            watchView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Крупная плашка диагностики поверх экрана при ошибках связи
        diagOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E614181F"))
            setPadding(dp(22), dp(14), dp(22), dp(14))
            visibility = View.GONE
            setOnClickListener {
                diagDismissed = true
                visibility = View.GONE
            }
        }

        diagTextView = TextView(this).apply {
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            text = ""
        }

        val diagHint = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
            text = "Нажмите, чтобы скрыть"
            setPadding(0, dp(6), 0, 0)
        }

        diagOverlay.addView(diagTextView)
        diagOverlay.addView(diagHint)

        val diagParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
            leftMargin = dp(18)
            rightMargin = dp(18)
        }
        rootContainer.addView(diagOverlay, diagParams)

        settingsOverlay = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        rootContainer.addView(
            settingsOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        passwordOverlay = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        rootContainer.addView(
            passwordOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun updateDiagnostics(msg: String) {
        lastDiagMessage = msg
        mainHandler.post {
            if (msg.isEmpty() || connectionState == "online" || connectionState == "sleep") {
                diagOverlay.visibility = View.GONE
            } else if (!diagDismissed) {
                diagTextView.text = msg
                diagOverlay.visibility = View.VISIBLE
            }
        }
    }

    private fun showTransientBanner(msg: String, isError: Boolean = false) {
        mainHandler.post {
            diagTextView.setTextColor(
                if (isError) Color.parseColor("#FCA5A5") else Color.parseColor("#6EE7B7")
            )
            diagTextView.text = msg
            diagOverlay.visibility = View.VISIBLE
            mainHandler.postDelayed({
                if (connectionState == "online" || connectionState == "sleep" || diagDismissed) {
                    diagOverlay.visibility = View.GONE
                } else if (lastDiagMessage.isNotEmpty()) {
                    diagTextView.setTextColor(Color.parseColor("#FCA5A5"))
                    diagTextView.text = lastDiagMessage
                }
            }, 2500L)
        }
    }

    private fun buildBaseUrl(rawInput: String): String {
        val clean = rawInput.trim().removeSuffix("/")
        if (clean.isEmpty()) return ""
        return when {
            clean.startsWith("http://") || clean.startsWith("https://") -> clean
            clean.contains(":") -> "http://$clean"
            else -> "http://$clean:8765"
        }
    }

    private fun startAutoDiscovery() {
        updateDiagnostics("Поиск пылесоса в Wi-Fi (порт 8765)...")
        executor.execute {
            val prefix = detectSubnetPrefix()
            if (prefix == null) {
                updateDiagnostics("Wi-Fi не подключён. Нажмите «Нет связи» внизу для ручного ввода IP.")
                return@execute
            }

            var foundIp: String? = null
            val pool = Executors.newFixedThreadPool(24)
            val lock = Any()

            for (i in 1..254) {
                val candidate = "$prefix.$i"
                pool.execute {
                    if (foundIp != null) return@execute
                    if (isPortOpen(candidate, 8765, 220)) {
                        synchronized(lock) {
                            if (foundIp == null) {
                                foundIp = candidate
                            }
                        }
                    }
                }
            }
            pool.shutdown()
            while (!pool.isTerminated) {
                Thread.sleep(50)
            }

            val ip = foundIp
            if (ip != null) {
                currentIp = "$ip:8765"
                prefs.edit().putString("saved_ip", currentIp).apply()
                mainHandler.post {
                    diagOverlay.visibility = View.GONE
                    openPasswordPrompt(currentIp)
                }
            } else {
                updateDiagnostics("Пылесос не найден в подсети $prefix.x:8765. Нажмите плашку внизу для ввода IP.")
            }
        }
    }

    private fun detectSubnetPrefix(): String? {
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt == 0) return null
            val b1 = ipInt and 0xff
            val b2 = (ipInt shr 8) and 0xff
            val b3 = (ipInt shr 16) and 0xff
            "$b1.$b2.$b3"
        } catch (_: Exception) {
            null
        }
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

    private fun openPasswordPrompt(foundAddress: String) {
        passwordOverlay.removeAllViews()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26), dp(28), dp(26), dp(36))
        }

        val title = TextView(this).apply {
            text = "Найден пылесос
$foundAddress"
            setTextColor(Color.parseColor("#3EE8B5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        }

        val keyInput = EditText(this).apply {
            hint = "Ключ доступа (Access Key)"
            setText(accessKey)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundColor(Color.parseColor("#161B22"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }

        val btnSave = Button(this).apply {
            text = "Подключить"
            setTextColor(Color.parseColor("#041510"))
            setBackgroundColor(Color.parseColor("#3EE8B5"))
            setOnClickListener {
                accessKey = keyInput.text.toString().trim()
                prefs.edit().putString("access_key", accessKey).apply()
                diagDismissed = false
                passwordOverlay.visibility = View.GONE
                tryLoginAndFetch()
            }
        }

        val btnSkip = Button(this).apply {
            text = "Без ключа"
            setTextColor(Color.parseColor("#94A3B8"))
            setBackgroundColor(Color.parseColor("#1E293B"))
            setOnClickListener {
                diagDismissed = false
                passwordOverlay.visibility = View.GONE
                fetchRobotStatus()
            }
        }

        box.addView(title)
        box.addView(keyInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(btnSave, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        box.addView(btnSkip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })

        passwordOverlay.addView(box)
        passwordOverlay.visibility = View.VISIBLE
    }

    private fun openSettingsOverlay() {
        settingsOverlay.removeAllViews()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26), dp(26), dp(26), dp(42))
        }

        val title = TextView(this).apply {
            text = "Настройки Zigma Wear"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }

        val ipLabel = TextView(this).apply {
            text = "IP-адрес / домен и порт:"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        }

        val ipInput = EditText(this).apply {
            hint = "10.10.0.56:8765"
            setText(currentIp)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundColor(Color.parseColor("#161B22"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }

        val keyLabel = TextView(this).apply {
            text = "Ключ доступа (Access Key):"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(8), 0, 0)
        }

        val keyInput = EditText(this).apply {
            hint = "Ключ из веб-панели"
            setText(accessKey)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            setBackgroundColor(Color.parseColor("#161B22"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }

        val btnSave = Button(this).apply {
            text = "Сохранить и подключить"
            setTextColor(Color.parseColor("#041510"))
            setBackgroundColor(Color.parseColor("#3EE8B5"))
            setOnClickListener {
                currentIp = ipInput.text.toString().trim()
                accessKey = keyInput.text.toString().trim()
                prefs.edit()
                    .putString("saved_ip", currentIp)
                    .putString("access_key", accessKey)
                    .apply()
                diagDismissed = false
                settingsOverlay.visibility = View.GONE
                tryLoginAndFetch()
            }
        }

        val btnScan = Button(this).apply {
            text = "Поиск по Wi-Fi (8765)"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1E293B"))
            setOnClickListener {
                diagDismissed = false
                settingsOverlay.visibility = View.GONE
                startAutoDiscovery()
            }
        }

        val btnUpdate = Button(this).apply {
            text = "Проверить обновление"
            setTextColor(Color.parseColor("#FDE047"))
            setBackgroundColor(Color.parseColor("#1E293B"))
            setOnClickListener {
                checkGithubUpdate()
            }
        }

        val btnClose = Button(this).apply {
            text = "Закрыть"
            setTextColor(Color.parseColor("#94A3B8"))
            setBackgroundColor(Color.parseColor("#0F172A"))
            setOnClickListener {
                settingsOverlay.visibility = View.GONE
            }
        }

        val diagInfo = TextView(this).apply {
            text = if (lastDiagMessage.isNotEmpty()) "Ответ сервера:
$lastDiagMessage" else "Статус: $connectionState"
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }

        box.addView(title)
        box.addView(ipLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(ipInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(keyLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(keyInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(btnSave, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        box.addView(btnScan, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        box.addView(btnUpdate, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        box.addView(btnClose, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        box.addView(diagInfo)

        settingsOverlay.addView(box)
        settingsOverlay.visibility = View.VISIBLE
    }

    private fun applyAuthHeaders(conn: HttpURLConnection) {
        conn.setRequestProperty("X-Zigma-Request", "1")
        conn.setRequestProperty("Accept", "application/json")
        val tokenToUse = if (sessionToken.isNotEmpty()) sessionToken else accessKey
        if (tokenToUse.isNotEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer $tokenToUse")
            conn.setRequestProperty("X-Access-Key", tokenToUse)
        }
        if (sessionCookie.isNotEmpty()) {
            conn.setRequestProperty("Cookie", sessionCookie)
        }
    }

    private fun tryLoginAndFetch() {
        val baseUrl = buildBaseUrl(currentIp)
        if (baseUrl.isEmpty()) return

        executor.execute {
            if (accessKey.isNotEmpty()) {
                val endpoints = listOf("/api/login", "/api/auth/login", "/login")
                for (ep in endpoints) {
                    try {
                        val url = URL(baseUrl + ep)
                        val conn = (url.openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 2500
                            readTimeout = 2500
                            doOutput = true
                            setRequestProperty("Content-Type", "application/json")
                            setRequestProperty("X-Zigma-Request", "1")
                        }
                        val payload = JSONObject().apply {
                            put("access_key", accessKey)
                            put("password", accessKey)
                            put("key", accessKey)
                        }.toString()
                        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                        val code = conn.responseCode
                        val setCookies = conn.headerFields["Set-Cookie"]
                        if (!setCookies.isNullOrEmpty()) {
                            sessionCookie = setCookies.joinToString("; ") { it.substringBefore(";") }
                        }
                        if (code in 200..299) {
                            val body = conn.inputStream.bufferedReader().use { it.readText() }
                            try {
                                val json = JSONObject(body)
                                val tok = json.optString("token", json.optString("access_token", ""))
                                if (tok.isNotEmpty()) sessionToken = tok
                            } catch (_: Exception) {
                            }
                            break
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            fetchRobotStatus()
        }
    }

    private fun fetchRobotStatus() {
        val baseUrl = buildBaseUrl(currentIp)
        if (baseUrl.isEmpty()) {
            connectionState = "offline"
            updateWatchUi()
            return
        }

        executor.execute {
            try {
                val url = URL("$baseUrl/api/status")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2500
                    readTimeout = 2500
                    applyAuthHeaders(this)
                }

                val code = conn.responseCode
                if (code == 401 || code == 403) {
                    connectionState = "offline"
                    updateWatchUi()
                    updateDiagnostics("Ошибка доступа (HTTP $code).
Нажмите плашку «Нет связи» внизу и проверьте ключ доступа.")
                    return@execute
                }

                if (code !in 200..299) {
                    connectionState = "offline"
                    updateWatchUi()
                    updateDiagnostics("Сервер $currentIp ответил: HTTP $code")
                    return@execute
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                parseStatusJson(body)
            } catch (e: Exception) {
                connectionState = "offline"
                updateWatchUi()
                updateDiagnostics("Нет ответа от $currentIp:
${e.javaClass.simpleName}: ${e.message ?: "таймаут"}")
            }
        }
    }

    private fun parseStatusJson(body: String) {
        try {
            val root = JSONObject(body)
            val foundBattery = extractBatteryRecursive(root)
            if (foundBattery in 0..100) {
                batteryPercent = foundBattery
            }

            val workStatus = extractStringRecursive(root, listOf("working_status", "state", "status", "robot_state")).lowercase()
            connectionState = when {
                workStatus.contains("sleep") || workStatus.contains("standby") || workStatus.contains("idle") || workStatus.contains("dock") || workStatus.contains("charg") -> "sleep"
                else -> "online"
            }

            updateWatchUi()
            updateDiagnostics("")
        } catch (e: Exception) {
            connectionState = "online"
            updateWatchUi()
            updateDiagnostics("")
        }
    }

    private fun extractBatteryRecursive(obj: JSONObject): Int {
        val keys = listOf("battery", "battery_percent", "battery_level", "soc", "electricity", "power_percent")
        for (k in keys) {
            if (obj.has(k)) {
                val v = obj.optInt(k, -1)
                if (v in 0..100) return v
            }
        }
        val it = obj.keys()
        while (it.hasNext()) {
            val nextKey = it.next()
            val child = obj.optJSONObject(nextKey)
            if (child != null) {
                val res = extractBatteryRecursive(child)
                if (res in 0..100) return res
            }
        }
        return -1
    }

    private fun extractStringRecursive(obj: JSONObject, targetKeys: List<String>): String {
        for (k in targetKeys) {
            if (obj.has(k)) {
                val v = obj.optString(k, "")
                if (v.isNotEmpty() && !v.startsWith("{")) return v
            }
        }
        val it = obj.keys()
        while (it.hasNext()) {
            val nextKey = it.next()
            val child = obj.optJSONObject(nextKey)
            if (child != null) {
                val res = extractStringRecursive(child, targetKeys)
                if (res.isNotEmpty()) return res
            }
        }
        return ""
    }

    private fun sendRobotCommand(actionName: String) {
        val baseUrl = buildBaseUrl(currentIp)
        if (baseUrl.isEmpty()) {
            showTransientBanner("Сначала укажите IP пылесоса", isError = true)
            openSettingsOverlay()
            return
        }

        val label = when (actionName) {
            "clean" -> "Запуск уборки..."
            "pause" -> "Пауза..."
            "home" -> "Возврат на базу..."
            else -> "Отправка..."
        }
        showTransientBanner(label, isError = false)

        executor.execute {
            try {
                val url = URL("$baseUrl/api/commands")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 3000
                    readTimeout = 3000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    applyAuthHeaders(this)
                }

                val payload = JSONObject().apply {
                    put("action", actionName)
                    if (actionName == "clean") {
                        put("fan_power", 2)
                    }
                }.toString()

                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                if (code in 200..299) {
                    val respText = conn.inputStream.bufferedReader().use { it.readText() }
                    val okMsg = when (actionName) {
                        "clean" -> "Команда «Старт» принята"
                        "pause" -> "Команда «Пауза» принята"
                        "home" -> "Едет на базу"
                        else -> "Готово ($code)"
                    }
                    showTransientBanner(okMsg, isError = false)
                    mainHandler.postDelayed({ fetchRobotStatus() }, 800L)
                } else {
                    val errBody = try {
                        conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    } catch (_: Exception) {
                        ""
                    }
                    showTransientBanner("Ошибка команды: HTTP $code
$errBody", isError = true)
                }
            } catch (e: Exception) {
                showTransientBanner("Сбой отправки: ${e.message ?: e.javaClass.simpleName}", isError = true)
            }
        }
    }

    private fun checkGithubUpdate() {
        settingsOverlay.visibility = View.GONE
        showTransientBanner("Проверка обновлений на GitHub...", isError = false)

        executor.execute {
            try {
                val apiUrl = URL("https://api.github.com/repos/zugr09/zigma-spark-wear/releases/latest")
                val conn = (apiUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "ZigmaSparkWear")
                }

                val code = conn.responseCode
                if (code !in 200..299) {
                    showTransientBanner("Нет опубликованных релизов (HTTP $code)", isError = true)
                    return@execute
                }

                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tag = json.optString("tag_name", "")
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
                    showTransientBanner("В релизе $tag не найден APK", isError = true)
                    return@execute
                }

                showTransientBanner("Скачивание $tag...", isError = false)
                val apkConn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 10000
                    readTimeout = 15000
                }
                val outFile = File(cacheDir, "update.apk")
                apkConn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }

                mainHandler.post {
                    installApkFile(outFile)
                }
            } catch (e: Exception) {
                showTransientBanner("Ошибка обновления: ${e.message}", isError = true)
            }
        }
    }

    private fun installApkFile(file: File) {
        try {
            val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            } else {
                Uri.fromFile(file)
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        } catch (e: Exception) {
            showTransientBanner("Не удалось открыть установщик: ${e.message}", isError = true)
        }
    }

    private fun showFatalErrorScreen(throwable: Throwable) {
        val errView = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        val tv = TextView(this).apply {
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(20), dp(24), dp(20), dp(24))
            text = "Сбой приложения:
${throwable.javaClass.simpleName}: ${throwable.message}

${throwable.stackTraceToString().take(600)}"
        }
        errView.addView(tv)
        setContentView(errView)
    }

    private fun updateWatchUi() {
        mainHandler.post {
            watchView.battery = batteryPercent
            watchView.connState = connectionState
            watchView.invalidate()
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    // Точный эталонный циферблат 240x240 с кривыми Безье 1-в-1 из интерактивного шаблона
    inner class RobotWatchView(context: Context) : View(context) {
        var battery: Int = -1
        var connState: String = "offline"

        var onStartClick: (() -> Unit)? = null
        var onPauseClick: (() -> Unit)? = null
        var onDockClick: (() -> Unit)? = null
        var onStatusClick: (() -> Unit)? = null

        private var pressedZone: String = ""

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pathStart = Path()
        private val pathPause = Path()
        private val pathDock = Path()
        private val pathRobotOutline = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.BLACK)

            val w = width.toFloat()
            val h = height.toFloat()
            val size = minOf(w, h)
            val scale = size / 240f
            val offsetX = (w - size) / 2f
            val offsetY = (h - size) / 2f

            canvas.save()
            canvas.translate(offsetX, offsetY)
            canvas.scale(scale, scale)

            // Цвета по заряду батареи
            val batColor = when {
                battery < 0 -> Color.parseColor("#3EE8B5")
                battery > 30 -> Color.parseColor("#3EE8B5")
                battery >= 15 -> Color.parseColor("#FACC15")
                else -> Color.parseColor("#EF4444")
            }

            // Цвета по статусу связи
            val statusColor = when (connState) {
                "online" -> Color.parseColor("#3EE8B5")
                "sleep" -> Color.parseColor("#FACC15")
                else -> Color.parseColor("#EF4444")
            }

            val statusText = when (connState) {
                "online" -> "В сети"
                "sleep" -> "Сон"
                else -> "Нет связи"
            }

            // 1. Внешнее кольцо корпуса
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.color = Color.parseColor("#18222C")
            canvas.drawCircle(120f, 120f, 108f, paint)

            // 2. Верхняя дуга заряда батареи (R = 98, центр 120,120, углы от 216° до 324°)
            val arcRect = RectF(22f, 22f, 218f, 218f)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 6f
            paint.color = Color.parseColor("#151C24")
            canvas.drawArc(arcRect, 216f, 108f, false, paint)

            val fillRatio = if (battery in 0..100) battery / 100f else 0f
            if (fillRatio > 0f) {
                paint.color = batColor
                canvas.drawArc(arcRect, 216f, 108f * fillRatio, false, paint)
            }

            // 3. Мягкое свечение контура робота (в режиме Сон или Нет связи)
            pathRobotOutline.reset()
            pathRobotOutline.addCircle(120f, 118f, 76f, Path.Direction.CW)
            if (connState == "sleep" || connState == "offline") {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 4.5f
                paint.color = Color.argb(95, Color.red(statusColor), Color.green(statusColor), Color.blue(statusColor))
                canvas.drawPath(pathRobotOutline, paint)
            }

            // 4. Верхний купол «Старт» (с аккуратным вырезом под капсулу лидара сверху)
            pathStart.reset()
            pathStart.moveTo(44f, 114f)
            pathStart.cubicTo(44f, 70f, 74f, 44f, 94f, 42f)
            pathStart.lineTo(94f, 54f)
            pathStart.cubicTo(94f, 65f, 104f, 72f, 120f, 72f)
            pathStart.cubicTo(136f, 72f, 146f, 65f, 146f, 54f)
            pathStart.lineTo(146f, 42f)
            pathStart.cubicTo(166f, 44f, 196f, 70f, 196f, 114f)
            pathStart.close()

            val startGrad = LinearGradient(
                120f, 42f, 120f, 114f,
                if (pressedZone == "start") Color.parseColor("#6FF7CE") else Color.parseColor("#3EE8B5"),
                if (pressedZone == "start") Color.parseColor("#22C59B") else Color.parseColor("#16A37F"),
                Shader.TileMode.CLAMP
            )
            paint.style = Paint.Style.FILL
            paint.shader = startGrad
            canvas.drawPath(pathStart, paint)
            paint.shader = null

            // Текст «Старт» внутри купола
            paint.color = Color.parseColor("#041510")
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            paint.textSize = 16.5f
            canvas.drawText("Старт", 120f, 99f, paint)

            // 5. Капсула лидара сверху с процентом заряда
            val lidarRect = RectF(98f, 36f, 142f, 66f)
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#0A0D10")
            canvas.drawRoundRect(lidarRect, 15f, 15f, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.color = batColor
            canvas.drawRoundRect(lidarRect, 15f, 15f, paint)

            paint.style = Paint.Style.FILL
            paint.color = batColor
            paint.textSize = 11.5f
            val batLabel = if (battery in 0..100) "$battery%" else "--%"
            canvas.drawText(batLabel, 120f, 55f, paint)

            // 6. Нижняя левая кнопка «Пауза»
            pathPause.reset()
            pathPause.moveTo(44f, 120f)
            pathPause.lineTo(117f, 120f)
            pathPause.lineTo(117f, 189f)
            pathPause.cubicTo(76f, 187f, 46f, 160f, 44f, 120f)
            pathPause.close()

            paint.style = Paint.Style.FILL
            paint.color = if (pressedZone == "pause") Color.parseColor("#1B2836") else Color.parseColor("#0D131A")
            canvas.drawPath(pathPause, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f
            paint.color = statusColor
            canvas.drawPath(pathPause, paint)

            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#E2E8F0")
            paint.textSize = 12.5f
            canvas.drawText("Пауза", 84f, 152f, paint)

            // 7. Нижняя правая кнопка «На базу»
            pathDock.reset()
            pathDock.moveTo(123f, 120f)
            pathDock.lineTo(196f, 120f)
            pathDock.cubicTo(194f, 160f, 164f, 187f, 123f, 189f)
            pathDock.close()

            paint.style = Paint.Style.FILL
            paint.color = if (pressedZone == "dock") Color.parseColor("#1B2836") else Color.parseColor("#0D131A")
            canvas.drawPath(pathDock, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.2f
            paint.color = statusColor
            canvas.drawPath(pathDock, paint)

            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#E2E8F0")
            paint.textSize = 12.5f
            canvas.drawText("На базу", 156f, 152f, paint)

            // 8. Боковые мятно-зелёные щёточки (слева и справа)
            drawBrush(canvas, 44f, 117f, isLeft = true)
            drawBrush(canvas, 196f, 117f, isLeft = false)

            // 9. Нижняя дуга статуса (углы от 54° до 126°)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 5f
            paint.color = statusColor
            canvas.drawArc(arcRect, 54f, 72f, false, paint)

            // 10. Нижняя плашка статуса (● В сети / ● Сон / ● Нет связи)
            val pillRect = RectF(74f, 194f, 166f, 214f)
            paint.style = Paint.Style.FILL
            paint.color = if (pressedZone == "status") Color.parseColor("#1E293B") else Color.parseColor("#0C1117")
            canvas.drawRoundRect(pillRect, 10f, 10f, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.2f
            paint.color = Color.argb(120, Color.red(statusColor), Color.green(statusColor), Color.blue(statusColor))
            canvas.drawRoundRect(pillRect, 10f, 10f, paint)

            // Точка индикатора внутри плашки
            paint.style = Paint.Style.FILL
            paint.color = statusColor
            canvas.drawCircle(88f, 204f, 3.2f, paint)

            // Текст внутри плашки
            paint.color = Color.parseColor("#F1F5F9")
            paint.textSize = 10.5f
            canvas.drawText(statusText, 126f, 207.5f, paint)

            canvas.restore()
        }

        private fun drawBrush(canvas: Canvas, cx: Float, cy: Float, isLeft: Boolean) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 2.2f
            paint.color = Color.parseColor("#3EE8B5")
            val dir = if (isLeft) -1f else 1f
            canvas.drawLine(cx, cy, cx + dir * 13f, cy - 8f, paint)
            canvas.drawLine(cx, cy, cx + dir * 15f, cy, paint)
            canvas.drawLine(cx, cy, cx + dir * 13f, cy + 8f, paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val w = width.toFloat()
            val h = height.toFloat()
            val size = minOf(w, h)
            val scale = size / 240f
            val vx = (event.x - (w - size) / 2f) / scale
            val vy = (event.y - (h - size) / 2f) / scale

            val zone = when {
                vy in 42f..115f && vx in 44f..196f -> "start"
                vy in 118f..190f && vx in 44f..118f -> "pause"
                vy in 118f..190f && vx in 122f..196f -> "dock"
                vy in 191f..226f && vx in 65f..175f -> "status"
                else -> ""
            }

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    pressedZone = zone
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val releasedZone = pressedZone
                    pressedZone = ""
                    invalidate()
                    if (releasedZone == zone && zone.isNotEmpty()) {
                        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                        when (zone) {
                            "start" -> onStartClick?.invoke()
                            "pause" -> onPauseClick?.invoke()
                            "dock" -> onDockClick?.invoke()
                            "status" -> onStatusClick?.invoke()
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressedZone = ""
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
