package ru.zugr09.redmond.wear

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var uiWebView: WebView
    private lateinit var robotWebView: WebView

    private lateinit var overlayLayout: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var overlayTitle: TextView
    private lateinit var overlaySubtitle: TextView
    private lateinit var retryButton: TextView
    private lateinit var manualButton: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var poller: Runnable? = null
    private val isScanning = AtomicBoolean(false)

    private var currentBattery = 100
    private var currentStatus = "wait"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        prefs = getSharedPreferences("zigma_wear_prefs", Context.MODE_PRIVATE)

        val root = FrameLayout(this).apply {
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
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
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
        root.addView(robotWebView)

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
        root.addView(uiWebView)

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
            setOnClickListener { showManualDialog() }
        }

        overlayLayout.addView(progressBar)
        overlayLayout.addView(overlayTitle)
        overlayLayout.addView(overlaySubtitle)
        overlayLayout.addView(retryButton)
        overlayLayout.addView(manualButton)
        root.addView(overlayLayout)

        setContentView(root)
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
                showManualDialog()
            }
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
            showPasswordPrompt(ip)
        } else {
            robotWebView.loadUrl("http://$ip:8765/")
        }
    }

    private fun showPasswordPrompt(ip: String) {
        val passInput = EditText(this).apply {
            hint = "Пароль от веб-панели"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#777777"))
            setBackgroundColor(Color.parseColor("#181C1A"))
            setPadding(24, 20, 24, 20)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(36, 20, 36, 12)
            addView(passInput)
        }

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Найден $ip")
            .setMessage("Сохранить пароль для автовхода?")
            .setView(box)
            .setPositiveButton("Войти") { _, _ ->
                val pwd = passInput.text.toString().trim()
                if (pwd.isNotEmpty()) prefs.edit().putString("saved_pass", pwd).apply()
                robotWebView.loadUrl("http://$ip:8765/")
            }
            .setNegativeButton("Позже") { _, _ ->
                robotWebView.loadUrl("http://$ip:8765/")
            }
            .show()
    }

    private fun showManualDialog() {
        var dialog: AlertDialog? = null
        val savedAddr = prefs.getString("saved_ip", "") ?: ""
        val displayAddr = when {
            savedAddr.isBlank() -> "Не задан"
            savedAddr.contains(":") || savedAddr.any { it.isLetter() } -> savedAddr
            else -> "$savedAddr:8765"
        }

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(36, 28, 36, 28)
        }

        val currentLabel = TextView(this).apply {
            text = "Текущий адрес:\n$displayAddr"
            setTextColor(Color.parseColor("#22E58B"))
            textSize = 12f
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
            lp.topMargin = 12
            layoutParams = lp
        }

        val scanBtn = TextView(this).apply {
            text = "🔍 Автопоиск (8765)"
            setTextColor(Color.parseColor("#22E58B"))
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#13241D"))
            setPadding(20, 18, 20, 18)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = 16
            layoutParams = lp
            setOnClickListener {
                val pwd = passInput.text.toString().trim()
                if (pwd.isNotEmpty()) prefs.edit().putString("saved_pass", pwd).apply()
                prefs.edit().remove("saved_ip").apply()
                dialog?.dismiss()
                startDiscovery()
            }
        }

        container.addView(currentLabel)
        container.addView(ipInput)
        container.addView(passInput)
        container.addView(scanBtn)
        scroll.addView(container)

        dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Подключение")
            .setView(scroll)
            .setPositiveButton("Сохранить") { _, _ ->
                val rawAddr = ipInput.text.toString().trim().trimEnd('/')
                val newPass = passInput.text.toString().trim()
                prefs.edit().putString("saved_ip", rawAddr).putString("saved_pass", newPass).apply()
                if (rawAddr.isNotEmpty()) {
                    overlayLayout.visibility = View.GONE
                    robotWebView.loadUrl(buildTargetUrl(rawAddr))
                }
            }
            .setNegativeButton("Закрыть", null)
            .create()

        dialog.show()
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
        CookieManager.getInstance().flush()
    }
}
