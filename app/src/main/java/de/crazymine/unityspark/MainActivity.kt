package de.crazymine.unityspark

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ScriptHandler
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var menuPill: TextView

    private lateinit var chromeVersion: DesktopProfile.ChromeVersion
    private var docStartHandler: ScriptHandler? = null
    private var popupDialog: Dialog? = null
    private var popupWebView: WebView? = null

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var lastBackPressMs: Long = 0L
    private var latestDiagnosticsJson: String? = null
    private var activeDiagnosticsView: TextView? = null
    private val nativeConsoleLog = ArrayDeque<String>()

    private val prefs by lazy { getSharedPreferences("unity_spark_prefs", Context.MODE_PRIVATE) }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = filePathCallback ?: return@registerForActivityResult
            filePathCallback = null
            val uris: Array<Uri>? = if (result.resultCode == RESULT_OK) {
                val data = result.data
                val clipData = data?.clipData
                when {
                    clipData != null && clipData.itemCount > 0 ->
                        Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
                    data?.data != null -> arrayOf(data.data!!)
                    else -> null
                }
            } else {
                null
            }
            callback.onReceiveValue(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveFullscreen()

        chromeVersion = DesktopProfile.detectWebViewChromeVersion(this)

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        configureWebView(webView, isPopup = false)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(3),
                Gravity.TOP
            )
        }

        menuPill = createFloatingMenuPill()

        rootContainer.addView(webView)
        rootContainer.addView(progressBar)
        rootContainer.addView(menuPill)
        setContentView(rootContainer)

        setupBackHandling()

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            webView.loadUrl(buildStartUrl())
        }
    }

    private fun getViewportWidthPref(): Int =
        prefs.getInt(KEY_VIEWPORT_WIDTH, DesktopProfile.DEFAULT_VIEWPORT_WIDTH)

    private fun getWasmModePref(): String =
        prefs.getString(KEY_WASM_MODE, "auto") ?: "auto"

    private fun buildStartUrl(): String {
        return when (getWasmModePref()) {
            "32" -> "${DesktopProfile.SPARK_EDITOR_URL}?wasm=32"
            "64" -> "${DesktopProfile.SPARK_EDITOR_URL}?wasm=64"
            else -> DesktopProfile.SPARK_EDITOR_URL
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(target: WebView, isPopup: Boolean) {
        val settings = target.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.setSupportMultipleWindows(true)
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE

        DesktopProfile.applyUserAgentAndHints(target, chromeVersion)
        val viewportWidth = getViewportWidthPref()
        val handler = DesktopProfile.installDocumentStartPatch(target, chromeVersion, viewportWidth)
        if (!isPopup) {
            docStartHandler = handler
        }

        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(target, true)

        target.addJavascriptInterface(SparkJsBridge(), "AndroidSpark")

        target.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val uri = request.url ?: return false
                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme == "http" || scheme == "https") {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    true
                }
            }

            override fun onPageStarted(
                view: WebView,
                url: String?,
                favicon: android.graphics.Bitmap?
            ) {
                super.onPageStarted(view, url, favicon)
                if (!isPopup) {
                    progressBar.visibility = View.VISIBLE
                }
                if (docStartHandler == null) {
                    view.evaluateJavascript(
                        DesktopProfile.buildDocumentStartJs(chromeVersion, getViewportWidthPref()),
                        null
                    )
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                if (!isPopup) {
                    progressBar.visibility = View.GONE
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                super.onReceivedError(view, request, error)
                if (!isPopup && request.isForMainFrame) {
                    progressBar.visibility = View.GONE
                }
            }
        }

        target.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (!isPopup) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
            }

            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val child = openPopupWindow()
                transport.webView = child
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                if (isPopup) {
                    closePopupWindow()
                }
            }

            override fun onShowFileChooser(
                webView: WebView,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val intent = fileChooserParams.createIntent()
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Exception) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val allowed = request.resources.filter {
                    it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID ||
                        it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                }
                if (allowed.isNotEmpty()) {
                    request.grant(allowed.toTypedArray())
                } else {
                    request.deny()
                }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                val level = consoleMessage.messageLevel()
                val text = consoleMessage.message().orEmpty().replace(Regex("""\s+"""), " ").trim()
                if (text.isNotEmpty() && (level == ConsoleMessage.MessageLevel.ERROR ||
                        (level == ConsoleMessage.MessageLevel.WARNING &&
                            Regex("unity|wasm|webgpu|webgl|phys|shader|exception|abort|memory|context|error|fail", RegexOption.IGNORE_CASE).containsMatchIn(text)))
                ) {
                    val tag = if (level == ConsoleMessage.MessageLevel.ERROR) "CON-ERR" else "CON-WARN"
                    val entry = "$tag: ${text.take(240)}"
                    synchronized(nativeConsoleLog) {
                        if (nativeConsoleLog.lastOrNull() != entry) {
                            nativeConsoleLog.addLast(entry)
                            if (nativeConsoleLog.size > 30) nativeConsoleLog.removeFirst()
                        }
                    }
                }
                return super.onConsoleMessage(consoleMessage)
            }
        }

        target.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            handleDownload(target, url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun openPopupWindow(): WebView {
        closePopupWindow()

        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111318"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1A1D24"))
            setPadding(dp(16), dp(8), dp(12), dp(8))
        }
        val title = TextView(this).apply {
            text = "Anmeldung / Popup"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "Schließen ✕"
            setTextColor(Color.parseColor("#9CC8FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { closePopupWindow() }
        }
        header.addView(title)
        header.addView(closeBtn)

        val child = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        configureWebView(child, isPopup = true)

        container.addView(header)
        container.addView(child)
        dialog.setContentView(container)
        dialog.setOnDismissListener {
            popupWebView?.destroy()
            popupWebView = null
            popupDialog = null
            applyImmersiveFullscreen()
        }
        dialog.show()

        popupDialog = dialog
        popupWebView = child
        return child
    }

    private fun closePopupWindow() {
        val dlg = popupDialog
        popupDialog = null
        popupWebView?.destroy()
        popupWebView = null
        if (dlg != null && dlg.isShowing) {
            dlg.dismiss()
        }
        applyImmersiveFullscreen()
    }

    private fun handleDownload(
        target: WebView,
        url: String,
        userAgent: String,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
            .ifBlank { "unity-spark-export.bin" }
        val safeMime = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"

        if (url.startsWith("blob:") || url.startsWith("data:")) {
            val jsUrl = JSONObject.quote(url)
            val jsName = JSONObject.quote(filename)
            val jsMime = JSONObject.quote(safeMime)
            val script = """
                (async function() {
                  try {
                    const res = await fetch($jsUrl);
                    const blob = await res.blob();
                    const reader = new FileReader();
                    reader.onloadend = function() {
                      const dataUrl = String(reader.result || '');
                      const idx = dataUrl.indexOf(',');
                      if (idx >= 0 && window.AndroidSpark) {
                        window.AndroidSpark.saveBase64File($jsName, $jsMime, dataUrl.slice(idx + 1));
                      }
                    };
                    reader.readAsDataURL(blob);
                  } catch (e) {
                    if (window.AndroidSpark) window.AndroidSpark.showToast('Download fehlgeschlagen: ' + e);
                  }
                })();
            """.trimIndent()
            target.evaluateJavascript(script, null)
            return
        }

        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setMimeType(safeMime)
                addRequestHeader("User-Agent", userAgent)
                CookieManager.getInstance().getCookie(url)?.let {
                    addRequestHeader("Cookie", it)
                }
                setTitle(filename)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "UnitySpark/$filename")
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(this, "Download gestartet: $filename", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Download-Fehler: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createFloatingMenuPill(): TextView {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(Color.argb(145, 22, 26, 34))
            setStroke(dp(1), Color.argb(110, 255, 255, 255))
        }
        return TextView(this).apply {
            text = "⚙"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
            background = bg
            alpha = 0.42f
            val params = FrameLayout.LayoutParams(dp(38), dp(26)).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(6)
            }
            layoutParams = params

            var downRawX = 0f
            var downRawY = 0f
            var startX = 0f
            var startY = 0f
            var dragging = false
            val slop = dp(8)

            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startX = v.x
                        startY = v.y
                        dragging = false
                        v.alpha = 0.9f
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) {
                            dragging = true
                        }
                        if (dragging) {
                            val maxX = (rootContainer.width - v.width).coerceAtLeast(0).toFloat()
                            val maxY = (rootContainer.height - v.height).coerceAtLeast(0).toFloat()
                            v.x = (startX + dx).coerceIn(0f, maxX)
                            v.y = (startY + dy).coerceIn(0f, maxY)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.alpha = 0.42f
                        if (!dragging && event.actionMasked == MotionEvent.ACTION_UP) {
                            showControlMenu()
                        }
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun showControlMenu() {
        webView.evaluateJavascript(DesktopProfile.DIAGNOSTICS_JS, null)

        val currentViewport = getViewportWidthPref()
        val currentWasm = getWasmModePref()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(10))
        }

        val statusView = TextView(this).apply {
            setTextColor(Color.parseColor("#D8E2F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            text = formatDiagnosticsText(latestDiagnosticsJson)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor("#181C24"))
            }
        }
        activeDiagnosticsView = statusView
        layout.addView(statusView)

        val scroll = ScrollView(this).apply { addView(layout) }

        val vpLabel = when (currentViewport) {
            1280 -> "1280px (Groß)"
            1440 -> "1440px (Pad 7 Kompakt)"
            1680 -> "1680px (Viel Platz)"
            else -> "Nativ (Standard)"
        }
        val wasmLabel = when (currentWasm) {
            "32" -> "WASM32 (RAM-sparend)"
            "64" -> "WASM64"
            else -> "Auto"
        }
        val logCount = collectCombinedLogs(latestDiagnosticsJson).size

        val actions = arrayOf(
            "Unity-Fehlerlog anzeigen & kopieren ($logCount)",
            "Engine-Modus: $wasmLabel",
            "Desktop-Skalierung: $vpLabel",
            "Neu laden",
            "Editor-Startseite (spark.unity.com/editor/)",
            "HTTP-Cache leeren (Login bleibt)",
            "Alle App-Daten & Login zurücksetzen"
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle("Unity Spark – v${BuildConfig.VERSION_NAME}")
            .setView(scroll)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> showConsoleLogDialog()
                    1 -> showWasmPicker()
                    2 -> showViewportPicker()
                    3 -> webView.reload()
                    4 -> webView.loadUrl(buildStartUrl())
                    5 -> {
                        webView.clearCache(true)
                        Toast.makeText(this, "Cache geleert, lade neu…", Toast.LENGTH_SHORT).show()
                        webView.reload()
                    }
                    6 -> confirmFullReset()
                }
            }
            .setNegativeButton("Schließen", null)
            .create()

        dialog.setOnDismissListener {
            activeDiagnosticsView = null
            applyImmersiveFullscreen()
        }
        dialog.show()
    }

    private fun showViewportPicker() {
        val labels = arrayOf(
            "Nativ (Standard – exakte Unity-Skalierung)",
            "1280px (Größere UI)",
            "1440px (Pad 7 3:2 Kompakt)",
            "1680px (Mehr Platz)"
        )
        val values = intArrayOf(0, 1280, 1440, 1680)
        val selected = values.indexOf(getViewportWidthPref()).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Desktop-Skalierung wählen")
            .setSingleChoiceItems(labels, selected) { dlg, idx ->
                val newWidth = values[idx]
                prefs.edit().putInt(KEY_VIEWPORT_WIDTH, newWidth).apply()
                docStartHandler?.remove()
                docStartHandler = DesktopProfile.installDocumentStartPatch(webView, chromeVersion, newWidth)
                dlg.dismiss()
                webView.reload()
            }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
    }

    private fun collectCombinedLogs(rawJson: String?): List<String> {
        val merged = LinkedHashSet<String>()
        if (!rawJson.isNullOrBlank()) {
            try {
                val errs = JSONObject(rawJson).optJSONArray("errors")
                if (errs != null) {
                    for (i in 0 until errs.length()) {
                        val s = errs.optString(i).trim()
                        if (s.isNotEmpty()) merged.add(s)
                    }
                }
            } catch (_: Exception) {
            }
        }
        synchronized(nativeConsoleLog) {
            merged.addAll(nativeConsoleLog)
        }
        return merged.toList()
    }

    private fun showConsoleLogDialog() {
        val statusHeader = formatDiagnosticsText(latestDiagnosticsJson, includeErrors = false)
        val logs = collectCombinedLogs(latestDiagnosticsJson)
        val fullReport = buildString {
            appendLine("=== Unity Spark v${BuildConfig.VERSION_NAME} Diagnose ===")
            appendLine(statusHeader)
            appendLine()
            if (logs.isEmpty()) {
                appendLine("(Keine Fehler/Warnungen protokolliert)")
            } else {
                appendLine("=== Unity / Browser Konsole (${logs.size}) ===")
                logs.forEach { appendLine("• $it") }
            }
        }.trim()

        val logView = TextView(this).apply {
            text = fullReport
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#E6EDF7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextIsSelectable(true)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val scroll = ScrollView(this).apply { addView(logView) }

        AlertDialog.Builder(this)
            .setTitle("Unity-Fehlerlog")
            .setView(scroll)
            .setPositiveButton("Kopieren") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Unity Spark Log", fullReport))
                Toast.makeText(this, "Log kopiert!", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Leeren") { _, _ ->
                synchronized(nativeConsoleLog) { nativeConsoleLog.clear() }
                webView.evaluateJavascript("if(window.__sparkErrorLog) window.__sparkErrorLog.length=0;", null)
                Toast.makeText(this, "Log geleert", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Schließen", null)
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
    }

    private fun showWasmPicker() {
        val labels = arrayOf(
            "Auto (Standard)",
            "WASM32 (RAM-sparend, stabiler auf Tablet)",
            "WASM64 (64-Bit)"
        )
        val values = arrayOf("auto", "32", "64")
        val selected = values.indexOf(getWasmModePref()).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Engine-Modus wählen")
            .setSingleChoiceItems(labels, selected) { dlg, idx ->
                val mode = values[idx]
                prefs.edit().putString(KEY_WASM_MODE, mode).apply()
                dlg.dismiss()
                val url = when (mode) {
                    "32" -> "${DesktopProfile.SPARK_EDITOR_URL}?wasm=32"
                    "64" -> "${DesktopProfile.SPARK_EDITOR_URL}?wasm=64"
                    else -> "${DesktopProfile.SPARK_EDITOR_URL}?wasm=auto"
                }
                webView.loadUrl(url)
            }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
    }

    private fun confirmFullReset() {
        AlertDialog.Builder(this)
            .setTitle("Alle Daten zurücksetzen?")
            .setMessage("Löscht Cookies, Login, IndexedDB und Cache (~335 MB Engine wird danach neu geladen).")
            .setPositiveButton("Zurücksetzen") { _, _ ->
                webView.clearCache(true)
                webView.clearHistory()
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().removeAllCookies {
                    CookieManager.getInstance().flush()
                    webView.loadUrl(buildStartUrl())
                }
            }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
    }

    private fun formatDiagnosticsText(rawJson: String?, includeErrors: Boolean = true): String {
        if (rawJson.isNullOrBlank()) {
            return "WebView Chrome: ${chromeVersion.full}\nPrüfe Desktop-/GPU-Status…"
        }
        return try {
            val j = JSONObject(rawJson)
            val webgpuApi = j.optBoolean("webgpuApi", false)
            val webgpuAdapter = j.optString("webgpuAdapter", "unbekannt")
            val webgl2 = j.optBoolean("webgl2", false)
            val renderer = j.optString("renderer", "unbekannt")
            val viewport = j.optString("viewport", "-")
            val engine = j.optString("engineArch", "-")
            val uaPlatform = j.optString("uaPlatform", "-")
            val uaMobile = j.opt("uaMobile")

            buildString {
                appendLine("WebView-Engine: Chromium ${chromeVersion.full}")
                appendLine("Desktop-Profil: $uaPlatform (mobile=$uaMobile)")
                appendLine("Viewport: $viewport | Engine: $engine")
                appendLine("WebGL2: ${if (webgl2) "OK" else "FEHLT"} ($renderer)")
                appendLine("WebGPU: ${if (webgpuApi) webgpuAdapter else "nicht aktiv"}")
                if (!webgpuApi || !webgpuAdapter.startsWith("OK")) {
                    appendLine()
                    appendLine("⚠ Unity Spark braucht WebGPU. Falls der Editor blockiert: 'Android System WebView' im Play Store aktualisieren.")
                }
                if (includeErrors) {
                    val logs = collectCombinedLogs(rawJson).takeLast(4)
                    if (logs.isNotEmpty()) {
                        appendLine()
                        appendLine("Letzte Hinweise:")
                        for (entry in logs) {
                            appendLine("• ${entry.take(120)}")
                        }
                    }
                }
            }.trim()
        } catch (_: Exception) {
            "WebView Chrome: ${chromeVersion.full}"
        }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (popupDialog?.isShowing == true) {
                    val pw = popupWebView
                    if (pw != null && pw.canGoBack()) {
                        pw.goBack()
                    } else {
                        closePopupWindow()
                    }
                    return
                }
                if (webView.canGoBack()) {
                    webView.goBack()
                    return
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackPressMs < 2000L) {
                    finish()
                } else {
                    lastBackPressMs = now
                    Toast.makeText(
                        this@MainActivity,
                        "Nochmal zurück tippen zum Beenden",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        })
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
        }
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        applyImmersiveFullscreen()
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        webView.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        closePopupWindow()
        docStartHandler?.remove()
        webView.destroy()
        super.onDestroy()
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()

    inner class SparkJsBridge {
        @JavascriptInterface
        fun onDiagnostics(json: String) {
            latestDiagnosticsJson = json
            runOnUiThread {
                activeDiagnosticsView?.text = formatDiagnosticsText(json)
            }
        }

        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun saveBase64File(filename: String, mimeType: String, base64Data: String) {
            val safeName = filename.replace(Regex("""[^\w.\- ]+"""), "_").ifBlank { "export.bin" }
            try {
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            "${Environment.DIRECTORY_DOWNLOADS}/UnitySpark"
                        )
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    }
                } else {
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "UnitySpark"
                    )
                    dir.mkdirs()
                    FileOutputStream(File(dir, safeName)).use { it.write(bytes) }
                }
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "Gespeichert in Downloads/UnitySpark/$safeName",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "Speichern fehlgeschlagen: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    companion object {
        private const val KEY_VIEWPORT_WIDTH = "viewport_width"
        private const val KEY_WASM_MODE = "wasm_mode"
    }
}
