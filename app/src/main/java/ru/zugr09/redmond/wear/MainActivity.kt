package ru.zugr09.redmond.wear

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var rootLayout: FrameLayout
    private lateinit var uiWebView: WebView
    private lateinit var robotWebView: WebView

    private lateinit var overlayLayout: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var overlayTitle: TextView
    private lateinit var overlaySubtitle: TextView
    private lateinit var retryButton: TextView
    private lateinit var manualButton: TextView

    private var modalOverlay: FrameLayout? = null

    private val handler = Handler(Looper.getMainLooper())
    private var poller: Runnable? = null
    private val isScanning = AtomicBoolean(false)
    private val isUpdating = AtomicBoolean(false)

    private var currentBattery = 100
    private var currentStatus = "wait"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.statusBarColor = Color.BLACK
            window.navigationBarColor = Color.BLACK
        } catch (_: Exception) {}

        prefs = getSharedPreferences("zigma_wear_prefs", Context.MODE_PRIVATE)

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        robotWebView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(1, 1)
            alpha = 0f
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            try {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            } catch (_: Exception) {}
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectAutoLoginAndWatchers()
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        currentStatus = "offline"
                        pushStateToWatchUi()
                    }
                }

                override fun onReceivedHttpAuthRequest(
                    view: WebView?,
                    handler: HttpAuthHandler?,
                    host: String?,
                    realm: String?
                ) {
                    if (handler == null) return
                    val u = prefs.getString("proxy_user", "") ?: ""
                    val p = prefs.getString("proxy_pass", "") ?: ""
                    if (u.isNotEmpty() && p.isNotEmpty() && handler.useHttpAuthUsernamePassword()) {
                        handler.proceed(u, p)
                    } else {
                        handler.cancel()
                    }
                }
            }
        }
        rootLayout.addView(robotWebView)

        uiWebView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(WearBridge(), "WearBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pushStateToWatchUi()
                }
            }
            loadUrl("file:///android_asset/watch_ui.html")
        }
        rootLayout.addView(uiWebView)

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
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#22E58B"))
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
            setOnClickListener { showManualScreen() }
        }

        overlayLayout.addView(progressBar)
        overlayLayout.addView(overlayTitle)
        overlayLayout.addView(overlaySubtitle)
        overlayLayout.addView(retryButton)
        overlayLayout.addView(manualButton)
        rootLayout.addView(overlayLayout)

        setContentView(rootLayout)
        startDiscovery()
    }

    inner class WearBridge {
        @JavascriptInterface
        fun sendCommand(cmd: String) {
            runOnUiThread {
                executeRobotCommand(cmd)
            }
        }

        @JavascriptInterface
        fun openSettings() {
            runOnUiThread {
                showManualScreen()
            }
        }
    }

    private fun closeModal() {
        modalOverlay?.let {
            rootLayout.removeView(it)
            modalOverlay = null
        }
    }

    private fun showOledModal(contentBuilder: (LinearLayout) -> Unit) {
        closeModal()
        val wrapper = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isVerticalScrollBarEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.BLACK)
            setPadding(44, 48, 44, 56)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        contentBuilder(container)
        scroll.addView(container)
        wrapper.addView(scroll)
        modalOverlay = wrapper
        rootLayout.addView(wrapper)
    }

    private fun makeBtn(label: String, textColor: Int, bgColor: Int, topMarginDp: Int = 10, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundColor(bgColor)
            setPadding(24, 18, 24, 18)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = topMarginDp
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    private fun executeRobotCommand(cmd: String) {
        val keywords = when (cmd) {
            "start" -> "['начать сухую уборку', 'начать уборку', 'уборка', 'start', 'clean']"
            "pause" -> "['пауза', 'pause', 'стоп', 'stop']"
            "dock" -> "['на базу', 'базу', 'dock', 'home', 'charge']"
            else -> "[]"
        }
        val label = when (cmd) {
            "start" -> "Старт"
            "pause" -> "Пауза"
            "dock" -> "На базу"
            else -> cmd
        }

        val js = """
            (function(){
                const keys = $keywords;
                const btns = Array.from(document.querySelectorAll('button, [role="button"]'));
                for (const k of keys) {
                    const found = btns.find(b => (b.innerText || b.textContent || '').trim().toLowerCase().includes(k));
                    if (found && !found.disabled) {
                        found.click();
                        return 'ok';
                    }
                }
                return 'not_found';
            })();
        """.trimIndent()

        robotWebView.evaluateJavascript(js) { res ->
            if (res?.contains("ok") == true) {
                Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "$label: ожидание связи", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startDiscovery() {
        if (!isScanning.compareAndSet(false, true)) return

        overlayLayout.visibility = View.VISIBLE
        progressBar.visibility = View.VISIBLE
        retryButton.visibility = View.GONE
        manualButton.visibility = View.GONE
        overlayTitle.text = "Подключение..."
        overlaySubtitle.text = "Проверяем сохранённый адрес"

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
                        robotWebView.loadUrl(buildTargetUrl(savedIp))
                    }
                    executor.shutdownNow()
                    return@Thread
                }

                val subnet = detectLocalSubnet() ?: "192.168.1"
                runOnUiThread {
                    overlaySubtitle.text = "Сканируем $subnet.1–254 (8765)"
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
            showPasswordScreen(ip)
        } else {
            robotWebView.loadUrl("http://$ip:8765/")
        }
    }

    private fun showPasswordScreen(ip: String) {
        showOledModal { container ->
            val title = TextView(this).apply {
                text = "Найден $ip"
                setTextColor(Color.parseColor("#22E58B"))
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            }

            val sub = TextView(this).apply {
                text = "Введите пароль панели
(или нажмите Пропустить)"
                setTextColor(Color.parseColor("#9AA0A6"))
                textSize = 11f
                gravity = Gravity.CENTER
                setPadding(0, 6, 0, 14)
            }

            val passInput = EditText(this).apply {
                hint = "Пароль доступа"
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#666666"))
                setBackgroundColor(Color.parseColor("#161A18"))
                setPadding(20, 18, 20, 18)
                textSize = 13f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val saveBtn = makeBtn("Войти", Color.BLACK, Color.parseColor("#22E58B"), 14) {
                val pwd = passInput.text.toString().trim()
                if (pwd.isNotEmpty()) prefs.edit().putString("saved_pass", pwd).apply()
                closeModal()
                robotWebView.loadUrl("http://$ip:8765/")
            }

            val skipBtn = makeBtn("Пропустить", Color.WHITE, Color.parseColor("#181C1A"), 10) {
                closeModal()
                robotWebView.loadUrl("http://$ip:8765/")
            }

            container.addView(title)
            container.addView(sub)
            container.addView(passInput)
            container.addView(saveBtn)
            container.addView(skipBtn)
        }
    }

    private fun showManualScreen() {
        val savedAddr = prefs.getString("saved_ip", "") ?: ""
        val displayAddr = when {
            savedAddr.isBlank() -> "Не задан"
            savedAddr.contains(":") || savedAddr.any { it.isLetter() } -> savedAddr
            else -> "$savedAddr:8765"
        }

        val verName = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }

        showOledModal { container ->
            val currentLabel = TextView(this).apply {
                text = "Текущий адрес:
$displayAddr"
                setTextColor(Color.parseColor("#22E58B"))
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 14)
            }

            val ipInput = EditText(this).apply {
                hint = "IP или домен (192.168.1.50)"
                setText(savedAddr)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#666666"))
                setBackgroundColor(Color.parseColor("#161A18"))
                setPadding(20, 18, 20, 18)
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val passInput = EditText(this).apply {
                hint = "Пароль доступа"
                setText(prefs.getString("saved_pass", ""))
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#666666"))
                setBackgroundColor(Color.parseColor("#161A18"))
                setPadding(20, 18, 20, 18)
                textSize = 13f
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.topMargin = 10
                layoutParams = lp
            }

            val saveBtn = makeBtn("Сохранить", Color.BLACK, Color.parseColor("#22E58B"), 14) {
                val rawAddr = ipInput.text.toString().trim().trimEnd('/')
                val newPass = passInput.text.toString().trim()
                prefs.edit().putString("saved_ip", rawAddr).putString("saved_pass", newPass).apply()
                closeModal()
                if (rawAddr.isNotEmpty()) {
                    overlayLayout.visibility = View.GONE
                    robotWebView.loadUrl(buildTargetUrl(rawAddr))
                }
            }

            val scanBtn = makeBtn("🔍 Автопоиск (8765)", Color.parseColor("#22E58B"), Color.parseColor("#13241D"), 10) {
                val pwd = passInput.text.toString().trim()
                if (pwd.isNotEmpty()) prefs.edit().putString("saved_pass", pwd).apply()
                prefs.edit().remove("saved_ip").apply()
                closeModal()
                startDiscovery()
            }

            val updateBtn = makeBtn("🔄 Обновить (v$verName)", Color.parseColor("#60A5FA"), Color.parseColor("#111B2B"), 10) {
                checkAndInstallUpdate()
            }

            val closeBtn = makeBtn("Закрыть", Color.parseColor("#9AA0A6"), Color.parseColor("#141414"), 10) {
                closeModal()
            }

            container.addView(currentLabel)
            container.addView(ipInput)
            container.addView(passInput)
            container.addView(saveBtn)
            container.addView(scanBtn)
            container.addView(updateBtn)
            container.addView(closeBtn)
        }
    }

    private fun checkAndInstallUpdate() {
        if (!isUpdating.compareAndSet(false, true)) return
        Toast.makeText(this, "Проверяем GitHub...", Toast.LENGTH_SHORT).show()

        Thread {
            try {
                val apiUrl = URL("https://api.github.com/repos/zugr09/zigma-spark-wear/releases/latest")
                val conn = (apiUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "ZigmaSparkWear")
                    connectTimeout = 8000
                    readTimeout = 8000
                }

                if (conn.responseCode != 200) {
                    runOnUiThread {
                        Toast.makeText(this, "Релиз не найден (${conn.responseCode})", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tagName = json.optString("tag_name", "")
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
                    runOnUiThread {
                        Toast.makeText(this, "APK в релизе не найден", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }

                runOnUiThread {
                    Toast.makeText(this, "Скачиваем $tagName...", Toast.LENGTH_SHORT).show()
                }

                val dlConn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "ZigmaSparkWear")
                    connectTimeout = 15000
                    readTimeout = 20000
                }

                val outFile = File(cacheDir, "update.apk")
                dlConn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }

                runOnUiThread {
                    installApkFile(outFile)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                isUpdating.set(false)
            }
        }.start()
    }

    private fun installApkFile(apkFile: File) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
                Toast.makeText(this, "Разрешите установку из этого источника", Toast.LENGTH_LONG).show()
                val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(permIntent)
                return
            }

            val apkUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось запустить установку", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildTargetUrl(addr: String): String {
        val clean = addr.trim().trimEnd('/')
        return when {
            clean.startsWith("http://") || clean.startsWith("https://") -> "$clean/"
            clean.any { it.isLetter() } -> "https://$clean/"
            clean.contains(":") -> "http://$clean/"
            else -> "http://$clean:8765/"
        }
    }

    private fun injectAutoLoginAndWatchers() {
        val savedPass = prefs.getString("saved_pass", "") ?: ""
        val escapedPass = savedPass.replace("\\", "\\\\").replace("'", "\\'")
        val sysLang = Locale.getDefault().language.lowercase()
        val targetLang = if (sysLang in listOf("ru", "en", "es", "de")) sysLang else "en"

        val js = """
            (function(){
                const pass = '$escapedPass';
                const targetLang = '$targetLang';
                try {
                    const currentLang = localStorage.getItem('zigma-language');
                    if (!currentLang && targetLang !== 'en') {
                        localStorage.setItem('zigma-language', targetLang);
                        location.reload();
                        return;
                    }
                } catch (e) {}

                window._zigmaTick = () => {
                    const dialog = document.getElementById('access-dialog');
                    const pwdInput = document.getElementById('access-key') || document.querySelector('input[type="password"]');
                    const form = document.getElementById('access-form');
                    if (pwdInput && pass.length > 0 && (!dialog || dialog.hasAttribute('open'))) {
                        if (pwdInput.value !== pass) {
                            pwdInput.value = pass;
                            pwdInput.dispatchEvent(new Event('input', { bubbles: true }));
                            pwdInput.dispatchEvent(new Event('change', { bubbles: true }));
                            setTimeout(() => {
                                if (form && typeof form.requestSubmit === 'function') {
                                    form.requestSubmit();
                                } else {
                                    const btn = (form || dialog || document).querySelector('button[type="submit"], button');
                                    if (btn) btn.click();
                                }
                            }, 150);
                        }
                    }

                    const sTxt = (document.body ? document.body.innerText : '').toLowerCase();
                    if (!navigator.onLine || sTxt.includes('нет свежих данных') || sTxt.includes('no fresh data') || sTxt.includes('offline') || sTxt.includes('не в сети')) {
                        window._zigmaLinkState = 'offline';
                    } else if (sTxt.includes('устаревш') || sTxt.includes('кэш') || sTxt.includes('stale') || sTxt.includes('cached') || sTxt.includes('old')) {
                        window._zigmaLinkState = 'sleep';
                    } else {
                        window._zigmaLinkState = 'online';
                    }

                    let bat = -1;
                    const stats = Array.from(document.querySelectorAll('.stat'));
                    for (const st of stats) {
                        const t = (st.innerText || '').toLowerCase();
                        if (t.includes('батарея') || t.includes('battery') || t.includes('batería') || t.includes('akku')) {
                            const m = (st.innerText || '').match(/(\d{1,3})\s*%/);
                            if (m) { bat = parseInt(m[1], 10); break; }
                        }
                    }
                    if (bat < 0) {
                        const mBody = (document.body ? document.body.innerText : '').match(/(?:Батарея|Battery)[^\d]{0,15}(\d{1,3})\s*%/i);
                        if (mBody) bat = parseInt(mBody[1], 10);
                    }
                    window._zigmaBattery = bat;
                };

                window._zigmaTick();
                if (!window._zigmaInterval) {
                    window._zigmaInterval = setInterval(window._zigmaTick, 1200);
                }
            })();
        """.trimIndent()

        robotWebView.evaluateJavascript(js, null)
        startPoller()
    }

    private fun startPoller() {
        if (poller != null) return
        poller = object : Runnable {
            override fun run() {
                robotWebView.evaluateJavascript("JSON.stringify({s: window._zigmaLinkState || 'wait', b: window._zigmaBattery ?? -1})") { raw ->
                    try {
                        val clean = raw?.trim('"')?.replace("\\\"", "\"") ?: ""
                        val sMatch = Regex("\"s\":\"([a-z]+)\"").find(clean)
                        val bMatch = Regex("\"b\":(-?\\d+)").find(clean)
                        val newState = sMatch?.groupValues?.get(1) ?: "wait"
                        val newBat = bMatch?.groupValues?.get(1)?.toIntOrNull() ?: -1

                        if (newBat in 0..100) currentBattery = newBat
                        currentStatus = newState
                        pushStateToWatchUi()
                    } catch (_: Exception) {}
                }
                handler.postDelayed(this, 1200)
            }
        }
        handler.postDelayed(poller!!, 1200)
    }

    private fun stopPoller() {
        poller?.let { handler.removeCallbacks(it) }
        poller = null
    }

    private fun pushStateToWatchUi() {
        uiWebView.evaluateJavascript("if (window.updateWatchState) { updateWatchState($currentBattery, '$currentStatus'); }", null)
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
        robotWebView.onResume()
        robotWebView.resumeTimers()
        uiWebView.onResume()
        if (prefs.getString("saved_ip", null) != null) {
            startPoller()
        }
    }

    override fun onPause() {
        super.onPause()
        stopPoller()
        robotWebView.pauseTimers()
        robotWebView.onPause()
        uiWebView.onPause()
        try {
            CookieManager.getInstance().flush()
        } catch (_: Exception) {}
    }

    override fun onBackPressed() {
        if (modalOverlay != null) {
            closeModal()
        } else {
            super.onBackPressed()
        }
    }
}
