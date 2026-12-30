package ru.zugr09.redmond.wear

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min

class MainActivity : Activity() {

    private data class Strings(
        val start: String,
        val pause: String,
        val dock: String,
        val online: String,
        val sleep: String,
        val offline: String,
        val settingsTitle: String,
        val hostHint: String,
        val passHint: String,
        val saveBtn: String,
        val scanBtn: String,
        val updateBtn: String,
        val cancelBtn: String,
        val scanning: String,
        val foundMsg: String,
        val notFoundMsg: String,
        val checkingUpdate: String,
        val upToDate: String,
        val downloadingUpdate: String,
        val updateError: String
    )

    private fun getLocalizedStrings(): Strings {
        return when (Locale.getDefault().language.lowercase(Locale.ROOT)) {
            "ru" -> Strings(
                start = "Старт",
                pause = "Пауза",
                dock = "На базу",
                online = "В сети",
                sleep = "Сон",
                offline = "Нет связи",
                settingsTitle = "Настройки пылесоса",
                hostHint = "IP или домен (напр. 10.10.0.56)",
                passHint = "Пароль веб-панели",
                saveBtn = "Сохранить",
                scanBtn = "Найти по Wi-Fi",
                updateBtn = "Проверить обновление",
                cancelBtn = "Отмена",
                scanning = "Поиск пылесоса...",
                foundMsg = "Найден: ",
                notFoundMsg = "Пылесос не найден",
                checkingUpdate = "Проверка обновлений...",
                upToDate = "Установлена последняя версия",
                downloadingUpdate = "Загрузка обновления...",
                updateError = "Ошибка проверки обновлений"
            )
            "de" -> Strings(
                start = "Start",
                pause = "Pause",
                dock = "Basis",
                online = "Online",
                sleep = "Schlaf",
                offline = "Offline",
                settingsTitle = "Saugroboter-Einstellungen",
                hostHint = "IP oder Domain (z.B. 10.10.0.56)",
                passHint = "Web-Passwort",
                saveBtn = "Speichern",
                scanBtn = "WLAN-Suche",
                updateBtn = "Nach Updates suchen",
                cancelBtn = "Abbrechen",
                scanning = "Suche läuft...",
                foundMsg = "Gefunden: ",
                notFoundMsg = "Kein Roboter gefunden",
                checkingUpdate = "Suche nach Updates...",
                upToDate = "Aktuelle Version installiert",
                downloadingUpdate = "Update wird geladen...",
                updateError = "Update-Fehler"
            )
            "es" -> Strings(
                start = "Iniciar",
                pause = "Pausa",
                dock = "Base",
                online = "En línea",
                sleep = "Reposo",
                offline = "Sin red",
                settingsTitle = "Ajustes del robot",
                hostHint = "IP o dominio (ej. 10.10.0.56)",
                passHint = "Contraseña web",
                saveBtn = "Guardar",
                scanBtn = "Buscar Wi-Fi",
                updateBtn = "Buscar actualización",
                cancelBtn = "Cancelar",
                scanning = "Buscando robot...",
                foundMsg = "Encontrado: ",
                notFoundMsg = "Robot no encontrado",
                checkingUpdate = "Buscando actualizaciones...",
                upToDate = "Ya tienes la última versión",
                downloadingUpdate = "Descargando actualización...",
                updateError = "Error al buscar actualizaciones"
            )
            else -> Strings(
                start = "Start",
                pause = "Pause",
                dock = "Dock",
                online = "Online",
                sleep = "Sleep",
                offline = "Offline",
                settingsTitle = "Vacuum Settings",
                hostHint = "IP or domain (e.g. 10.10.0.56)",
                passHint = "Web panel password",
                saveBtn = "Save",
                scanBtn = "Scan Wi-Fi",
                updateBtn = "Check for updates",
                cancelBtn = "Cancel",
                scanning = "Scanning Wi-Fi...",
                foundMsg = "Found: ",
                notFoundMsg = "Vacuum not found",
                checkingUpdate = "Checking for updates...",
                upToDate = "You are on the latest version",
                downloadingUpdate = "Downloading update...",
                updateError = "Update check failed"
            )
        }
    }

    private enum class ConnState { ONLINE, SLEEP, OFFLINE }

