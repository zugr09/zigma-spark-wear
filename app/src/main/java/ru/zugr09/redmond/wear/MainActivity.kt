package ru.zugr09.redmond.wear

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.format.Formatter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var rootLayout: FrameLayout
    private lateinit var watchView: RobotWatchView
    private var overlayContainer: FrameLayout? = null

    private val handler = Handler(Looper.getMainLooper())
    private val networkExecutor = Executors.newSingleThreadExecutor()
    private val scanExecutor = Executors.newFixedThreadPool(24)

    @Volatile private var isPolling = false
    @Volatile private var isScanning = false
    @Volatile private var sessionCookie: String? = null
    @Volatile private var sessionToken: String? = null

    private var batteryPercent: Int = -1
    private var connectionState: String = "offline"
    private var statusLabelText: String = "Нет связи"
    private var lastDiagnosticText: String = ""
    private var showDiagBanner: Boolean = false

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isPolling) return
            fetchRobotStatus()
            handler.postDelayed(this, 2000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            handler.post {
                showFatalCrashScreen(throwable)
            }
        }
        super.onCreate(savedInstanceState)

        prefs = getSharedPreferences("zigma_wear_prefs", Context.MODE_PRIVATE)

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        watchView = RobotWatchView(this)
        rootLayout.addView(
            watchView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootLayout)

        val savedHost = prefs.getString("saved_host", "")?.trim() ?: ""
        val savedKey = prefs.getString("saved_key", "")?.trim() ?: ""

        if (savedHost.isEmpty()) {
            startAutoDiscovery(autoOpenPrompt = true)
        } else if (savedKey.isEmpty()) {
            showSettingsOverlay(isFirstSetup = true)
        }
    }

    override fun onResume() {
        super.onResume()
        val savedHost = prefs.getString("saved_host", "")?.trim() ?: ""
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
        networkExecutor.shutdownNow()
        scanExecutor.shutdownNow()
    }

    private fun startPolling() {
        if (isPolling) return
        isPolling = true
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
    }

    private fun stopPolling() {
        isPolling = false
        handler.removeCallbacks(pollRunnable)
    }

    private fun buildBaseUrl(rawHost: String): String {
        val clean = rawHost.trim().removeSuffix("/")
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            return clean
        }
        return if (clean.contains(":")) "http://$clean" else "http://$clean:8765"
    }

    private fun applyAuthHeaders(conn: HttpURLConnection, key: String) {
        conn.setRequestProperty("X-Zigma-Request", "1")
        conn.setRequestProperty("Accept", "application/json")
        if (key.isNotEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("X-Access-Key", key)
            conn.setRequestProperty("X-Api-Key", key)
        }
        sessionToken?.let { tok ->
            if (tok.isNotEmpty() && tok != key) {
                conn.setRequestProperty("Authorization", "Bearer $tok")
            }
        }
        sessionCookie?.let { ck ->
            if (ck.isNotEmpty()) {
                conn.setRequestProperty("Cookie", ck)
            }
        }
    }

    private fun tryLoginSession(baseUrl: String, key: String) {
        if (key.isEmpty()) return
        val endpoints = listOf("/api/login", "/login", "/api/auth")
        for (ep in endpoints) {
            try {
                val url = URL("$baseUrl$ep")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 2500
                    readTimeout = 2500
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-Zigma-Request", "1")
                }
                val payload = JSONObject().apply {
                    put("password", key)
                    put("key", key)
                    put("access_key", key)
                    put("token", key)
                }.toString()
                conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }

                val code = conn.responseCode
                val setCookies = conn.headerFields["Set-Cookie"]
                if (!setCookies.isNullOrEmpty()) {
                    sessionCookie = setCookies.joinToString("; ") { it.substringBefore(";") }
                }
                if (code in 200..299) {
                    val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                    try {
                        val json = JSONObject(body)
                        val t = json.optString("token", json.optString("access_token", ""))
                        if (t.isNotEmpty()) sessionToken = t
                    } catch (_: Exception) {
                    }
                    conn.disconnect()
                    return
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun fetchRobotStatus() {
        val rawHost = prefs.getString("saved_host", "")?.trim() ?: return
        if (rawHost.isEmpty()) return
        val key = prefs.getString("saved_key", "")?.trim() ?: ""
        val baseUrl = buildBaseUrl(rawHost)

        networkExecutor.execute {
            try {
                var code = -1
                var body = ""
                val paths = listOf("/api/status", "/status")

                for (path in paths) {
                    val url = URL("$baseUrl$path")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 2500
                        readTimeout = 2500
                        applyAuthHeaders(this, key)
                    }
                    code = conn.responseCode
                    if (code == 401 || code == 403) {
                        conn.disconnect()
                        tryLoginSession(baseUrl, key)
                        val retry = (url.openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 2500
                            readTimeout = 2500
                            applyAuthHeaders(this, key)
                        }
                        code = retry.responseCode
                        body = readResponseBody(retry)
                        retry.disconnect()
                    } else {
                        body = readResponseBody(conn)
                        conn.disconnect()
                    }
                    if (code in 200..299 && body.isNotEmpty()) break
                }

                if (code in 200..299 && body.isNotEmpty()) {
                    parseStatusJson(body)
                } else {
                    val shortBody = body.replace("\s+".toRegex(), " ").take(80)
                    handler.post {
                        connectionState = "offline"
                        statusLabelText = "Нет связи"
                        lastDiagnosticText = if (code > 0) {
                            "HTTP $code ($rawHost) $shortBody"
                        } else {
                            "Нет ответа от $rawHost"
                        }
                        showDiagBanner = true
                        watchView.invalidate()
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    connectionState = "offline"
                    statusLabelText = "Нет связи"
                    lastDiagnosticText = "${e.javaClass.simpleName}: ${e.message ?: "ошибка сети"}"
                    showDiagBanner = true
                    watchView.invalidate()
                }
            }
        }
    }

    private fun readResponseBody(conn: HttpURLConnection): String {
        return try {
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            if (stream == null) "" else BufferedReader(InputStreamReader(stream)).use { it.readText() }
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseStatusJson(raw: String) {
        try {
            val root = JSONObject(raw)
            val foundBat = extractBattery(root)
            val workStatus = extractStringRecursive(
                root,
                listOf("working_status", "state", "status_text", "robot_state", "mode")
            ).lowercase()

            val isSleep = workStatus.contains("standby") ||
                workStatus.contains("sleep") ||
                workStatus.contains("dock") ||
                workStatus.contains("charg") ||
                workStatus.contains("idle") ||
                workStatus.contains("pause")

            handler.post {
                if (foundBat in 0..100) {
                    batteryPercent = foundBat
                }
                if (isSleep) {
                    connectionState = "sleep"
                    statusLabelText = "Сон"
                } else {
                    connectionState = "online"
                    statusLabelText = "В сети"
                }
                lastDiagnosticText = ""
                showDiagBanner = false
                watchView.invalidate()
            }
        } catch (e: Exception) {
            handler.post {
                lastDiagnosticText = "JSON ошибка: ${e.message}"
                showDiagBanner = true
                watchView.invalidate()
            }
        }
    }

    private fun extractBattery(obj: JSONObject): Int {
        val keys = listOf(
            "battery", "battery_percent", "battery_level",
            "bat", "soc", "power_percent", "charge"
        )
        for (k in keys) {
            if (obj.has(k)) {
                val v = obj.optInt(k, -1)
                if (v in 0..100) return v
                val d = obj.optDouble(k, -1.0)
                if (d in 0.0..100.0) return d.toInt()
            }
        }
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val child = obj.optJSONObject(k)
            if (child != null) {
                val nested = extractBattery(child)
                if (nested in 0..100) return nested
            }
        }
        return -1
    }

    private fun extractStringRecursive(obj: JSONObject, keys: List<String>): String {
        for (k in keys) {
            if (obj.has(k)) {
                val s = obj.optString(k, "")
                if (s.isNotEmpty() && !s.startsWith("{")) return s
            }
        }
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val child = obj.optJSONObject(k)
            if (child != null) {
                val nested = extractStringRecursive(child, keys)
                if (nested.isNotEmpty()) return nested
            }
        }
        return ""
    }

    private fun sendRobotCommand(action: String, label: String) {
        val rawHost = prefs.getString("saved_host", "")?.trim() ?: ""
        if (rawHost.isEmpty()) {
            showSettingsOverlay(isFirstSetup = true)
            return
        }
        val key = prefs.getString("saved_key", "")?.trim() ?: ""
        val baseUrl = buildBaseUrl(rawHost)

        lastDiagnosticText = "$label..."
        showDiagBanner = true
        watchView.invalidate()

        networkExecutor.execute {
            try {
                val payload = JSONObject().apply {
                    put("action", action)
                    if (action == "clean") {
                        put("fan_power", 2)
                    }
                }.toString()

                var code = -1
                var respBody = ""
                val cmdPaths = listOf("/api/commands", "/commands")

                for (path in cmdPaths) {
                    val url = URL("$baseUrl$path")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 3000
                        readTimeout = 3000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        applyAuthHeaders(this, key)
                    }
                    conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    code = conn.responseCode
                    if (code == 401 || code == 403) {
                        conn.disconnect()
                        tryLoginSession(baseUrl, key)
                        val retry = (url.openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 3000
                            readTimeout = 3000
                            doOutput = true
                            setRequestProperty("Content-Type", "application/json")
                            applyAuthHeaders(this, key)
                        }
                        retry.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                        code = retry.responseCode
                        respBody = readResponseBody(retry)
                        retry.disconnect()
                    } else {
                        respBody = readResponseBody(conn)
                        conn.disconnect()
                    }
                    if (code in 200..299) break
                }

                handler.post {
                    if (code in 200..299) {
                        lastDiagnosticText = "✓ $label отправлено"
                        showDiagBanner = true
                        watchView.invalidate()
                        handler.postDelayed({
                            if (lastDiagnosticText.startsWith("✓")) {
                                showDiagBanner = false
                                watchView.invalidate()
                            }
                            fetchRobotStatus()
                        }, 1400L)
                    } else {
                        val shortErr = respBody.replace("\s+".toRegex(), " ").take(70)
                        lastDiagnosticText = "Ошибка HTTP $code: $shortErr"
                        showDiagBanner = true
                        watchView.invalidate()
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    lastDiagnosticText = "Сбой отправки: ${e.message}"
                    showDiagBanner = true
                    watchView.invalidate()
                }
            }
        }
    }

    private fun startAutoDiscovery(autoOpenPrompt: Boolean) {
        if (isScanning) return
        isScanning = true
        lastDiagnosticText = "Поиск робота в Wi-Fi..."
        showDiagBanner = true
        watchView.invalidate()

        networkExecutor.execute {
            val subnet = detectLocalSubnet()
            var foundIp: String? = null
            val lock = Any()

            if (subnet != null) {
                val tasks = (1..254).map { host ->
                    scanExecutor.submit {
                        if (foundIp != null) return@submit
                        val ip = "$subnet.$host"
                        try {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(ip, 8765), 260)
                                synchronized(lock) {
                                    if (foundIp == null) foundIp = ip
                                }
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
                for (t in tasks) {
                    try {
                        t.get()
                    } catch (_: Exception) {
                    }
                    if (foundIp != null) break
                }
            }

            isScanning = false
            handler.post {
                val ip = foundIp
                if (ip != null) {
                    val hostPort = "$ip:8765"
                    prefs.edit().putString("saved_host", hostPort).apply()
                    lastDiagnosticText = "Найден: $hostPort"
                    showDiagBanner = true
                    watchView.invalidate()
                    if (autoOpenPrompt || (prefs.getString("saved_key", "")?.isEmpty() == true)) {
                        showSettingsOverlay(isFirstSetup = true)
                    } else {
                        startPolling()
                    }
                } else {
                    lastDiagnosticText = "Робот не найден (порт 8765)"
                    showDiagBanner = true
                    watchView.invalidate()
                    if (autoOpenPrompt) {
                        showSettingsOverlay(isFirstSetup = true)
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun detectLocalSubnet(): String? {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                val ipStr = Formatter.formatIpAddress(ipInt)
                val parts = ipStr.split(".")
                if (parts.size == 4 && ipStr != "0.0.0.0") {
                    return "${parts[0]}.${parts[1]}.${parts[2]}"
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun closeOverlay() {
        overlayContainer?.let {
            rootLayout.removeView(it)
            overlayContainer = null
        }
    }

    private fun showSettingsOverlay(isFirstSetup: Boolean) {
        closeOverlay()

        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#F5000000"))
            isClickable = true
            isFocusable = true
        }

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(42, 46, 42, 56)
        }

        val title = TextView(this).apply {
            text = if (isFirstSetup) "Подключение робота" else "Настройки Zigma"
            setTextColor(Color.parseColor("#3EE8B5"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        content.addView(title)

        val versionLabel = TextView(this).apply {
            text = "Версия: ${getCurrentVersionName()}"
            setTextColor(Color.parseColor("#889995"))
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 12)
        }
        content.addView(versionLabel)

        val hostInput = EditText(this).apply {
            hint = "IP:8765 или домен"
            setText(prefs.getString("saved_host", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#667773"))
            textSize = 13f
            setSingleLine(true)
            background = createBoxBg("#141918", "#2B3835")
            setPadding(20, 14, 20, 14)
        }
        content.addView(hostInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 10 })

        val keyInput = EditText(this).apply {
            hint = "Ключ доступа (пароль)"
            setText(prefs.getString("saved_key", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#667773"))
            textSize = 13f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            background = createBoxBg("#141918", "#2B3835")
            setPadding(20, 14, 20, 14)
        }
        content.addView(keyInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 14 })

        val saveBtn = makeRoundButton("Сохранить и войти", "#27C99B", "#041610") {
            val h = hostInput.text.toString().trim()
            val k = keyInput.text.toString().trim()
            prefs.edit()
                .putString("saved_host", h)
                .putString("saved_key", k)
                .apply()
            sessionCookie = null
            sessionToken = null
            closeOverlay()
            if (h.isNotEmpty()) {
                startPolling()
                fetchRobotStatus()
            }
        }
        content.addView(saveBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 8 })

        val scanBtn = makeRoundButton("🔍 Поиск по Wi-Fi (8765)", "#1A2220", "#E8ECEB") {
            closeOverlay()
            startAutoDiscovery(autoOpenPrompt = true)
        }
        content.addView(scanBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 8 })

        val updateStatusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#FACC15"))
            textSize = 11f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 4, 0, 6)
        }

        val updateBtn = makeRoundButton("🔄 Проверить обновление", "#16202A", "#93C5FD") {
            checkGithubUpdate(updateStatusText)
        }
        content.addView(updateBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = 6 })
        content.addView(updateStatusText)

        val closeBtn = makeRoundButton("Закрыть", "#121212", "#888888") {
            closeOverlay()
        }
        content.addView(closeBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 4 })

        scroll.addView(content)
        container.addView(scroll)
        overlayContainer = container
        rootLayout.addView(container)
    }

    private fun makeRoundButton(label: String, bgHex: String, textHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textHex))
            background = createBoxBg(bgHex, "#2A3533")
            setPadding(16, 12, 16, 12)
            setOnClickListener { onClick() }
        }
    }

    private fun createBoxBg(fillHex: String, strokeHex: String): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 28f
            setColor(Color.parseColor(fillHex))
            setStroke(2, Color.parseColor(strokeHex))
        }
    }

    private fun getCurrentVersionName(): String {
        return try {
            val pInfo = packageManager.getPackageInfo(packageName, 0)
            pInfo.versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    private fun checkGithubUpdate(statusView: TextView) {
        statusView.visibility = View.VISIBLE
        statusView.setTextColor(Color.parseColor("#FACC15"))
        statusView.text = "Проверка релизов на GitHub..."

        networkExecutor.execute {
            try {
                val url = URL("https://api.github.com/repos/zugr09/zigma-spark-wear/releases")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "ZigmaSparkWear")
                }
                val code = conn.responseCode
                val body = readResponseBody(conn)
                conn.disconnect()

                if (code !in 200..299 || body.isEmpty()) {
                    handler.post {
                        statusView.setTextColor(Color.parseColor("#EF4444"))
                        statusView.text = "GitHub ответил HTTP $code"
                    }
                    return@execute
                }

                val arr = JSONArray(body)
                if (arr.length() == 0) {
                    handler.post {
                        statusView.text = "Опубликованных релизов пока нет"
                    }
                    return@execute
                }

                val latest = arr.getJSONObject(0)
                val tag = latest.optString("tag_name", "").removePrefix("v")
                val assets = latest.optJSONArray("assets")
                var apkUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val name = a.optString("name", "")
                        if (name.endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", "")
                            break
                        }
                    }
                }

                val current = getCurrentVersionName().removePrefix("v")
                if (apkUrl.isEmpty()) {
                    handler.post {
                        statusView.text = "Релиз $tag найден, но APK не прикреплён"
                    }
                    return@execute
                }

                if (tag == current) {
                    handler.post {
                        statusView.setTextColor(Color.parseColor("#3EE8B5"))
                        statusView.text = "Установлена свежая версия ($current)"
                    }
                    return@execute
                }

                handler.post {
                    statusView.setTextColor(Color.parseColor("#3EE8B5"))
                    statusView.text = "Скачивание версии $tag..."
                }

                val apkFile = File(cacheDir, "zigma-spark-wear-update.apk")
                val dlConn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 10000
                    readTimeout = 15000
                    setRequestProperty("User-Agent", "ZigmaSparkWear")
                }
                dlConn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        input.copyTo(output)
                    }
                }
                dlConn.disconnect()

                handler.post {
                    statusView.text = "Запуск установки $tag..."
                    installApkFile(apkFile)
                }
            } catch (e: Exception) {
                handler.post {
                    statusView.setTextColor(Color.parseColor("#EF4444"))
                    statusView.text = "Ошибка: ${e.message}"
                }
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
            lastDiagnosticText = "Ошибка установки: ${e.message}"
            showDiagBanner = true
            watchView.invalidate()
        }
    }

    private fun showFatalCrashScreen(t: Throwable) {
        try {
            val crashBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.BLACK)
                gravity = Gravity.CENTER
                setPadding(36, 40, 36, 40)
            }
            val msg = TextView(this).apply {
                text = "Сбой приложения:
${t.javaClass.simpleName}: ${t.message}"
                setTextColor(Color.parseColor("#EF4444"))
                textSize = 13f
                gravity = Gravity.CENTER
            }
            val upd = makeRoundButton("🔄 Обновить с GitHub", "#1E293B", "#FFFFFF") {
                showSettingsOverlay(isFirstSetup = false)
            }
            crashBox.addView(msg)
            crashBox.addView(upd, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 })
            setContentView(crashBox)
        } catch (_: Exception) {
        }
    }

    inner class RobotWatchView(context: Context) : View(context) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val startPath = Path()
        private val pausePath = Path()
        private val dockPath = Path()
        private val leftBrushPath = Path()
        private val rightBrushPath = Path()
        private val statusPillPath = Path()
        private val statusArcPath = Path()
        private val batTrackPath = Path()
        private val batProgressPath = Path()

        private var pressedZone: String = ""

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val size = minOf(width, height).toFloat()
            if (size <= 0f) return false
            val offsetX = (width - size) / 2f
            val offsetY = (height - size) / 2f
            val vx = ((event.x - offsetX) / size) * 240f
            val vy = ((event.y - offsetY) / size) * 240f

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    pressedZone = hitTestZone(vx, vy)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val upZone = hitTestZone(vx, vy)
                    val target = if (upZone == pressedZone) upZone else ""
                    pressedZone = ""
                    invalidate()
                    handleZoneClick(target)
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

        private fun hitTestZone(vx: Float, vy: Float): String {
            if (showDiagBanner && vx in 26f..214f && vy in 96f..144f) {
                return "diag_close"
            }
            if (vy >= 182f && vx in 48f..192f) {
                return "status"
            }
            val dx = vx - 120f
            val dy = vy - 120f
            val dist = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (dist <= 76f) {
                if (vy in 54f..132f) {
                    return "start"
                }
                if (vy in 132f..182f) {
                    return if (vx < 120f) "pause" else "dock"
                }
            }
            return ""
        }

        private fun handleZoneClick(zone: String) {
            when (zone) {
                "diag_close" -> {
                    showDiagBanner = false
                    invalidate()
                }
                "status" -> showSettingsOverlay(isFirstSetup = false)
                "start" -> sendRobotCommand("clean", "Старт уборки")
                "pause" -> sendRobotCommand("pause", "Пауза")
                "dock" -> sendRobotCommand("home", "На базу")
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(Color.BLACK)

            val size = minOf(width, height).toFloat()
            if (size <= 0f) return
            val scale = size / 240f
            val offsetX = (width - size) / 2f
            val offsetY = (height - size) / 2f

            canvas.save()
            canvas.translate(offsetX, offsetY)
            canvas.scale(scale, scale)

            val batColor = when {
                batteryPercent < 0 -> Color.parseColor("#3EE8B5")
                batteryPercent <= 15 -> Color.parseColor("#EF4444")
                batteryPercent <= 30 -> Color.parseColor("#FACC15")
                else -> Color.parseColor("#3EE8B5")
            }

            val statusAccent = when (connectionState) {
                "online" -> Color.parseColor("#3EE8B5")
                "sleep" -> Color.parseColor("#FACC15")
                else -> Color.parseColor("#EF4444")
            }

            // 1. Внешний трек дуги батареи (от 222° до 318° на радиусе 106 от центра 120,120)
            val batOval = RectF(14f, 14f, 226f, 226f)
            batTrackPath.reset()
            batTrackPath.addArc(batOval, 222f, 96f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 6f
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = Color.parseColor("#18201E")
            canvas.drawPath(batTrackPath, paint)

            // Активная дуга батареи
            val sweepFraction = if (batteryPercent < 0) 0f else (batteryPercent.coerceIn(0, 100) / 100f)
            if (sweepFraction > 0f) {
                batProgressPath.reset()
                batProgressPath.addArc(batOval, 222f, 96f * sweepFraction)
                paint.color = batColor
                canvas.drawPath(batProgressPath, paint)
            }

            // 2. Внешнее свечение контура робота (при Сне — янтарно-жёлтое, при Нет связи — красное)
            if (connectionState == "sleep" || connectionState == "offline") {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 7f
                paint.color = if (connectionState == "sleep") {
                    Color.parseColor("#55FACC15")
                } else {
                    Color.parseColor("#55EF4444")
                }
                canvas.drawCircle(120f, 118f, 70f, paint)
            }

            // 3. Капсула лидара сверху (y = 33..52, x = 94..146)
            val lidarRect = RectF(94f, 33f, 146f, 52f)
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#0D1211")
            canvas.drawRoundRect(lidarRect, 9.5f, 9.5f, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f
            paint.color = batColor
            canvas.drawRoundRect(lidarRect, 9.5f, 9.5f, paint)

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 10.2f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.color = batColor
            val batText = if (batteryPercent in 0..100) "$batteryPercent%" else "--%"
            canvas.drawText(batText, 120f, 46.2f, textPaint)

            // 4. Верхний купол "Старт" (точные кривые Безье 1-в-1 из эталона 240x240)
            startPath.reset()
            startPath.moveTo(51.5f, 126f)
            startPath.cubicTo(48f, 91f, 67f, 63f, 91f, 56f)
            startPath.cubicTo(99f, 53.5f, 106f, 57.5f, 120f, 57.5f)
            startPath.cubicTo(134f, 57.5f, 141f, 53.5f, 149f, 56f)
            startPath.cubicTo(173f, 63f, 192f, 91f, 188.5f, 126f)
            startPath.cubicTo(188f, 129.5f, 185.5f, 131f, 182f, 131f)
            startPath.lineTo(58f, 131f)
            startPath.cubicTo(54.5f, 131f, 52f, 129.5f, 51.5f, 126f)
            startPath.close()

            paint.style = Paint.Style.FILL
            val topGradColor = if (pressedZone == "start") "#2BC496" else "#3EE8B5"
            val botGradColor = if (pressedZone == "start") "#107E62" else "#16A37F"
            paint.shader = LinearGradient(
                120f, 55f, 120f, 131f,
                Color.parseColor(topGradColor),
                Color.parseColor(botGradColor),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(startPath, paint)
            paint.shader = null

            if (connectionState == "sleep" || connectionState == "offline") {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 2.2f
                paint.color = statusAccent
                canvas.drawPath(startPath, paint)
            }

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 16.5f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.color = Color.parseColor("#041610")
            canvas.drawText("Старт", 120f, 101f, textPaint)

            // 5. Нижняя левая кнопка "Пауза"
            pausePath.reset()
            pausePath.moveTo(54f, 136f)
            pausePath.lineTo(117.5f, 136f)
            pausePath.lineTo(117.5f, 179f)
            pausePath.cubicTo(85f, 178f, 60f, 161f, 54f, 136f)
            pausePath.close()

            paint.style = Paint.Style.FILL
            paint.color = if (pressedZone == "pause") Color.parseColor("#1D2624") else Color.parseColor("#0E1312")
            canvas.drawPath(pausePath, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.8f
            paint.color = if (connectionState == "sleep" || connectionState == "offline") {
                statusAccent
            } else {
                Color.parseColor("#23473E")
            }
            canvas.drawPath(pausePath, paint)

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 11.2f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.color = Color.parseColor("#E6ECEA")
            canvas.drawText("Пауза", 90f, 159f, textPaint)

            // 6. Нижняя правая кнопка "На базу"
            dockPath.reset()
            dockPath.moveTo(122.5f, 136f)
            dockPath.lineTo(186f, 136f)
            dockPath.cubicTo(180f, 161f, 155f, 178f, 122.5f, 179f)
            dockPath.close()

            paint.style = Paint.Style.FILL
            paint.color = if (pressedZone == "dock") Color.parseColor("#1D2624") else Color.parseColor("#0E1312")
            canvas.drawPath(dockPath, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.8f
            paint.color = if (connectionState == "sleep" || connectionState == "offline") {
                statusAccent
            } else {
                Color.parseColor("#23473E")
            }
            canvas.drawPath(dockPath, paint)

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 11.2f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.color = Color.parseColor("#E6ECEA")
            canvas.drawText("На базу", 150f, 159f, textPaint)

            // 7. Боковые щёточки (всегда мятно-зелёные)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.9f
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = Color.parseColor("#3EE8B5")

            leftBrushPath.reset()
            leftBrushPath.moveTo(53f, 133f)
            leftBrushPath.lineTo(39f, 126f)
            leftBrushPath.moveTo(53f, 133f)
            leftBrushPath.lineTo(38f, 136f)
            leftBrushPath.moveTo(53f, 133f)
            leftBrushPath.lineTo(44f, 145f)
            canvas.drawPath(leftBrushPath, paint)

            rightBrushPath.reset()
            rightBrushPath.moveTo(187f, 133f)
            rightBrushPath.lineTo(201f, 126f)
            rightBrushPath.moveTo(187f, 133f)
            rightBrushPath.lineTo(202f, 136f)
            rightBrushPath.moveTo(187f, 133f)
            rightBrushPath.lineTo(196f, 145f)
            canvas.drawPath(rightBrushPath, paint)

            // 8. Нижняя изогнутая плашка статуса (● В сети / ● Сон / ● Нет связи)
            statusPillPath.reset()
            statusPillPath.moveTo(77f, 185f)
            statusPillPath.quadTo(120f, 198f, 163f, 185f)
            statusPillPath.lineTo(157f, 200f)
            statusPillPath.quadTo(120f, 211f, 83f, 200f)
            statusPillPath.close()

            paint.style = Paint.Style.FILL
            paint.color = if (pressedZone == "status") Color.parseColor("#1C2220") else Color.parseColor("#111413")
            canvas.drawPath(statusPillPath, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.2f
            paint.color = Color.parseColor("#2A3230")
            canvas.drawPath(statusPillPath, paint)

            // Индикаторная точка и текст статуса
            paint.style = Paint.Style.FILL
            paint.color = statusAccent
            canvas.drawCircle(94f, 196.5f, 3.2f, paint)

            textPaint.textAlign = Paint.Align.LEFT
            textPaint.textSize = 9.4f
            textPaint.typeface = Typeface.DEFAULT_BOLD
            textPaint.color = Color.parseColor("#ECEFEF")
            canvas.drawText(statusLabelText, 101f, 199.5f, textPaint)

            // Нижняя светящаяся дуга статуса
            val bottomArcOval = RectF(14f, 14f, 226f, 226f)
            statusArcPath.reset()
            statusArcPath.addArc(bottomArcOval, 54f, 72f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 5f
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = statusAccent
            canvas.drawPath(statusArcPath, paint)

            // 9. Крупная диагностическая карточка поверх экрана при ошибке связи или отправке
            if (showDiagBanner && lastDiagnosticText.isNotEmpty()) {
                val diagRect = RectF(26f, 96f, 214f, 144f)
                paint.style = Paint.Style.FILL
                paint.color = Color.parseColor("#EE0B0E0D")
                canvas.drawRoundRect(diagRect, 14f, 14f, paint)

                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.8f
                paint.color = if (lastDiagnosticText.startsWith("✓")) {
                    Color.parseColor("#3EE8B5")
                } else {
                    Color.parseColor("#FACC15")
                }
                canvas.drawRoundRect(diagRect, 14f, 14f, paint)

                textPaint.textAlign = Paint.Align.CENTER
                textPaint.textSize = 9.5f
                textPaint.typeface = Typeface.DEFAULT_BOLD
                textPaint.color = Color.WHITE

                val maxChars = 26
                if (lastDiagnosticText.length <= maxChars) {
                    canvas.drawText(lastDiagnosticText, 120f, 123f, textPaint)
                } else {
                    val line1 = lastDiagnosticText.take(maxChars)
                    val line2 = lastDiagnosticText.drop(maxChars).take(maxChars)
                    canvas.drawText(line1, 120f, 116f, textPaint)
                    canvas.drawText(line2, 120f, 130f, textPaint)
                }
            }

            canvas.restore()
        }
    }
}
