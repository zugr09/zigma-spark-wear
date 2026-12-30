package ru.zugr09.redmond.wear

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.BlurMaskFilter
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
import android.text.InputType
import android.util.TypedValue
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
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var rootContainer: FrameLayout
    private lateinit var watchView: ZigmaWatchCanvasView
    private var settingsOverlay: ScrollView? = null
    private var errorOverlay: ScrollView? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newCachedThreadPool()
    private val isScanning = AtomicBoolean(false)
    private val isPolling = AtomicBoolean(false)

    private var currentIp: String = ""
    private var currentPort: Int = 8765
    private var currentKey: String = ""
    private var isHttps: Boolean = false

    private var batteryPct: Int = 82
    private var connState: String = "offline" // online, sleep, offline
    private var isRobotCleaning: Boolean = false
    private var statusDetailText: String = "Поиск..."

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (currentIp.isNotEmpty() && !isScanning.get()) {
                pollRobotStatus()
            }
            mainHandler.postDelayed(this, 2000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installCrashCatcher()
        super.onCreate(savedInstanceState)

        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Throwable) {
        }

        prefs = getSharedPreferences("zigma_wear_prefs", Context.MODE_PRIVATE)
        currentIp = prefs.getString("saved_ip", "") ?: ""
        currentPort = prefs.getInt("saved_port", 8765)
        currentKey = prefs.getString("saved_key", "") ?: ""
        isHttps = prefs.getBoolean("saved_https", false)

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        watchView = ZigmaWatchCanvasView(this)
        rootContainer.addView(
            watchView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(rootContainer)

        if (currentIp.isEmpty()) {
            startNetworkDiscovery()
        } else {
            connState = "sleep"
            statusDetailText = "Подключение..."
            watchView.invalidate()
            pollRobotStatus()
        }
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(pollRunnable)
        mainHandler.post(pollRunnable)
    }

    override fun onPause() {
        super.onPause()
        mainHandler.removeCallbacks(pollRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacks(pollRunnable)
        ioExecutor.shutdownNow()
    }

    private fun installCrashCatcher() {
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            val trace = sw.toString()
            try {
                runOnUiThread {
                    showCrashScreen(trace)
                }
            } catch (_: Throwable) {
                prevHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun showCrashScreen(trace: String) {
        if (errorOverlay != null) return
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            setPadding(dp(24), dp(28), dp(24), dp(36))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val title = TextView(this).apply {
            text = "Ошибка запуска"
            setTextColor(Color.parseColor("#FF5252"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val msg = TextView(this).apply {
            text = trace.take(900)
            setTextColor(Color.WHITE)
            textSize = 10f
            setPadding(0, dp(8), 0, dp(12))
        }
        val btnUpdate = makeStyledButton("🔄 Обновить с GitHub", "#16A37F", Color.BLACK) {
            checkGithubUpdate(null)
        }
        box.addView(title)
        box.addView(msg)
        box.addView(btnUpdate)
        scroll.addView(box)
        errorOverlay = scroll
        rootContainer.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun buildBaseUrl(ip: String = currentIp, port: Int = currentPort, https: Boolean = isHttps): String {
        val cleanHost = ip.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
        val scheme = if (https) "https" else "http"
        return if (cleanHost.contains(":")) {
            "$scheme://$cleanHost"
        } else if ((https && port == 443) || (!https && port == 80)) {
            "$scheme://$cleanHost"
        } else {
            "$scheme://$cleanHost:$port"
        }
    }

    private fun startNetworkDiscovery() {
        if (!isScanning.compareAndSet(false, true)) return
        connState = "sleep"
        statusDetailText = "Поиск в Wi-Fi..."
        watchView.invalidate()

        ioExecutor.execute {
            var foundIp: String? = null
            try {
                val prefix = getLocalSubnetPrefix()
                val candidates = ArrayList<String>()
                if (prefix != null) {
                    for (i in 1..254) {
                        candidates.add("$prefix.$i")
                    }
                } else {
                    for (sub in listOf("192.168.1", "192.168.0", "10.10.0")) {
                        for (i in 1..254) {
                            candidates.add("$sub.$i")
                        }
                    }
                }

                val chunkSize = 32
                for (startIdx in candidates.indices step chunkSize) {
                    if (foundIp != null) break
                    val endIdx = minOf(startIdx + chunkSize, candidates.size)
                    val batch = candidates.subList(startIdx, endIdx)
                    val threads = batch.map { ip ->
                        Thread {
                            if (foundIp == null && isPortOpen(ip, 8765, 220)) {
                                foundIp = ip
                            }
                        }.apply { start() }
                    }
                    threads.forEach { it.join(300) }
                }
            } catch (_: Throwable) {
            }

            mainHandler.post {
                isScanning.set(false)
                if (foundIp != null) {
                    currentIp = foundIp!!
                    currentPort = 8765
                    isHttps = false
                    prefs.edit()
                        .putString("saved_ip", currentIp)
                        .putInt("saved_port", currentPort)
                        .putBoolean("saved_https", false)
                        .apply()

                    connState = "online"
                    statusDetailText = currentIp
                    watchView.invalidate()
                    Toast.makeText(this, "Найден: $currentIp", Toast.LENGTH_SHORT).show()
                    if (currentKey.isEmpty()) {
                        showSettingsScreen(firstFound = true)
                    } else {
                        pollRobotStatus()
                    }
                } else {
                    connState = "offline"
                    statusDetailText = "Не найден"
                    watchView.invalidate()
                    Toast.makeText(this, "Робот не найден. Введите IP вручную", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun getLocalSubnetPrefix(): String? {
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt == 0) return null
            val b1 = ipInt and 0xff
            val b2 = (ipInt shr 8) and 0xff
            val b3 = (ipInt shr 16) and 0xff
            "$b1.$b2.$b3"
        } catch (_: Throwable) {
            null
        }
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun pollRobotStatus() {
        if (currentIp.isEmpty() || !isPolling.compareAndSet(false, true)) return
        ioExecutor.execute {
            try {
                val url = URL("${buildBaseUrl()}/api/status")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2500
                    readTimeout = 2500
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("X-Zigma-Request", "1")
                    if (currentKey.isNotEmpty()) {
                        setRequestProperty("Authorization", "Bearer $currentKey")
                    }
                }

                val code = conn.responseCode
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)

                    val bat = extractBattery(json)
                    val workStatus = json.optString("working_status", "").lowercase()
                    val stateCode = json.optInt("working_state_code", -1)
                    val coreActive = json.optBoolean("core_active", true)

                    val newState = when {
                        workStatus.contains("sleep") || workStatus.contains("standby") || workStatus.contains("idle") || stateCode == 2 -> "sleep"
                        !coreActive -> "sleep"
                        else -> "online"
                    }

                    val cleaningNow = workStatus.contains("clean") || workStatus.contains("work") || workStatus.contains("sweep") || workStatus.contains("mop") || stateCode == 1

                    mainHandler.post {
                        if (bat in 0..100) batteryPct = bat
                        connState = newState
                        isRobotCleaning = cleaningNow
                        statusDetailText = currentIp
                        watchView.invalidate()
                    }
                } else if (code == 401 || code == 403) {
                    mainHandler.post {
                        connState = "sleep"
                        statusDetailText = "Нужен ключ"
                        watchView.invalidate()
                    }
                } else {
                    mainHandler.post {
                        connState = "offline"
                        watchView.invalidate()
                    }
                }
                conn.disconnect()
            } catch (_: Throwable) {
                mainHandler.post {
                    connState = "offline"
                    watchView.invalidate()
                }
            } finally {
                isPolling.set(false)
            }
        }
    }

    private fun extractBattery(json: JSONObject): Int {
        val keys = listOf("battery", "battery_percent", "battery_level", "soc", "power")
        for (k in keys) {
            if (json.has(k)) {
                val v = json.optInt(k, -1)
                if (v in 0..100) return v
            }
        }
        val nested = json.optJSONObject("status") ?: json.optJSONObject("telemetry")
        if (nested != null) {
            for (k in keys) {
                if (nested.has(k)) {
                    val v = nested.optInt(k, -1)
                    if (v in 0..100) return v
                }
            }
        }
        return -1
    }

    private fun sendRobotCommand(actionName: String, labelRu: String) {
        if (currentIp.isEmpty()) {
            Toast.makeText(this, "Сначала укажите IP робота", Toast.LENGTH_SHORT).show()
            showSettingsScreen(firstFound = false)
            return
        }

        Toast.makeText(this, labelRu, Toast.LENGTH_SHORT).show()

        ioExecutor.execute {
            try {
                val url = URL("${buildBaseUrl()}/api/commands")
                val payload = JSONObject().apply {
                    put("action", actionName)
                    if (actionName == "clean") {
                        put("fan_power", 2)
                    }
                }.toString()

                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 3000
                    readTimeout = 3000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("X-Zigma-Request", "1")
                    if (currentKey.isNotEmpty()) {
                        setRequestProperty("Authorization", "Bearer $currentKey")
                    }
                }

                conn.outputStream.use { os ->
                    os.write(payload.toByteArray(Charsets.UTF_8))
                }

                val code = conn.responseCode
                conn.disconnect()

                mainHandler.post {
                    if (code in 200..299) {
                        connState = "online"
                        if (actionName == "clean") isRobotCleaning = true
                        if (actionName == "pause" || actionName == "home") isRobotCleaning = false
                        watchView.invalidate()
                        mainHandler.postDelayed({ pollRobotStatus() }, 700L)
                    } else if (code == 401 || code == 403) {
                        Toast.makeText(this, "Неверный ключ доступа (401)", Toast.LENGTH_SHORT).show()
                        showSettingsScreen(firstFound = false)
                    } else {
                        Toast.makeText(this, "Ошибка команды: $code", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Throwable) {
                mainHandler.post {
                    connState = "offline"
                    watchView.invalidate()
                    Toast.makeText(this, "Нет связи с роботом", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showSettingsScreen(firstFound: Boolean) {
        closeSettingsScreen()

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#F5000000"))
            isFillViewport = true
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26), dp(26), dp(26), dp(42))
        }

        val title = TextView(this).apply {
            text = if (firstFound) "Робот найден!" else "Настройки связи"
            setTextColor(Color.parseColor("#3EE8B5"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }

        val subTitle = TextView(this).apply {
            text = if (currentIp.isNotEmpty()) "Текущий: ${buildBaseUrl()}" else "Адрес не задан"
            setTextColor(Color.parseColor("#AAAAAA"))
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, dp(3), 0, dp(10))
        }

        val ipInput = EditText(this).apply {
            hint = "IP или домен (10.10.0.56)"
            setText(currentIp)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#666666"))
            setBackgroundColor(Color.parseColor("#181A1F"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            textSize = 13f
            isSingleLine = true
        }

        val portInput = EditText(this).apply {
            hint = "Порт (8765)"
            setText(currentPort.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#666666"))
            setBackgroundColor(Color.parseColor("#181A1F"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            textSize = 13f
            isSingleLine = true
        }

        val keyInput = EditText(this).apply {
            hint = "Ключ доступа (Bearer)"
            setText(currentKey)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#666666"))
            setBackgroundColor(Color.parseColor("#181A1F"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            textSize = 13f
            isSingleLine = true
        }

        val updateStatusText = TextView(this).apply {
            text = "Версия: ${getCurrentVersionName()}"
            setTextColor(Color.parseColor("#888888"))
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(4))
        }

        val btnSave = makeStyledButton("Сохранить", "#2EE59D", Color.BLACK) {
            val rawHost = ipInput.text.toString().trim()
            val p = portInput.text.toString().trim().toIntOrNull() ?: 8765
            val k = keyInput.text.toString().trim()
            val useHttps = rawHost.startsWith("https://", ignoreCase = true)

            currentIp = rawHost.removePrefix("http://").removePrefix("https://").trimEnd('/')
            currentPort = p
            currentKey = k
            isHttps = useHttps

            prefs.edit()
                .putString("saved_ip", currentIp)
                .putInt("saved_port", currentPort)
                .putString("saved_key", currentKey)
                .putBoolean("saved_https", isHttps)
                .apply()

            closeSettingsScreen()
            pollRobotStatus()
        }

        val btnScan = makeStyledButton("🔍 Найти в Wi-Fi (8765)", "#1E222A", Color.WHITE) {
            closeSettingsScreen()
            startNetworkDiscovery()
        }

        val btnUpdate = makeStyledButton("🔄 Проверить обновление", "#1E222A", Color.parseColor("#3EE8B5")) {
            checkGithubUpdate(updateStatusText)
        }

        val btnClose = makeStyledButton("Закрыть", "#141414", Color.parseColor("#AAAAAA")) {
            closeSettingsScreen()
        }

        val lpField = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(6)
        }

        container.addView(title)
        container.addView(subTitle)
        container.addView(ipInput, lpField)
        container.addView(portInput, lpField)
        container.addView(keyInput, lpField)
        container.addView(btnSave, lpField)
        container.addView(btnScan, lpField)
        container.addView(updateStatusText)
        container.addView(btnUpdate, lpField)
        container.addView(btnClose, lpField)

        scroll.addView(container)
        settingsOverlay = scroll
        rootContainer.addView(
            scroll,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun closeSettingsScreen() {
        settingsOverlay?.let {
            rootContainer.removeView(it)
        }
        settingsOverlay = null
    }

    private fun makeStyledButton(label: String, bgHex: String, textColor: Int, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(textColor)
            setBackgroundColor(Color.parseColor(bgHex))
            textSize = 12f
            isAllCaps = false
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener { onClick() }
        }
    }

    private fun getCurrentVersionName(): String {
        return try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Throwable) {
            "1.0.0"
        }
    }

    private fun checkGithubUpdate(statusLabel: TextView?) {
        mainHandler.post {
            statusLabel?.text = "Проверка GitHub..."
            Toast.makeText(this, "Проверяю обновления...", Toast.LENGTH_SHORT).show()
        }

        ioExecutor.execute {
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
                    conn.disconnect()
                    mainHandler.post {
                        statusLabel?.text = "Релизы не найдены ($code)"
                        Toast.makeText(this, "Не удалось проверить ($code)", Toast.LENGTH_SHORT).show()
                    }
                    return@execute
                }

                val jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val releaseJson = JSONObject(jsonStr)
                val remoteTag = releaseJson.optString("tag_name", "").removePrefix("v")
                val localVer = getCurrentVersionName().removePrefix("v")

                var apkUrl = ""
                val assets = releaseJson.optJSONArray("assets")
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
                        statusLabel?.text = "APK в релизе не найден"
                    }
                    return@execute
                }

                if (remoteTag.isNotEmpty() && remoteTag == localVer) {
                    mainHandler.post {
                        statusLabel?.text = "Установлена свежая v$localVer"
                        Toast.makeText(this, "У вас уже последняя версия", Toast.LENGTH_SHORT).show()
                    }
                    return@execute
                }

                mainHandler.post {
                    statusLabel?.text = "Скачивание v$remoteTag..."
                    Toast.makeText(this, "Скачиваю v$remoteTag...", Toast.LENGTH_SHORT).show()
                }

                downloadAndInstallApk(apkUrl, statusLabel)
            } catch (e: Throwable) {
                mainHandler.post {
                    statusLabel?.text = "Ошибка сети при обновлении"
                    Toast.makeText(this, "Ошибка проверки обновлений", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun downloadAndInstallApk(apkUrl: String, statusLabel: TextView?) {
        try {
            val url = URL(apkUrl)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 8000
                readTimeout = 15000
                setRequestProperty("User-Agent", "ZigmaSparkWear")
            }

            val outFile = File(cacheDir, "zigma-spark-wear-update.apk")
            if (outFile.exists()) outFile.delete()

            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            conn.disconnect()

            mainHandler.post {
                statusLabel?.text = "Запуск установки..."
                val uri: Uri = FileProvider.getUriForFile(
                    this,
                    "$packageName.fileprovider",
                    outFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(installIntent)
            }
        } catch (_: Throwable) {
            mainHandler.post {
                statusLabel?.text = "Ошибка установки APK"
                Toast.makeText(this, "Не удалось запустить установщик", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    override fun onBackPressed() {
        if (settingsOverlay != null) {
            closeSettingsScreen()
        } else {
            super.onBackPressed()
        }
    }

    inner class ZigmaWatchCanvasView(context: Context) : View(context) {

        private val paintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }

        private val paintTrackArc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#181A1F")
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val paintBatteryArc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val paintBottomArc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val paintGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val paintStartFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val paintLowerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#131518")
            style = Paint.Style.FILL
        }

        private val paintLowerStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val paintBrush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#26C281")
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val paintLidarFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0A0C0E")
            style = Paint.Style.FILL
        }

        private val paintLidarStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val paintTextDark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#04160F")
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        private val paintTextLight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E5E7EB")
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        private val paintTextBattery = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        private val paintPillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111317")
            style = Paint.Style.FILL
        }

        private val paintPillStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val paintDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val pathStart = Path()
        private val pathPause = Path()
        private val pathBase = Path()
        private val arcBounds = RectF()
        private val lidarBounds = RectF()
        private val pillBounds = RectF()

        private var activeTouchZone: String = ""

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        private fun getBatteryColor(pct: Int): Int {
            return when {
                pct > 30 -> Color.parseColor("#2EE59D")
                pct >= 15 -> Color.parseColor("#FACC15")
                else -> Color.parseColor("#EF4444")
            }
        }

        private fun getStateColor(state: String): Int {
            return when (state) {
                "online" -> Color.parseColor("#2EE59D")
                "sleep" -> Color.parseColor("#FACC15")
                else -> Color.parseColor("#EF4444")
            }
        }

        private fun getStateLabel(state: String): String {
            return when (state) {
                "online" -> "В сети"
                "sleep" -> "Сон"
                else -> "Нет связи"
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val cx = w / 2f
            val cy = h / 2f
            val size = minOf(w, h)
            val s = size / 360f // базовая шкала 360x360

            canvas.drawRect(0f, 0f, w, h, paintBg)

            val batColor = getBatteryColor(batteryPct)
            val stColor = getStateColor(connState)

            // 1. Внешние дуги (верхняя - заряд, нижняя - статус связи)
            val arcRadius = 166f * s
            arcBounds.set(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius)
            val strokeArc = 8f * s
            paintTrackArc.strokeWidth = strokeArc
            paintBatteryArc.strokeWidth = strokeArc
            paintBatteryArc.color = batColor
            paintBottomArc.strokeWidth = strokeArc
            paintBottomArc.color = stColor

            // Верхняя дуга: от -142 град (левый верх) по часовой стрелке на 104 град
            canvas.drawArc(arcBounds, -142f, 104f, false, paintTrackArc)
            val batSweep = 104f * (batteryPct.coerceIn(0, 100) / 100f)
            if (batSweep > 0.5f) {
                canvas.drawArc(arcBounds, -142f, batSweep, false, paintBatteryArc)
            }

            // Нижняя дуга: от 52 град до 128 град (76 град)
            canvas.drawArc(arcBounds, 52f, 76f, false, paintBottomArc)

            // Координаты корпуса робота (центр на 180,180 в сетке 360)
            fun gx(x: Float) = cx + (x - 180f) * s
            fun gy(y: Float) = cy + (y - 180f) * s

            // 2. Построение геометрии купола "Старт" и нижних кнопок "Пауза" / "На базу"
            pathStart.reset()
            pathStart.moveTo(gx(66f), gy(184f))
            pathStart.cubicTo(gx(66f), gy(105f), gx(114f), gy(68f), gx(180f), gy(68f))
            pathStart.cubicTo(gx(246f), gy(68f), gx(294f), gy(105f), gx(294f), gy(184f))
            pathStart.cubicTo(gx(294f), gy(191f), gx(288f), gy(195f), gx(280f), gy(195f))
            pathStart.lineTo(gx(80f), gy(195f))
            pathStart.cubicTo(gx(72f), gy(195f), gx(66f), gy(191f), gx(66f), gy(184f))
            pathStart.close()

            pathPause.reset()
            pathPause.moveTo(gx(68f), gy(204f))
            pathPause.lineTo(gx(175f), gy(204f))
            pathPause.lineTo(gx(175f), gy(284f))
            pathPause.cubicTo(gx(116f), gy(282f), gx(74f), gy(248f), gx(68f), gy(204f))
            pathPause.close()

            pathBase.reset()
            pathBase.moveTo(gx(185f), gy(204f))
            pathBase.lineTo(gx(292f), gy(204f))
            pathBase.cubicTo(gx(286f), gy(248f), gx(244f), gy(282f), gx(185f), gy(284f))
            pathBase.close()

            // 3. Свечение контура робота (мягкое янтарно-жёлтое при Сне, красное при Нет связи, мятное при В сети)
            paintGlow.strokeWidth = if (connState == "online") 3.5f * s else 5.5f * s
            paintGlow.color = when (connState) {
                "sleep" -> Color.argb(190, 250, 204, 21)
                "offline" -> Color.argb(190, 239, 68, 68)
                else -> Color.argb(90, 46, 229, 157)
            }
            paintGlow.maskFilter = BlurMaskFilter(8f * s, BlurMaskFilter.Blur.NORMAL)
            canvas.drawPath(pathStart, paintGlow)
            canvas.drawPath(pathPause, paintGlow)
            canvas.drawPath(pathBase, paintGlow)
            paintGlow.maskFilter = null

            // 4. Боковые щёточки (всегда аккуратные мятно-зелёные)
            paintBrush.strokeWidth = 3.2f * s
            // Левая щёточка
            canvas.drawLine(gx(66f), gy(190f), gx(44f), gy(176f), paintBrush)
            canvas.drawLine(gx(66f), gy(190f), gx(41f), gy(193f), paintBrush)
            canvas.drawLine(gx(66f), gy(190f), gx(47f), gy(209f), paintBrush)
            // Правая щёточка
            canvas.drawLine(gx(294f), gy(190f), gx(316f), gy(176f), paintBrush)
            canvas.drawLine(gx(294f), gy(190f), gx(319f), gy(193f), paintBrush)
            canvas.drawLine(gx(294f), gy(190f), gx(313f), gy(209f), paintBrush)

            // 5. Заливка купола "Старт" (всегда фирменный мятно-бирюзовый градиент)
            val startTop = if (activeTouchZone == "start") Color.parseColor("#2AD19E") else Color.parseColor("#3EE8B5")
            val startBot = if (activeTouchZone == "start") Color.parseColor("#118566") else Color.parseColor("#16A37F")
            paintStartFill.shader = LinearGradient(
                cx, gy(68f), cx, gy(195f),
                startTop, startBot, Shader.TileMode.CLAMP
            )
            canvas.drawPath(pathStart, paintStartFill)

            // 6. Нижние кнопки "Пауза" и "На базу"
            paintLowerStroke.strokeWidth = 2f * s
            paintLowerStroke.color = when (connState) {
                "sleep" -> Color.argb(140, 250, 204, 21)
                "offline" -> Color.argb(140, 239, 68, 68)
                else -> Color.parseColor("#252A32")
            }

            paintLowerFill.color = if (activeTouchZone == "pause") Color.parseColor("#1F242C") else Color.parseColor("#131518")
            canvas.drawPath(pathPause, paintLowerFill)
            canvas.drawPath(pathPause, paintLowerStroke)

            paintLowerFill.color = if (activeTouchZone == "base") Color.parseColor("#1F242C") else Color.parseColor("#131518")
            canvas.drawPath(pathBase, paintLowerFill)
            canvas.drawPath(pathBase, paintLowerStroke)

            // 7. Капсула лидара с зарядом батареи
            lidarBounds.set(gx(148f), gy(92f), gx(212f), gy(124f))
            val lidarRadius = 16f * s
            canvas.drawRoundRect(lidarBounds, lidarRadius, lidarRadius, paintLidarFill)
            paintLidarStroke.strokeWidth = 2.5f * s
            paintLidarStroke.color = batColor
            canvas.drawRoundRect(lidarBounds, lidarRadius, lidarRadius, paintLidarStroke)

            paintTextBattery.color = batColor
            paintTextBattery.textSize = 15f * s
            canvas.drawText("$batteryPct%", gx(180f), gy(113.5f), paintTextBattery)

            // 8. Надписи на кнопках робота
            paintTextDark.textSize = 23f * s
            val mainBtnLabel = if (isRobotCleaning) "Уборка..." else "Старт"
            canvas.drawText(mainBtnLabel, gx(180f), gy(166f), paintTextDark)

            paintTextLight.textSize = 15.5f * s
            canvas.drawText("Пауза", gx(128f), gy(243f), paintTextLight)
            canvas.drawText("На базу", gx(232f), gy(243f), paintTextLight)

            // 9. Нижняя капсула статуса (открывает настройки по нажатию)
            val pillW = 132f * s
            val pillH = 28f * s
            pillBounds.set(cx - pillW / 2f, gy(299f), cx + pillW / 2f, gy(299f) + pillH)
            val pillR = pillH / 2f
            paintPillBg.color = if (activeTouchZone == "status") Color.parseColor("#1D2128") else Color.parseColor("#111317")
            canvas.drawRoundRect(pillBounds, pillR, pillR, paintPillBg)

            paintPillStroke.strokeWidth = 1.6f * s
            paintPillStroke.color = Color.argb(120, Color.red(stColor), Color.green(stColor), Color.blue(stColor))
            canvas.drawRoundRect(pillBounds, pillR, pillR, paintPillStroke)

            val labelStr = getStateLabel(connState)
            paintTextLight.textSize = 12.5f * s
            val textW = paintTextLight.measureText(labelStr)
            val dotR = 4.2f * s
            val totalContentW = dotR * 2f + 6f * s + textW
            val startX = cx - totalContentW / 2f

            paintDot.color = stColor
            canvas.drawCircle(startX + dotR, pillBounds.centerY(), dotR, paintDot)
            canvas.drawText(labelStr, startX + dotR * 2f + 6f * s + textW / 2f, pillBounds.centerY() + 4.2f * s, paintTextLight)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return false

            val cx = w / 2f
            val cy = h / 2f
            val s = minOf(w, h) / 360f
            val vx = (event.x - cx) / s + 180f
            val vy = (event.y - cy) / s + 180f

            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    activeTouchZone = detectZone(vx, vy)
                    invalidate()
                    return activeTouchZone.isNotEmpty()
                }
                MotionEvent.ACTION_UP -> {
                    val releasedZone = detectZone(vx, vy)
                    if (releasedZone == activeTouchZone && releasedZone.isNotEmpty()) {
                        performClick()
                        when (releasedZone) {
                            "start" -> sendRobotCommand("clean", "Запуск уборки...")
                            "pause" -> sendRobotCommand("pause", "Пауза...")
                            "base" -> sendRobotCommand("home", "Возврат на базу...")
                            "status" -> showSettingsScreen(firstFound = false)
                        }
                    }
                    activeTouchZone = ""
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    activeTouchZone = ""
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            return super.performClick()
        }

        private fun detectZone(vx: Float, vy: Float): String {
            if (vy in 292f..342f && vx in 95f..265f) {
                return "status"
            }
            if (vx in 64f..296f && vy in 68f..198f) {
                return "start"
            }
            if (vx in 64f..178f && vy in 200f..288f) {
                return "pause"
            }
            if (vx in 182f..296f && vy in 200f..288f) {
                return "base"
            }
            return ""
        }
    }
}