    private val prefs by lazy { getSharedPreferences("zigma_wear_prefs", Context.MODE_PRIVATE) }
    private val executor = Executors.newCachedThreadPool()
    private val uiHandler = Handler(Looper.getMainLooper())

    private var batteryLevel: Int = 100
    private var connState: ConnState = ConnState.OFFLINE
    private var isSleepingFlag: Boolean = false
    private var workingDockEndpoint: String? = null
    private var lastTouchTime: Long = 0L

    private lateinit var watchView: RobotWatchView

    private val pollRunnable = object : Runnable {
        override fun run() {
            fetchStatus()
            uiHandler.postDelayed(this, 4500L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        watchView = RobotWatchView(this)
        setContentView(watchView)

        val savedHost = prefs.getString("host", "") ?: ""
        if (savedHost.isBlank()) {
            scanLanForVacuum(silent = false)
        }
    }

    override fun onResume() {
        super.onResume()
        uiHandler.removeCallbacks(pollRunnable)
        uiHandler.post(pollRunnable)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(pollRunnable)
    }

    private fun buildBaseUrl(rawHost: String): String {
        val h = rawHost.trim().removeSuffix("/")
        if (h.startsWith("http://") || h.startsWith("https://")) return h
        return if (h.contains(":")) "http://$h" else "http://$h:8765"
    }

    private fun applyAuth(conn: HttpURLConnection) {
        val pass = prefs.getString("password", "") ?: ""
        if (pass.isNotBlank()) {
            val token = Base64.encodeToString("admin:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            conn.setRequestProperty("Authorization", "Basic $token")
        }
    }

    private fun fetchStatus() {
        val host = prefs.getString("host", "") ?: ""
        if (host.isBlank()) {
            connState = ConnState.OFFLINE
            watchView.postInvalidate()
            return
        }

        executor.execute {
            try {
                val base = buildBaseUrl(host)
                val url = URL("$base/api/status")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2500
                    readTimeout = 2500
                    applyAuth(this)
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    val bat = json.optInt("battery", json.optInt("bat", batteryLevel)).coerceIn(0, 100)
                    val stateStr = json.optString("state", json.optString("status", "")).lowercase(Locale.ROOT)
                    val sleepBool = json.optBoolean("sleep", false) ||
                            json.optBoolean("is_sleeping", false) ||
                            stateStr.contains("sleep") ||
                            stateStr.contains("сон")

                    batteryLevel = bat
                    isSleepingFlag = sleepBool
                    connState = if (sleepBool) ConnState.SLEEP else ConnState.ONLINE
                } else {
                    connState = ConnState.OFFLINE
                }
                conn.disconnect()
            } catch (_: Exception) {
                connState = ConnState.OFFLINE
            }
            uiHandler.post { watchView.invalidate() }
        }
    }

    private fun sendCommand(action: String) {
        val host = prefs.getString("host", "") ?: ""
        if (host.isBlank()) {
            showSettingsDialog()
            return
        }

        executor.execute {
            val base = buildBaseUrl(host)
            when (action) {
                "start" -> {
                    val endpoints = listOf(
                        "/api/clean/start" to JSONObject(),
                        "/api/control" to JSONObject().put("command", "start"),
                        "/api/command" to JSONObject().put("action", "start")
                    )
                    tryPostSequence(base, endpoints)
                }
                "pause" -> {
                    val endpoints = listOf(
                        "/api/clean/pause" to JSONObject(),
                        "/api/clean/stop" to JSONObject(),
                        "/api/control" to JSONObject().put("command", "pause"),
                        "/api/command" to JSONObject().put("action", "pause")
                    )
                    tryPostSequence(base, endpoints)
                }
                "dock" -> {
                    val cached = workingDockEndpoint
                    val candidates = mutableListOf<Pair<String, JSONObject>>()
                    if (cached != null) {
                        candidates.add(cached to JSONObject())
                        candidates.add(cached to JSONObject().put("command", "dock"))
                    }
                    candidates.addAll(
                        listOf(
                            "/api/charge" to JSONObject(),
                            "/api/dock" to JSONObject(),
                            "/api/clean/dock" to JSONObject(),
                            "/api/home" to JSONObject(),
                            "/api/control" to JSONObject().put("command", "dock"),
                            "/api/control" to JSONObject().put("command", "charge"),
                            "/api/command" to JSONObject().put("action", "dock")
                        )
                    )
                    for ((ep, payload) in candidates) {
                        if (postJson(base + ep, payload)) {
                            workingDockEndpoint = ep
                            break
                        }
                    }
                }
            }
            uiHandler.postDelayed({ fetchStatus() }, 700L)
        }
    }

    private fun tryPostSequence(base: String, list: List<Pair<String, JSONObject>>) {
        for ((ep, payload) in list) {
            if (postJson(base + ep, payload)) return
        }
    }

    private fun postJson(fullUrl: String, payload: JSONObject): Boolean {
        return try {
            val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2500
                readTimeout = 2500
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                applyAuth(this)
            }
            val bytes = payload.toString().toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (_: Exception) {
            false
        }
    }

    private fun scanLanForVacuum(silent: Boolean) {
        val s = getLocalizedStrings()
        if (!silent) {
            uiHandler.post { Toast.makeText(this, s.scanning, Toast.LENGTH_SHORT).show() }
        }
        executor.execute {
            val prefix = getLocalSubnetPrefix() ?: "192.168.1."
            var foundIp: String? = null
            val pool = Executors.newFixedThreadPool(24)
            val lock = Any()

            for (i in 2..254) {
                val ip = "$prefix$i"
                pool.execute {
                    if (foundIp != null) return@execute
                    if (isZigmaVacuum(ip)) {
                        synchronized(lock) {
                            if (foundIp == null) foundIp = ip
                        }
                    }
                }
            }
            pool.shutdown()
            while (!pool.isTerminated) {
                if (foundIp != null) {
                    pool.shutdownNow()
                    break
                }
                Thread.sleep(50)
            }

            val result = foundIp
            uiHandler.post {
                if (result != null) {
                    prefs.edit().putString("host", result).apply()
                    Toast.makeText(this, s.foundMsg + result, Toast.LENGTH_SHORT).show()
                    fetchStatus()
                } else if (!silent) {
                    Toast.makeText(this, s.notFoundMsg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getLocalSubnetPrefix(): String? {
        return try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val ipInt = wm.connectionInfo.ipAddress
            if (ipInt == 0) return null
            val b1 = ipInt and 0xff
            val b2 = (ipInt shr 8) and 0xff
            val b3 = (ipInt shr 16) and 0xff
            "$b1.$b2.$b3."
        } catch (_: Exception) {
            null
        }
    }

    private fun isZigmaVacuum(ip: String): Boolean {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, 8765), 350)
            }
        } catch (_: Exception) {
            return false
        }
        return try {
            val conn = (URL("http://$ip:8765/api/status").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 600
                readTimeout = 600
                applyAuth(this)
            }
            val code = conn.responseCode
            val serverHeader = (conn.getHeaderField("Server") ?: "").lowercase(Locale.ROOT)
            val body = if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }.lowercase(Locale.ROOT)
            } else {
                ""
            }
            conn.disconnect()
            if (serverHeader.contains("router") || serverHeader.contains("keenetic") || serverHeader.contains("openwrt")) {
                return false
            }
            code == 401 ||
                body.contains("battery") ||
                body.contains("zigma") ||
                body.contains("hoslam") ||
                body.contains("lidar")
        } catch (_: Exception) {
            false
        }
    }

