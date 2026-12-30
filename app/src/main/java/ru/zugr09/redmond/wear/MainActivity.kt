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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var watchView: RobotWatchView

    private lateinit var overlayLayout: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var overlayTitle: TextView
    private lateinit var overlaySubtitle: TextView
    private lateinit var retryButton: TextView
    private lateinit var manualButton: TextView

    private lateinit var settingsOverlay: ScrollView
    private lateinit var settingsContainer: LinearLayout

    private lateinit var crashOverlay: ScrollView
    private lateinit var crashText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var poller: Runnable? = null
    private val isScanning = AtomicBoolean(false)

    private var currentBattery = 100
    private var currentStatus = "wait"

    companion object {
        private const val GITHUB_REPO = "zugr09/zigma-spark-wear"
        private const val CURRENT_VERSION = "v1.0.2"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setupGlobalCrashHandler()
        super.onCreate(savedInstanceState)

        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.statusBarColor = Color.BLACK
            window.navigationBarColor = Color.BLACK
        } catch (_: Exception) {}

        prefs = getSharedPreferences("zigma_wear_prefs", Context.MODE_PRIVATE)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        watchView = RobotWatchView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            onActionClick = { cmd -> sendRobotCommand(cmd) }
            onStatusClick = { openSettingsPanel() }
        }
        root.addView(watchView)

        overlayLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(44, 36, 44, 36)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        progressBar = ProgressBar(this).apply {
            try {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#22E58B"))
            } catch (_: Exception) {}
        }

        overlayTitle = TextView(this).apply {
            text = "Поиск робота..."
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 6)
        }

        overlaySubtitle = TextView(this).apply {
            text = "Сканируем сеть (8765)"
            setTextColor(Color.parseColor("#9AA0A6"))
            textSize = 11f
            gravity = Gravity.CENTER
        }

        retryButton = TextView(this).apply {
            text = "Повторить"
            setTextColor(Color.BLACK)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setBackgroundColor(Color.parseColor("#22E58B"))
            setPadding(32, 14, 32, 14)
            visibility = View.GONE
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 18
            layoutParams = lp
            setOnClickListener { startDiscovery() }
        }

        manualButton = TextView(this).apply {
            text = "Ввести IP / домен"
            setTextColor(Color.WHITE)
            textSize = 11f
            setBackgroundColor(Color.parseColor("#181C1A"))
            setPadding(28, 12, 28, 12)
            visibility = View.GONE
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 10
            layoutParams = lp
            setOnClickListener { openSettingsPanel() }
        }

        overlayLayout.addView(progressBar)
        overlayLayout.addView(overlayTitle)
        overlayLayout.addView(overlaySubtitle)
        overlayLayout.addView(retryButton)
        overlayLayout.addView(manualButton)
        root.addView(overlayLayout)

        settingsOverlay = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        settingsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.BLACK)
            setPadding(42, 46, 42, 54)
        }
        settingsOverlay.addView(settingsContainer)
        root.addView(settingsOverlay)

        crashOverlay = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        crashText = TextView(this).apply {
            setTextColor(Color.parseColor("#FF5252"))
            textSize = 11f
            setPadding(36, 44, 36, 44)
        }
        crashOverlay.addView(crashText)
        root.addView(crashOverlay)

        setContentView(root)
        startDiscovery()
    }

    private fun setupGlobalCrashHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val trace = sw.toString().take(800)
                runOnUiThread {
                    crashText.text = "Ошибка запуска:\n$trace"
                    crashOverlay.visibility = View.VISIBLE
                }
                Thread.sleep(3000)
            } catch (_: Exception) {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun buildBaseUrl(raw: String): String {
        val clean = raw.trim().trimEnd('/')
        return when {
            clean.startsWith("http://") || clean.startsWith("https://") -> clean
            clean.any { it.isLetter() } -> "https://$clean"
            clean.contains(":") -> "http://$clean"
            else -> "http://$clean:8765"
        }
    }

    private fun startDiscovery() {
        if (!isScanning.compareAndSet(false, true)) return

        settingsOverlay.visibility = View.GONE
        overlayLayout.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        retryButton.visibility = View.GONE
        manualButton.visibility = View.GONE
        overlayTitle.text = "Подключение..."
        overlaySubtitle.text = "Проверяем адрес"

        val savedIp = prefs.getString("saved_ip", null)

        Thread {
            val found = AtomicBoolean(false)
            val executor = Executors.newFixedThreadPool(32)

            try {
                if (!savedIp.isNullOrBlank()) {
                    found.set(true)
                    runOnUiThread {
                        isScanning.set(false)
                        overlayLayout.visibility = View.GONE
                        startPolling()
                    }
                    executor.shutdownNow()
                    return@Thread
                }

                val subnet = detectLocalSubnet() ?: "192.168.1"
                runOnUiThread {
                    overlaySubtitle.text = "Сканируем $subnet.1–254"
                }

                for (i in 1..254) {
                    val host = "$subnet.$i"
                    executor.execute {
                        if (found.get()) return@execute
                        if (checkPortOpen(host, 8765, 450)) {
                            if (found.compareAndSet(false, true)) {
                                prefs.edit().putString("saved_ip", host).apply()
                                runOnUiThread {
                                    isScanning.set(false)
                                    onRobotFound(host)
                                }
                                executor.shutdownNow()
                            }
                        }
                    }
                }

                executor.shutdown()
                var waited = 0
                while (!executor.isTerminated && waited < 5500 && !found.get()) {
                    Thread.sleep(150)
                    waited += 150
                }

                if (!found.get()) {
                    runOnUiThread {
                        isScanning.set(false)
                        progressBar.visibility = View.GONE
                        overlayTitle.text = "Робот не найден"
                        overlaySubtitle.text = "Проверьте Wi-Fi или введите IP"
                        retryButton.visibility = View.VISIBLE
                        manualButton.visibility = View.VISIBLE
                    }
                }
            } catch (_: Exception) {
                isScanning.set(false)
            } finally {
                isScanning.set(false)
            }
        }.start()
    }

    private fun onRobotFound(ip: String) {
        prefs.edit().putString("saved_ip", ip).apply()
        val savedPass = prefs.getString("saved_pass", "") ?: ""
        overlayLayout.visibility = View.GONE
        if (savedPass.isBlank()) {
            openPasswordSetupPanel(ip)
        } else {
            startPolling()
        }
    }

    private fun openPasswordSetupPanel(ip: String) {
        settingsContainer.removeAllViews()

        val title = TextView(this).apply {
            text = "Найден $ip"
            setTextColor(Color.parseColor("#22E58B"))
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 8)
        }

        val sub = TextView(this).apply {
            text = "Введите ключ доступа
(если пароль не задан — нажмите Войти)"
            setTextColor(Color.parseColor("#9AA0A6"))
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 14)
        }

        val passInput = EditText(this).apply {
            hint = "Ключ / пароль"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#777777"))
            setBackgroundColor(Color.parseColor("#161A18"))
            setPadding(22, 18, 22, 18)
            textSize = 13f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val saveBtn = TextView(this).apply {
            text = "Войти"
            setTextColor(Color.BLACK)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#22E58B"))
            setPadding(24, 16, 24, 16)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 16
            layoutParams = lp
            setOnClickListener {
                val pwd = passInput.text.toString().trim()
                prefs.edit().putString("saved_pass", pwd).apply()
                settingsOverlay.visibility = View.GONE
                startPolling()
            }
        }

        settingsContainer.addView(title)
        settingsContainer.addView(sub)
        settingsContainer.addView(passInput)
        settingsContainer.addView(saveBtn)
        settingsOverlay.visibility = View.VISIBLE
        settingsOverlay.scrollTo(0, 0)
    }

    private fun openSettingsPanel() {
        settingsContainer.removeAllViews()

        val savedAddr = prefs.getString("saved_ip", "") ?: ""
        val displayAddr = when {
            savedAddr.isBlank() -> "Не задан"
            savedAddr.contains(":") || savedAddr.any { it.isLetter() } -> savedAddr
            else -> "$savedAddr:8765"
        }

        val header = TextView(this).apply {
            text = "Настройки ($CURRENT_VERSION)"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 6)
        }

        val currentLabel = TextView(this).apply {
            text = "Адрес: $displayAddr"
            setTextColor(Color.parseColor("#22E58B"))
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 12)
        }

        val ipInput = EditText(this).apply {
            hint = "IP или домен (10.10.0.56)"
            setText(savedAddr)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#666666"))
            setBackgroundColor(Color.parseColor("#161A18"))
            setPadding(20, 16, 20, 16)
            textSize = 12f
        }

        val passInput = EditText(this).apply {
            hint = "Ключ доступа (Bearer)"
            setText(prefs.getString("saved_pass", ""))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#666666"))
            setBackgroundColor(Color.parseColor("#161A18"))
            setPadding(20, 16, 20, 16)
            textSize = 12f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 10
            layoutParams = lp
        }

        val saveBtn = TextView(this).apply {
            text = "Сохранить"
            setTextColor(Color.BLACK)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#22E58B"))
            setPadding(20, 16, 20, 16)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 14
            layoutParams = lp
            setOnClickListener {
                val rawAddr = ipInput.text.toString().trim().trimEnd('/')
                val newPass = passInput.text.toString().trim()
                prefs.edit().putString("saved_ip", rawAddr).putString("saved_pass", newPass).apply()
                settingsOverlay.visibility = View.GONE
                if (rawAddr.isNotEmpty()) {
                    overlayLayout.visibility = View.GONE
                    startPolling()
                }
            }
        }

        val scanBtn = TextView(this).apply {
            text = "🔍 Автопоиск (8765)"
            setTextColor(Color.parseColor("#22E58B"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#13241D"))
            setPadding(20, 15, 20, 15)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 10
            layoutParams = lp
            setOnClickListener {
                val pwd = passInput.text.toString().trim()
                prefs.edit().putString("saved_pass", pwd).remove("saved_ip").apply()
                settingsOverlay.visibility = View.GONE
                startDiscovery()
            }
        }

        val updateStatusText = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#FACC15"))
            textSize = 11f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, 8, 0, 2)
        }

        val updateBtn = TextView(this).apply {
            text = "🔄 Обновить с GitHub"
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#1E242B"))
            setPadding(20, 15, 20, 15)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 10
            layoutParams = lp
        }
        updateBtn.setOnClickListener {
            checkAndInstallUpdate(updateBtn, updateStatusText)
        }

        val closeBtn = TextView(this).apply {
            text = "Закрыть"
            setTextColor(Color.parseColor("#9AA0A6"))
            textSize = 12f
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#141414"))
            setPadding(20, 14, 20, 14)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 10
            layoutParams = lp
            setOnClickListener {
                settingsOverlay.visibility = View.GONE
            }
        }

        settingsContainer.addView(header)
        settingsContainer.addView(currentLabel)
        settingsContainer.addView(ipInput)
        settingsContainer.addView(passInput)
        settingsContainer.addView(saveBtn)
        settingsContainer.addView(scanBtn)
        settingsContainer.addView(updateBtn)
        settingsContainer.addView(updateStatusText)
        settingsContainer.addView(closeBtn)

        settingsOverlay.visibility = View.VISIBLE
        settingsOverlay.scrollTo(0, 0)
    }

    private fun startPolling() {
        if (poller != null) return
        poller = object : Runnable {
            override fun run() {
                fetchRobotStatus()
                handler.postDelayed(this, 1800)
            }
        }
        handler.post(poller!!)
    }

    private fun stopPolling() {
        poller?.let { handler.removeCallbacks(it) }
        poller = null
    }

    private fun fetchRobotStatus() {
        val rawAddr = prefs.getString("saved_ip", "") ?: ""
        if (rawAddr.isBlank()) return
        val baseUrl = buildBaseUrl(rawAddr)
        val token = prefs.getString("saved_pass", "") ?: ""

        Thread {
            try {
                val url = URL("$baseUrl/api/status")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2000
                    readTimeout = 2000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("X-Zigma-Request", "1")
                    if (token.isNotEmpty()) {
                        setRequestProperty("Authorization", "Bearer $token")
                    }
                }
                val code = conn.responseCode
                if (code == 200) {
                    val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                    val json = JSONObject(body)

                    val bat = extractBatteryPercent(json)
                    val state = extractLinkAndSleepState(json)

                    runOnUiThread {
                        if (bat in 0..100) currentBattery = bat
                        currentStatus = state
                        watchView.updateState(currentBattery, currentStatus)
                    }
                } else {
                    runOnUiThread {
                        currentStatus = "offline"
                        watchView.updateState(currentBattery, currentStatus)
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
                runOnUiThread {
                    currentStatus = "offline"
                    watchView.updateState(currentBattery, currentStatus)
                }
            }
        }.start()
    }

    private fun extractBatteryPercent(json: JSONObject): Int {
        val keys = listOf("battery", "battery_percent", "battery_level", "soc", "charge")
        for (k in keys) {
            if (json.has(k)) {
                val v = json.optInt(k, -1)
                if (v in 0..100) return v
            }
        }
        val nested = json.optJSONObject("telemetry") ?: json.optJSONObject("status") ?: json.optJSONObject("robot")
        if (nested != null) {
            for (k in keys) {
                if (nested.has(k)) {
                    val v = nested.optInt(k, -1)
                    if (v in 0..100) return v
                }
            }
        }
        val m = Regex(""(?:battery|battery_percent|soc)"\s*:\s*(\d{1,3})").find(json.toString())
        return m?.groupValues?.get(1)?.toIntOrNull() ?: -1
    }

    private fun extractLinkAndSleepState(json: JSONObject): String {
        val src = json.optString("working_status_source", "")
        val work = json.optString("working_status", "").lowercase()
        val coreActive = json.optBoolean("core_active", true)
        if (!coreActive) return "offline"
        if (src.contains("cache") || work == "sleep" || work == "sleeping" || work == "standby") {
            return "sleep"
        }
        return "online"
    }

    private fun sendRobotCommand(cmd: String) {
        val rawAddr = prefs.getString("saved_ip", "") ?: ""
        if (rawAddr.isBlank()) {
            openSettingsPanel()
            return
        }
        val baseUrl = buildBaseUrl(rawAddr)
        val token = prefs.getString("saved_pass", "") ?: ""

        val payloadJson = when (cmd) {
            "start" -> """{"action":"clean","fan_power":2}"""
            "pause" -> """{"action":"pause"}"""
            "dock" -> """{"action":"home"}"""
            else -> return
        }
        val label = when (cmd) {
            "start" -> "Старт"
            "pause" -> "Пауза"
            "dock" -> "На базу"
            else -> cmd
        }

        Thread {
            try {
                val url = URL("$baseUrl/api/commands")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 2500
                    readTimeout = 2500
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "*/*")
                    setRequestProperty("X-Zigma-Request", "1")
                    if (token.isNotEmpty()) {
                        setRequestProperty("Authorization", "Bearer $token")
                    }
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(payloadJson)
                    it.flush()
                }
                val code = conn.responseCode
                conn.disconnect()

                runOnUiThread {
                    if (code in 200..299) {
                        Toast.makeText(this, "$label ✓", Toast.LENGTH_SHORT).show()
                        handler.postDelayed({ fetchRobotStatus() }, 400)
                    } else if (code == 401 || code == 403) {
                        Toast.makeText(this, "Неверный ключ доступа", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Ошибка команды ($code)", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "$label: нет связи", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun checkAndInstallUpdate(btn: TextView, statusView: TextView) {
        btn.isEnabled = false
        statusView.visibility = View.VISIBLE
        statusView.setTextColor(Color.parseColor("#FACC15"))
        statusView.text = "Проверяем релизы GitHub..."

        Thread {
            try {
                val apiUrl = URL("https://api.github.com/repos/$GITHUB_REPO/releases")
                val conn = (apiUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "ZigmaSparkWear")
                }

                val code = conn.responseCode
                if (code != 200) {
                    runOnUiThread {
                        btn.isEnabled = true
                        statusView.setTextColor(Color.parseColor("#FF5252"))
                        statusView.text = "Ошибка GitHub ($code)"
                    }
                    return@Thread
                }

                val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                val tagMatch = Regex(""tag_name"\s*:\s*"([^"]+)"").find(body)
                val apkMatch = Regex(""browser_download_url"\s*:\s*"([^"]+\.apk)"").find(body)

                val latestTag = tagMatch?.groupValues?.get(1) ?: ""
                val apkUrl = apkMatch?.groupValues?.get(1) ?: ""

                if (apkUrl.isEmpty()) {
                    runOnUiThread {
                        btn.isEnabled = true
                        statusView.setTextColor(Color.parseColor("#9AA0A6"))
                        statusView.text = "APK в релизах не найден"
                    }
                    return@Thread
                }

                runOnUiThread {
                    statusView.setTextColor(Color.parseColor("#22E58B"))
                    statusView.text = "Скачиваем $latestTag..."
                }

                val apkFile = File(cacheDir, "zigma-spark-wear-update.apk")
                if (apkFile.exists()) apkFile.delete()

                val dlConn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 20000
                    setRequestProperty("User-Agent", "ZigmaSparkWear")
                }

                dlConn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buf = ByteArray(8192)
                        var len: Int
                        while (input.read(buf).also { len = it } != -1) {
                            output.write(buf, 0, len)
                        }
                    }
                }

                runOnUiThread {
                    btn.isEnabled = true
                    statusView.text = "Запуск установки..."
                    installApkFile(apkFile)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    btn.isEnabled = true
                    statusView.setTextColor(Color.parseColor("#FF5252"))
                    statusView.text = "Нет сети / ошибка загрузки"
                }
            }
        }.start()
    }

    private fun installApkFile(apkFile: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                Toast.makeText(this, "Разрешите установку для Zigma Wear", Toast.LENGTH_LONG).show()
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                startActivity(permIntent)
                return
            }

            val apkUri = FileProvider.getUriForFile(
                this,
                "$packageName.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Не удалось открыть установщик", Toast.LENGTH_SHORT).show()
        }
    }

    private fun detectLocalSubnet(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            val parts = ip.split(".")
                            if (parts.size == 4) {
                                return "${parts[0]}.${parts[1]}.${parts[2]}"
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return null
    }

    private fun checkPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    override fun onResume() {
        super.onResume()
        if (prefs.getString("saved_ip", null) != null) {
            startPolling()
        }
    }

    override fun onPause() {
        super.onPause()
        stopPolling()
    }

    class RobotWatchView(context: Context) : View(context) {
        var onActionClick: ((String) -> Unit)? = null
        var onStatusClick: (() -> Unit)? = null

        private var battery = 100
        private var linkState = "wait"

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }

        private val arcBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#181C1A")
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val batArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val statusArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val bodyRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val startFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val secondaryFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val lidarStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val brushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1ED760")
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        fun updateState(bat: Int, state: String) {
            battery = bat.coerceIn(0, 100)
            linkState = state
            invalidate()
        }

        private fun mapX(vx: Float, scale: Float, ox: Float) = ox + vx * scale
        private fun mapY(vy: Float, scale: Float, oy: Float) = oy + vy * scale

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            canvas.drawRect(0f, 0f, w, h, bgPaint)

            val side = minOf(w, h)
            val scale = side / 480f
            val ox = (w - 480f * scale) / 2f
            val oy = (h - 480f * scale) / 2f

            val batColor = when {
                battery > 30 -> Color.parseColor("#22E58B")
                battery > 15 -> Color.parseColor("#FACC15")
                else -> Color.parseColor("#FF3B30")
            }

            val (statusColor, statusText, glowAlpha) = when (linkState) {
                "online" -> Triple(Color.parseColor("#22E58B"), "В сети", 0)
                "sleep" -> Triple(Color.parseColor("#FACC15"), "Сон", 135)
                "offline" -> Triple(Color.parseColor("#FF2A2A"), "Нет связи", 145)
                else -> Triple(Color.parseColor("#9AA0A6"), "Поиск...", 0)
            }

            // 1. Верхняя дуга батареи
            val arcRect = RectF(
                mapX(26f, scale, ox),
                mapY(26f, scale, oy),
                mapX(454f, scale, ox),
                mapY(454f, scale, oy)
            )
            arcBgPaint.strokeWidth = 10f * scale
            canvas.drawArc(arcRect, 200f, 140f, false, arcBgPaint)

            batArcPaint.color = batColor
            batArcPaint.strokeWidth = 10f * scale
            val sweepBat = 140f * (battery / 100f)
            if (sweepBat > 0.5f) {
                canvas.drawArc(arcRect, 200f, sweepBat, false, batArcPaint)
            }

            // 2. Нижняя дуга статуса связи
            canvas.drawArc(arcRect, 40f, 100f, false, arcBgPaint)
            statusArcPaint.color = statusColor
            statusArcPaint.strokeWidth = 10f * scale
            canvas.drawArc(arcRect, 40f, 100f, false, statusArcPaint)

            // 3. Свечение контура робота (Сон = жёлтый, Нет связи = красный)
            if (glowAlpha > 0) {
                glowPaint.color = statusColor
                glowPaint.alpha = glowAlpha
                glowPaint.maskFilter = BlurMaskFilter(18f * scale, BlurMaskFilter.Blur.OUTER)
                canvas.drawCircle(mapX(240f, scale, ox), mapY(236f, scale, oy), 166f * scale, glowPaint)
                glowPaint.maskFilter = null
            }

            // 4. Внешний тонкий контур корпуса
            bodyRimPaint.color = when (linkState) {
                "sleep" -> Color.parseColor("#99FACC15")
                "offline" -> Color.parseColor("#99FF2A2A")
                else -> Color.parseColor("#2A4D3E")
            }
            bodyRimPaint.strokeWidth = 2.5f * scale
            canvas.drawCircle(mapX(240f, scale, ox), mapY(236f, scale, oy), 166f * scale, bodyRimPaint)

            // 5. Верхний купол "Старт"
            val startPath = Path().apply {
                moveTo(mapX(76f, scale, ox), mapY(226f, scale, oy))
                arcTo(
                    RectF(mapX(76f, scale, ox), mapY(72f, scale, oy), mapX(404f, scale, ox), mapY(400f, scale, oy)),
                    183.5f, 173f, false
                )
                cubicTo(
                    mapX(332f, scale, ox), mapY(264f, scale, oy),
                    mapX(148f, scale, ox), mapY(264f, scale, oy),
                    mapX(76f, scale, ox), mapY(226f, scale, oy)
                )
                close()
            }
            startFillPaint.shader = LinearGradient(
                mapX(240f, scale, ox), mapY(72f, scale, oy),
                mapX(240f, scale, ox), mapY(260f, scale, oy),
                Color.parseColor("#3EE8B5"), Color.parseColor("#16A37F"),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(startPath, startFillPaint)
            startFillPaint.shader = null

            // 6. Капсула лидара (цвет батареи)
            val lidarRect = RectF(
                mapX(202f, scale, ox), mapY(95f, scale, oy),
                mapX(278f, scale, ox), mapY(117f, scale, oy)
            )
            bgPaint.color = Color.parseColor("#0D1F18")
            canvas.drawRoundRect(lidarRect, 11f * scale, 11f * scale, bgPaint)
            bgPaint.color = Color.BLACK

            lidarStrokePaint.color = batColor
            lidarStrokePaint.strokeWidth = 4f * scale
            canvas.drawRoundRect(lidarRect, 11f * scale, 11f * scale, lidarStrokePaint)

            // Текст "Старт"
            textPaint.color = Color.parseColor("#032419")
            textPaint.textSize = 37f * scale
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText("Старт", mapX(240f, scale, ox), mapY(188f, scale, oy), textPaint)

            // 7. Левая нижняя кнопка "Пауза"
            val pausePath = Path().apply {
                moveTo(mapX(76f, scale, ox), mapY(242f, scale, oy))
                cubicTo(
                    mapX(126f, scale, ox), mapY(267f, scale, oy),
                    mapX(182f, scale, ox), mapY(275f, scale, oy),
                    mapX(233f, scale, ox), mapY(276f, scale, oy)
                )
                lineTo(mapX(233f, scale, ox), mapY(399f, scale, oy))
                arcTo(
                    RectF(mapX(76f, scale, ox), mapY(72f, scale, oy), mapX(404f, scale, ox), mapY(400f, scale, oy)),
                    92.5f, 85f, false
                )
                close()
            }
            secondaryFillPaint.shader = LinearGradient(
                mapX(155f, scale, ox), mapY(242f, scale, oy),
                mapX(155f, scale, ox), mapY(400f, scale, oy),
                Color.parseColor("#1D2421"), Color.parseColor("#111614"),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(pausePath, secondaryFillPaint)
            canvas.drawPath(pausePath, bodyRimPaint)

            textPaint.color = Color.parseColor("#E6F4EE")
            textPaint.textSize = 20f * scale
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText("Пауза", mapX(166f, scale, ox), mapY(336f, scale, oy), textPaint)

            // 8. Правая нижняя кнопка "На базу"
            val dockPath = Path().apply {
                moveTo(mapX(247f, scale, ox), mapY(276f, scale, oy))
                cubicTo(
                    mapX(298f, scale, ox), mapY(275f, scale, oy),
                    mapX(354f, scale, ox), mapY(267f, scale, oy),
                    mapX(404f, scale, ox), mapY(242f, scale, oy)
                )
                arcTo(
                    RectF(mapX(76f, scale, ox), mapY(72f, scale, oy), mapX(404f, scale, ox), mapY(400f, scale, oy)),
                    2.5f, 85f, false
                )
                lineTo(mapX(247f, scale, ox), mapY(276f, scale, oy))
                close()
            }
            canvas.drawPath(dockPath, secondaryFillPaint)
            canvas.drawPath(dockPath, bodyRimPaint)
            secondaryFillPaint.shader = null

            canvas.drawText("На базу", mapX(314f, scale, ox), mapY(336f, scale, oy), textPaint)

            // 9. Боковые щёточки (остаются зелёными)
            brushPaint.strokeWidth = 3f * scale
            drawBrush(canvas, 114f, 344f, listOf(140.0, 200.0, 260.0), scale, ox, oy)
            drawBrush(canvas, 366f, 344f, listOf(40.0, -20.0, -80.0), scale, ox, oy)

            // 10. Нижняя интерактивная плашка статуса
            val pillRect = RectF(
                mapX(150f, scale, ox), mapY(406f, scale, oy),
                mapX(330f, scale, ox), mapY(444f, scale, oy)
            )
            pillFillPaint.color = when (linkState) {
                "sleep" -> Color.parseColor("#241F0A")
                "offline" -> Color.parseColor("#260C0C")
                else -> Color.parseColor("#111715")
            }
            canvas.drawRoundRect(pillRect, 19f * scale, 19f * scale, pillFillPaint)

            pillStrokePaint.color = statusColor
            pillStrokePaint.alpha = 150
            pillStrokePaint.strokeWidth = 2f * scale
            canvas.drawRoundRect(pillRect, 19f * scale, 19f * scale, pillStrokePaint)

            dotPaint.color = statusColor
            canvas.drawCircle(mapX(180f, scale, ox), mapY(425f, scale, oy), 5.5f * scale, dotPaint)

            textPaint.color = statusColor
            textPaint.textSize = 18.5f * scale
            textPaint.typeface = Typeface.DEFAULT_BOLD
            canvas.drawText(statusText, mapX(248f, scale, ox), mapY(431f, scale, oy), textPaint)
        }

        private fun drawBrush(canvas: Canvas, cx: Float, cy: Float, angles: List<Double>, scale: Float, ox: Float, oy: Float) {
            val sx = mapX(cx, scale, ox)
            val sy = mapY(cy, scale, oy)
            val r = 21f * scale
            for (deg in angles) {
                val rad = Math.toRadians(deg)
                val ex = sx + (r * cos(rad)).toFloat()
                val ey = sy + (r * sin(rad)).toFloat()
                canvas.drawLine(sx, sy, ex, ey, brushPaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) {
                val w = width.toFloat()
                val h = height.toFloat()
                val side = minOf(w, h)
                val scale = side / 480f
                val ox = (w - 480f * scale) / 2f
                val oy = (h - 480f * scale) / 2f

                val vx = (event.x - ox) / scale
                val vy = (event.y - oy) / scale

                when {
                    vy >= 395f -> {
                        onStatusClick?.invoke()
                        return true
                    }
                    vy in 70f..255f && vx in 75f..405f -> {
                        onActionClick?.invoke("start")
                        return true
                    }
                    vy in 256f..394f && vx in 75f..238f -> {
                        onActionClick?.invoke("pause")
                        return true
                    }
                    vy in 256f..394f && vx in 242f..405f -> {
                        onActionClick?.invoke("dock")
                        return true
                    }
                }
            }
            return true
        }
    }
}