    private fun showSettingsDialog() {
        val s = getLocalizedStrings()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 12)
        }

        val hostInput = EditText(this).apply {
            hint = s.hostHint
            setText(prefs.getString("host", "") ?: "")
            setSingleLine(true)
        }
        val passInput = EditText(this).apply {
            hint = s.passHint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString("password", "") ?: "")
            setSingleLine(true)
        }
        val infoLabel = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.LTGRAY)
            setPadding(0, 12, 0, 4)
            text = "v${getCurrentVersionName()}"
        }

        layout.addView(hostInput)
        layout.addView(passInput)
        layout.addView(infoLabel)

        AlertDialog.Builder(this)
            .setTitle(s.settingsTitle)
            .setView(layout)
            .setPositiveButton(s.saveBtn) { _, _ ->
                prefs.edit()
                    .putString("host", hostInput.text.toString().trim())
                    .putString("password", passInput.text.toString())
                    .apply()
                workingDockEndpoint = null
                fetchStatus()
            }
            .setNeutralButton(s.scanBtn) { _, _ ->
                scanLanForVacuum(silent = false)
            }
            .setNegativeButton(s.updateBtn) { _, _ ->
                checkForUpdates()
            }
            .show()
    }

    private fun getCurrentVersionName(): String {
        return try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.1"
        } catch (_: Exception) {
            "1.0.1"
        }
    }

    private fun checkForUpdates() {
        val s = getLocalizedStrings()
        Toast.makeText(this, s.checkingUpdate, Toast.LENGTH_SHORT).show()
        executor.execute {
            try {
                val url = URL("https://api.github.com/repos/zugr09/zigma-spark-wear/releases/latest")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                if (conn.responseCode in 200..299) {
                    val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    val tag = json.optString("tag_name", "")
                    val assets = json.optJSONArray("assets")
                    var apkUrl: String? = null
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val asset = assets.getJSONObject(i)
                            val name = asset.optString("name", "")
                            if (name.endsWith(".apk")) {
                                apkUrl = asset.optString("browser_download_url", "")
                                break
                            }
                        }
                    }
                    val lastTag = prefs.getString("installed_tag", "") ?: ""
                    if (!apkUrl.isNullOrBlank() && (tag != lastTag || tag == "latest-wear")) {
                        prefs.edit().putString("installed_tag", tag).apply()
                        uiHandler.post { downloadAndInstallApk(apkUrl) }
                    } else {
                        uiHandler.post {
                            Toast.makeText(this, s.upToDate, Toast.LENGTH_SHORT).show()
                        }
                    }
                } else {
                    uiHandler.post {
                        Toast.makeText(this, s.updateError, Toast.LENGTH_SHORT).show()
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
                uiHandler.post {
                    Toast.makeText(this, s.updateError, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun downloadAndInstallApk(apkUrl: String) {
        val s = getLocalizedStrings()
        Toast.makeText(this, s.downloadingUpdate, Toast.LENGTH_SHORT).show()
        val destFile = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "zigma-spark-wear-update.apk")
        if (destFile.exists()) destFile.delete()

        val request = DownloadManager.Request(Uri.parse(apkUrl)).apply {
            setTitle("Zigma Spark Wear")
            setDestinationUri(Uri.fromFile(destFile))
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        }
        val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val downloadId = dm.enqueue(request)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val id = intent?.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L) ?: -1L
                if (id == downloadId) {
                    try {
                        unregisterReceiver(this)
                    } catch (_: Exception) {
                    }
                    installApkFile(destFile)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE))
        }
    }

    private fun installApkFile(file: File) {
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private inner class RobotWatchView(context: Context) : View(context) {

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }

        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        private val startHitRect = RectF()
        private val pauseHitRect = RectF()
        private val dockHitRect = RectF()
        private val statusHitRect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val size = min(w, h)
            val cx = w / 2f
            val cy = h / 2f

            canvas.drawRect(0f, 0f, w, h, bgPaint)

            val s = getLocalizedStrings()

            val accentColor = when (connState) {
                ConnState.ONLINE -> Color.parseColor("#1DE9B6")
                ConnState.SLEEP -> Color.parseColor("#FFD54F")
                ConnState.OFFLINE -> Color.parseColor("#FF5252")
            }

            // 1px margin from bezel edge
            val outerStroke = size * 0.022f
            val outerRadius = (size / 2f) - 1f - (outerStroke / 2f)
            val outerOval = RectF(
                cx - outerRadius,
                cy - outerRadius,
                cx + outerRadius,
                cy + outerRadius
            )

            // Top Battery Arc
            arcPaint.strokeWidth = outerStroke
            val batFraction = (batteryLevel.coerceIn(0, 100)) / 100f
            val fullBatSweep = 104f
            val batSweep = fullBatSweep * batFraction
            val batStartAngle = -90f - (batSweep / 2f)

            if (batteryLevel > 30) {
                arcPaint.shader = LinearGradient(
                    cx - outerRadius * 0.8f,
                    cy - outerRadius,
                    cx + outerRadius * 0.8f,
                    cy - outerRadius * 0.4f,
                    Color.parseColor("#00E676"),
                    Color.parseColor("#29B6F6"),
                    Shader.TileMode.CLAMP
                )
            } else if (batteryLevel >= 15) {
                arcPaint.shader = null
                arcPaint.color = Color.parseColor("#FFD54F")
            } else {
                arcPaint.shader = null
                arcPaint.color = Color.parseColor("#FF5252")
            }
            if (batSweep > 0.5f) {
                canvas.drawArc(outerOval, batStartAngle, batSweep, false, arcPaint)
            }
            arcPaint.shader = null

            // Bottom Status Arc
            arcPaint.color = accentColor
            val bottomSweep = 76f
            canvas.drawArc(outerOval, 90f - bottomSweep / 2f, bottomSweep, false, arcPaint)

            // Battery Text + Lightning Bolt
            val batTextY = cy - size * 0.305f
            textPaint.textSize = size * 0.056f
            textPaint.color = Color.WHITE
            val batLabel = "$batteryLevel %"
            val textW = textPaint.measureText(batLabel)
            val boltSize = size * 0.046f
            val totalRowW = boltSize + size * 0.015f + textW
            val rowLeft = cx - totalRowW / 2f

            val boltPath = Path().apply {
                val bx = rowLeft + boltSize * 0.5f
                val by = batTextY - boltSize * 0.42f
                moveTo(bx + boltSize * 0.12f, by - boltSize * 0.45f)
                lineTo(bx - boltSize * 0.28f, by + boltSize * 0.05f)
                lineTo(bx - boltSize * 0.02f, by + boltSize * 0.05f)
                lineTo(bx - boltSize * 0.15f, by + boltSize * 0.48f)
                lineTo(bx + boltSize * 0.28f, by - boltSize * 0.04f)
                lineTo(bx + boltSize * 0.02f, by - boltSize * 0.04f)
                close()
            }
            fillPaint.shader = null
            fillPaint.color = Color.parseColor("#00E676")
            canvas.drawPath(boltPath, fillPaint)

            canvas.drawText(batLabel, rowLeft + boltSize + size * 0.015f + textW / 2f, batTextY, textPaint)

            // Lidar Turret Pill
            val lidarW = size * 0.20f
            val lidarH = size * 0.042f
            val lidarRect = RectF(
                cx - lidarW / 2f,
                cy - size * 0.255f,
                cx + lidarW / 2f,
                cy - size * 0.255f + lidarH
            )
            fillPaint.color = Color.parseColor("#0D2620")
            canvas.drawRoundRect(lidarRect, lidarH / 2f, lidarH / 2f, fillPaint)
            strokePaint.strokeWidth = size * 0.007f
            strokePaint.color = accentColor
            canvas.drawRoundRect(lidarRect, lidarH / 2f, lidarH / 2f, strokePaint)

            // Main Robot Body Dimensions
            val bodyW = size * 0.64f
            val bodyLeft = cx - bodyW / 2f
            val bodyRight = cx + bodyW / 2f
            val domeTop = cy - size * 0.185f
            val domeBottom = cy + size * 0.015f
            val splitGap = size * 0.014f
            val lowerTop = domeBottom + splitGap
            val lowerBottom = cy + size * 0.205f

            // Start Dome (Rounded top arch, slightly rounded bottom corners)
            val domePath = Path().apply {
                val rBottom = size * 0.028f
                moveTo(bodyLeft, domeBottom - rBottom)
                cubicTo(
                    bodyLeft, domeTop + (domeBottom - domeTop) * 0.18f,
                    cx - bodyW * 0.28f, domeTop,
                    cx, domeTop
                )
                cubicTo(
                    cx + bodyW * 0.28f, domeTop,
                    bodyRight, domeTop + (domeBottom - domeTop) * 0.18f,
                    bodyRight, domeBottom - rBottom
                )
                quadTo(bodyRight, domeBottom, bodyRight - rBottom, domeBottom)
                lineTo(bodyLeft + rBottom, domeBottom)
                quadTo(bodyLeft, domeBottom, bodyLeft, domeBottom - rBottom)
                close()
            }

            fillPaint.shader = LinearGradient(
                cx, domeTop,
                cx, domeBottom,
                Color.parseColor("#4EEAC3"),
                Color.parseColor("#17B890"),
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(domePath, fillPaint)
            fillPaint.shader = null

            strokePaint.strokeWidth = size * 0.007f
            strokePaint.color = Color.parseColor("#A7FFEB")
            canvas.drawPath(domePath, strokePaint)

            // Play Triangle Icon
            val triSize = size * 0.044f
            val triCy = domeTop + (domeBottom - domeTop) * 0.34f
            val triPath = Path().apply {
                moveTo(cx - triSize * 0.35f, triCy - triSize * 0.48f)
                lineTo(cx + triSize * 0.52f, triCy)
                lineTo(cx - triSize * 0.35f, triCy + triSize * 0.48f)
                close()
            }
            fillPaint.color = Color.parseColor("#06241C")
            canvas.drawPath(triPath, fillPaint)

            // Start Label
            textPaint.textSize = size * 0.056f
            textPaint.color = Color.parseColor("#06241C")
            canvas.drawText(s.start, cx, domeTop + (domeBottom - domeTop) * 0.78f, textPaint)

            startHitRect.set(bodyLeft - 8f, domeTop - 8f, bodyRight + 8f, domeBottom + splitGap * 0.45f)

            // Lower Left (Pause) & Lower Right (Dock)
            val halfW = (bodyW - splitGap) / 2f
            val outerCorner = size * 0.115f
            val innerCorner = size * 0.018f

            val pauseRect = RectF(bodyLeft, lowerTop, bodyLeft + halfW, lowerBottom)
            val pausePath = Path().apply {
                addRoundRect(
                    pauseRect,
                    floatArrayOf(
                        innerCorner, innerCorner,
                        innerCorner, innerCorner,
                        innerCorner, innerCorner,
                        outerCorner, outerCorner
                    ),
                    Path.Direction.CW
                )
            }
            fillPaint.color = Color.parseColor("#0D1715")
            canvas.drawPath(pausePath, fillPaint)
            strokePaint.strokeWidth = size * 0.007f
            strokePaint.color = accentColor
            canvas.drawPath(pausePath, strokePaint)

            val dockRect = RectF(bodyRight - halfW, lowerTop, bodyRight, lowerBottom)
            val dockPath = Path().apply {
                addRoundRect(
                    dockRect,
                    floatArrayOf(
                        innerCorner, innerCorner,
                        innerCorner, innerCorner,
                        outerCorner, outerCorner,
                        innerCorner, innerCorner
                    ),
                    Path.Direction.CW
                )
            }
            fillPaint.color = Color.parseColor("#0D1715")
            canvas.drawPath(dockPath, fillPaint)
            canvas.drawPath(dockPath, strokePaint)

            // Pause Icon (Yellow Bars)
            val pCx = pauseRect.centerX()
            val pIconCy = lowerTop + (lowerBottom - lowerTop) * 0.35f
            val barW = size * 0.014f
            val barH = size * 0.044f
            val barGap = size * 0.012f
            fillPaint.color = Color.parseColor("#FFD54F")
            canvas.drawRoundRect(
                RectF(pCx - barGap / 2f - barW, pIconCy - barH / 2f, pCx - barGap / 2f, pIconCy + barH / 2f),
                3f, 3f, fillPaint
            )
            canvas.drawRoundRect(
                RectF(pCx + barGap / 2f, pIconCy - barH / 2f, pCx + barGap / 2f + barW, pIconCy + barH / 2f),
                3f, 3f, fillPaint
            )

            // Pause Label
            textPaint.textSize = size * 0.043f
            textPaint.color = Color.WHITE
            canvas.drawText(s.pause, pCx, lowerTop + (lowerBottom - lowerTop) * 0.78f, textPaint)

            // Dock Icon (House Outline)
            val dCx = dockRect.centerX()
            val dIconCy = pIconCy
            val houseR = size * 0.024f
            val housePath = Path().apply {
                moveTo(dCx, dIconCy - houseR)
                lineTo(dCx + houseR, dIconCy - houseR * 0.1f)
                lineTo(dCx + houseR * 0.75f, dIconCy - houseR * 0.1f)
                lineTo(dCx + houseR * 0.75f, dIconCy + houseR * 0.85f)
                lineTo(dCx - houseR * 0.75f, dIconCy + houseR * 0.85f)
                lineTo(dCx - houseR * 0.75f, dIconCy - houseR * 0.1f)
                lineTo(dCx - houseR, dIconCy - houseR * 0.1f)
                close()
            }
            strokePaint.strokeWidth = size * 0.0075f
            strokePaint.color = Color.parseColor("#4EEAC3")
            canvas.drawPath(housePath, strokePaint)

            // Dock Label
            textPaint.textSize = size * 0.043f
            textPaint.color = Color.WHITE
            canvas.drawText(s.dock, dCx, lowerTop + (lowerBottom - lowerTop) * 0.78f, textPaint)

            pauseHitRect.set(pauseRect.left - 6f, pauseRect.top - splitGap * 0.45f, pauseRect.right - splitGap * 0.3f, pauseRect.bottom + 8f)
            dockHitRect.set(dockRect.left + splitGap * 0.3f, dockRect.top - splitGap * 0.45f, dockRect.right + 6f, dockRect.bottom + 8f)

            // Side Brushes (> and <)
            val brushY = cy + size * 0.015f
            val brushOffset = bodyW / 2f + size * 0.055f
            val brushSize = size * 0.026f
            strokePaint.strokeWidth = size * 0.008f
            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.color = Color.parseColor("#80CBC4")

            val leftBrush = Path().apply {
                moveTo(cx - brushOffset - brushSize * 0.4f, brushY - brushSize * 0.65f)
                lineTo(cx - brushOffset + brushSize * 0.45f, brushY)
                lineTo(cx - brushOffset - brushSize * 0.4f, brushY + brushSize * 0.65f)
            }
            canvas.drawPath(leftBrush, strokePaint)

            val rightBrush = Path().apply {
                moveTo(cx + brushOffset + brushSize * 0.4f, brushY - brushSize * 0.65f)
                lineTo(cx + brushOffset - brushSize * 0.45f, brushY)
                lineTo(cx + brushOffset + brushSize * 0.4f, brushY + brushSize * 0.65f)
            }
            canvas.drawPath(rightBrush, strokePaint)

            // Bottom Status Pill
            val statusText = when (connState) {
                ConnState.ONLINE -> s.online
                ConnState.SLEEP -> s.sleep
                ConnState.OFFLINE -> s.offline
            }
            textPaint.textSize = size * 0.042f
            val statusTextW = textPaint.measureText(statusText)
            val dotR = size * 0.013f
            val pillW = (statusTextW + dotR * 2f + size * 0.095f).coerceAtLeast(size * 0.30f)
            val pillH = size * 0.082f
            val pillTop = cy + size * 0.258f
            val pillRect = RectF(cx - pillW / 2f, pillTop, cx + pillW / 2f, pillTop + pillH)

            fillPaint.color = Color.parseColor("#0D1A17")
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, fillPaint)
            strokePaint.strokeWidth = size * 0.006f
            strokePaint.color = accentColor
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, strokePaint)

            val contentW = dotR * 2f + size * 0.024f + statusTextW
            val contentStartX = cx - contentW / 2f
            fillPaint.color = accentColor
            canvas.drawCircle(contentStartX + dotR, pillRect.centerY(), dotR, fillPaint)

            textPaint.color = Color.WHITE
            val textBaseline = pillRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(statusText, contentStartX + dotR * 2f + size * 0.024f + statusTextW / 2f, textBaseline, textPaint)

            statusHitRect.set(pillRect.left - 16f, pillRect.top - 10f, pillRect.right + 16f, pillRect.bottom + 18f)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) {
                val now = System.currentTimeMillis()
                if (now - lastTouchTime < 450L) return true
                lastTouchTime = now

                val x = event.x
                val y = event.y
                when {
                    startHitRect.contains(x, y) -> {
                        sendCommand("start")
                        return true
                    }
                    pauseHitRect.contains(x, y) -> {
                        sendCommand("pause")
                        return true
                    }
                    dockHitRect.contains(x, y) -> {
                        sendCommand("dock")
                        return true
                    }
                    statusHitRect.contains(x, y) -> {
                        showSettingsDialog()
                        return true
                    }
                }
            }
            return true
        }
    }
}
