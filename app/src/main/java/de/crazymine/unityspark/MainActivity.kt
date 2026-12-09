package de.crazymine.unityspark

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Dialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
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
import android.webkit.RenderProcessGoneDetail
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
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ScriptHandler
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs

class MainActivity : AppCompatActivity(), SparkKeepAliveService.Listener {

    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: SparkWebView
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
    private var gpuLostSinceStart: Boolean = false
    private var isRecoveringRenderer: Boolean = false
    private var rendererCrashCount: Int = 0
    private var isActivityInBackground: Boolean = false

    private val prefs by lazy { getSharedPreferences("unity_spark_prefs", Context.MODE_PRIVATE) }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted && isBgKeepAliveEnabled()) {
                SparkKeepAliveService.startOrUpdate(this, isActivityInBackground, getBgFpsPref())
            }
        }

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
        applyPreferredRefreshRate(getTargetFpsPref())

        chromeVersion = DesktopProfile.detectWebViewChromeVersion(this)

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        webView = createMainWebView()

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
        window.setBackgroundDrawable(null)

        SparkKeepAliveService.listener = this
        if (isBgKeepAliveEnabled()) {
            maybeRequestNotificationPermission()
            SparkKeepAliveService.startOrUpdate(this, inBackground = false, bgFps = getBgFpsPref())
        }

        setupBackHandling()

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            webView.loadUrl(buildStartUrl())
        }
    }

    private fun createMainWebView(): SparkWebView {
        return SparkWebView(this).apply {
            setBackgroundColor(Color.BLACK)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            keepAliveInBackground = isBgKeepAliveEnabled()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }.also {
            configureWebView(it, isPopup = false)
        }
    }

    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted && !prefs.getBoolean(KEY_NOTIF_PROMPTED, false)) {
            prefs.edit().putBoolean(KEY_NOTIF_PROMPTED, true).apply()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun getMemoryInfo(): ActivityManager.MemoryInfo {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    }

    private fun isLowRamDevice(): Boolean {
        val info = getMemoryInfo()
        val totalGb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return totalGb in 0.1..4.6
    }

    private fun getViewportWidthPref(): Int =
        prefs.getInt(KEY_VIEWPORT_WIDTH, DesktopProfile.DEFAULT_VIEWPORT_WIDTH)

    private fun getRenderDprCapPref(): Float {
        if (!prefs.contains(KEY_RENDER_DPR_CAP)) {
            return if (isLowRamDevice()) 0.75f else DesktopProfile.DEFAULT_RENDER_DPR_CAP
        }
        return prefs.getFloat(KEY_RENDER_DPR_CAP, DesktopProfile.DEFAULT_RENDER_DPR_CAP)
    }

    private fun getTargetFpsPref(): Int {
        if (!prefs.contains(KEY_TARGET_FPS)) {
            return if (isLowRamDevice()) 30 else DesktopProfile.DEFAULT_TARGET_FPS
        }
        return prefs.getInt(KEY_TARGET_FPS, DesktopProfile.DEFAULT_TARGET_FPS)
    }

    private fun getWasmModePref(): String =
        prefs.getString(KEY_WASM_MODE, DesktopProfile.DEFAULT_WASM_MODE)
            ?: DesktopProfile.DEFAULT_WASM_MODE

    private fun getGraphicsTierPref(): String {
        if (!prefs.contains(KEY_GRAPHICS_TIER)) {
            return if (isLowRamDevice()) "low" else DesktopProfile.DEFAULT_GRAPHICS_TIER
        }
        return prefs.getString(KEY_GRAPHICS_TIER, DesktopProfile.DEFAULT_GRAPHICS_TIER)
            ?: DesktopProfile.DEFAULT_GRAPHICS_TIER
    }

    private fun isReducedMotionPref(): Boolean =
        prefs.getBoolean(KEY_REDUCED_MOTION, DesktopProfile.DEFAULT_REDUCED_MOTION)

    private fun isBgKeepAliveEnabled(): Boolean =
        prefs.getBoolean(KEY_BG_KEEP_ALIVE, DesktopProfile.DEFAULT_BG_KEEP_ALIVE)

    private fun getBgFpsPref(): Int =
        prefs.getInt(KEY_BG_FPS, DesktopProfile.DEFAULT_BG_FPS).coerceIn(1, 10)

    private fun getPerformanceConfig(): DesktopProfile.PerformanceConfig =
        DesktopProfile.PerformanceConfig(
            viewportWidthPx = getViewportWidthPref(),
            renderDprCap = getRenderDprCapPref(),
            targetFps = getTargetFpsPref(),
            wasmMode = getWasmModePref(),
            graphicsTier = getGraphicsTierPref(),
            reducedMotion = isReducedMotionPref(),
            bgKeepAlive = isBgKeepAliveEnabled(),
            bgFps = getBgFpsPref()
        )

    private fun applyPreferredRefreshRate(targetFps: Int) {
        try {
            val lp = window.attributes
            val desired = if (targetFps > 0) targetFps.toFloat() else 0f
            var changed = false
            if (lp.preferredRefreshRate != desired) {
                lp.preferredRefreshRate = desired
                changed = true
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val activeDisplay = display
                val currentMode = activeDisplay?.mode
                val desiredModeId = if (targetFps > 0 && activeDisplay != null && currentMode != null) {
                    activeDisplay.supportedModes
                        .filter {
                            it.physicalWidth == currentMode.physicalWidth &&
                                it.physicalHeight == currentMode.physicalHeight &&
                                it.refreshRate >= targetFps - 1f
                        }
                        .minByOrNull { it.refreshRate }
                        ?.modeId ?: 0
                } else {
                    0
                }
                if (lp.preferredDisplayModeId != desiredModeId) {
                    lp.preferredDisplayModeId = desiredModeId
                    changed = true
                }
            }
            if (changed) {
                window.attributes = lp
            }
        } catch (_: Exception) {
        }
    }

    private fun reinstallDocumentStartPatch() {
        docStartHandler?.remove()
        docStartHandler = DesktopProfile.installDocumentStartPatch(
            webView,
            chromeVersion,
            getPerformanceConfig()
        )
    }

    private fun appendNativeLog(entry: String) {
        val clean = entry.trim().take(240)
        if (clean.isEmpty()) return
        synchronized(nativeConsoleLog) {
            if (nativeConsoleLog.lastOrNull() != clean) {
                nativeConsoleLog.addLast(clean)
                if (nativeConsoleLog.size > 40) nativeConsoleLog.removeFirst()
            }
        }
    }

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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            target.setRendererPriorityPolicy(
                WebView.RENDERER_PRIORITY_IMPORTANT,
                isPopup
            )
        }

        DesktopProfile.applyUserAgentAndHints(target, chromeVersion)
        val perfConfig = getPerformanceConfig()
        val handler = DesktopProfile.installDocumentStartPatch(target, chromeVersion, perfConfig)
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
                        DesktopProfile.buildDocumentStartJs(chromeVersion, getPerformanceConfig()),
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

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail
            ): Boolean {
                if (isPopup) {
                    closePopupWindow()
                    return true
                }
                handleRenderProcessGone(view, detail)
                return true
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
                if (level != ConsoleMessage.MessageLevel.ERROR &&
                    level != ConsoleMessage.MessageLevel.WARNING
                ) {
                    return super.onConsoleMessage(consoleMessage)
                }
                val raw = consoleMessage.message().orEmpty()
                if (raw.isEmpty()) return super.onConsoleMessage(consoleMessage)
                if (level == ConsoleMessage.MessageLevel.WARNING &&
                    !WARN_FILTER_REGEX.containsMatchIn(raw)
                ) {
                    return super.onConsoleMessage(consoleMessage)
                }
                val text = WHITESPACE_REGEX.replace(raw, " ").trim()
                if (text.isNotEmpty()) {
                    val tag = if (level == ConsoleMessage.MessageLevel.ERROR) "CON-ERR" else "CON-WARN"
                    appendNativeLog("$tag: ${text.take(240)}")
                }
                return super.onConsoleMessage(consoleMessage)
            }
        }

        target.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            handleDownload(target, url, userAgent, contentDisposition, mimeType)
        }
    }

    private fun handleRenderProcessGone(deadView: WebView, detail: RenderProcessGoneDetail) {
        if (isRecoveringRenderer || isFinishing || isDestroyed) return
        isRecoveringRenderer = true
        rendererCrashCount++

        val didCrash = detail.didCrash()
        val mem = getMemoryInfo()
        val availMb = mem.availMem / (1024L * 1024L)
        val kind = if (didCrash) "RENDERER-CRASH" else "RENDERER-OOM/LMK"
        appendNativeLog("$kind (#$rendererCrashCount, prio=${detail.rendererPriorityAtExit()}, frei=${availMb}MB)")

        try {
            docStartHandler?.remove()
            docStartHandler = null
            rootContainer.removeView(deadView)
            deadView.destroy()
        } catch (_: Exception) {
        }

        val freshWebView = createMainWebView()
        webView = freshWebView
        rootContainer.addView(freshWebView, 0)
        progressBar.visibility = View.GONE
        isRecoveringRenderer = false

        val reasonText = if (didCrash) {
            "Der WebView-Grafik-/Engine-Prozess ist abgestürzt (GPU/Dawn oder WASM)."
        } else {
            "Android hat den WebView-Prozess wegen RAM-Mangel beendet (noch $availMb MB frei)."
        }

        val currentDpr = getRenderDprCapPref()
        val nextSafeDpr = when {
            currentDpr == 0f || currentDpr > 1.0f -> 1.0f
            else -> 0.75f
        }
        val nextSafeFps = if (nextSafeDpr <= 0.75f) 30 else 60
        val safeLabel = if (nextSafeDpr <= 0.75f) {
            "Sparsam neu laden (0.75× / 30 FPS / WASM32)"
        } else {
            "Sicher neu laden (1.0× / 60 FPS / WASM32)"
        }

        AlertDialog.Builder(this)
            .setTitle("Engine-Prozess beendet")
            .setMessage("$reasonText\n\nApp wurde abgefangen. Empfohlen: mit reduzierter 3D-Auflösung und WASM32 neu starten.")
            .setCancelable(false)
            .setPositiveButton(safeLabel) { _, _ ->
                prefs.edit()
                    .putFloat(KEY_RENDER_DPR_CAP, nextSafeDpr)
                    .putInt(KEY_TARGET_FPS, nextSafeFps)
                    .putString(KEY_WASM_MODE, "32")
                    .putString(KEY_GRAPHICS_TIER, if (nextSafeDpr <= 0.75f) "low" else "standard")
                    .apply()
                applyPreferredRefreshRate(nextSafeFps)
                reinstallDocumentStartPatch()
                webView.loadUrl(buildStartUrl())
            }
            .setNeutralButton("Fehlerlog") { _, _ ->
                webView.loadUrl(buildStartUrl())
                showConsoleLogDialog()
            }
            .setNegativeButton("Normal neu laden") { _, _ ->
                webView.loadUrl(buildStartUrl())
            }
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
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
        val currentDprCap = getRenderDprCapPref()
        val currentFps = getTargetFpsPref()
        val currentTier = getGraphicsTierPref()
        val currentReducedMotion = isReducedMotionPref()
        val currentBgEnabled = isBgKeepAliveEnabled()
        val currentBgFps = getBgFpsPref()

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

        val dprLabel = formatDprCapLabel(currentDprCap)
        val fpsLabel = if (currentFps > 0) "$currentFps FPS" else "Nativ (120/144 Hz)"
        val tierLabel = formatGraphicsTierLabel(currentTier)
        val bgLabel = if (currentBgEnabled) "Aktiv ($currentBgFps FPS · Online)" else "Aus"
        val motionLabel = if (currentReducedMotion) "Reduziert (schneller)" else "Normal"
        val vpLabel = when (currentViewport) {
            1280 -> "1280px (Groß)"
            1440 -> "1440px (Pad 7 Kompakt)"
            1680 -> "1680px (Viel Platz)"
            else -> "Nativ (Standard)"
        }
        val wasmLabel = when (currentWasm) {
            "32" -> "WASM32 (Empfohlen)"
            "64" -> "WASM64 (viel RAM)"
            else -> "Auto"
        }
        val logCount = collectCombinedLogs(latestDiagnosticsJson).size

        val actions = arrayOf(
            "Hintergrund-Modus (Online): $bgLabel",
            "3D-Auflösung / Grafik: $dprLabel",
            "Grafik-Stufe / VRAM: $tierLabel",
            "FPS-Limit (sofort): $fpsLabel",
            "UI-Animationen: $motionLabel",
            "Engine-Modus: $wasmLabel",
            "Desktop-Skalierung: $vpLabel",
            "Akku-Optimierung (für stabilen Hintergrund)",
            "Unity-Fehlerlog anzeigen & kopieren ($logCount)",
            "Neu laden",
            "App neu starten (GPU & RAM zurücksetzen)",
            "Editor-Startseite (spark.unity.com/editor/)",
            "HTTP-Cache leeren (Login bleibt)",
            "Alle App-Daten & Login zurücksetzen"
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle("Unity Spark – v${BuildConfig.VERSION_NAME}")
            .setView(scroll)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> showBackgroundModePicker()
                    1 -> showRenderScalePicker()
                    2 -> showGraphicsTierPicker()
                    3 -> showFpsPicker()
                    4 -> toggleReducedMotion()
                    5 -> showWasmPicker()
                    6 -> showViewportPicker()
                    7 -> openBatteryOptimizationSettings()
                    8 -> showConsoleLogDialog()
                    9 -> webView.reload()
                    10 -> restartAppProcess()
                    11 -> webView.loadUrl(buildStartUrl())
                    12 -> {
                        webView.clearCache(true)
                        Toast.makeText(this, "Cache geleert, lade neu…", Toast.LENGTH_SHORT).show()
                        webView.reload()
                    }
                    13 -> confirmFullReset()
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

    private fun formatGraphicsTierLabel(tier: String): String = when (tier) {
        "low" -> "Ultra-Sparsam (512px + RAM-Schutz)"
        "high" -> "Hoch (Desktop-Maximum)"
        else -> "Standard (Empfohlen)"
    }

    private fun showBackgroundModePicker() {
        val labels = arrayOf(
            "Aus (pausiert im Hintergrund)",
            "1 FPS – Ultra-Sparmodus (Online-Keepalive)",
            "2 FPS – Empfohlen (Online & geringer Verbrauch)",
            "5 FPS – Schneller Hintergrund-Sync"
        )
        val enabledValues = booleanArrayOf(false, true, true, true)
        val fpsValues = intArrayOf(2, 1, 2, 5)
        val selected = if (!isBgKeepAliveEnabled()) {
            0
        } else {
            when (getBgFpsPref()) {
                1 -> 1
                5 -> 3
                else -> 2
            }
        }

        AlertDialog.Builder(this)
            .setTitle("Hintergrund-Modus (per Benachrichtigung)")
            .setSingleChoiceItems(labels, selected) { dlg, idx ->
                val enabled = enabledValues[idx]
                val fps = fpsValues[idx]
                prefs.edit()
                    .putBoolean(KEY_BG_KEEP_ALIVE, enabled)
                    .putInt(KEY_BG_FPS, fps)
                    .apply()
                webView.keepAliveInBackground = enabled
                reinstallDocumentStartPatch()
                webView.evaluateJavascript(
                    "window.__sparkBgKeepAlive = $enabled; window.__sparkBgFps = $fps;",
                    null
                )
                if (enabled) {
                    maybeRequestNotificationPermission()
                    SparkKeepAliveService.startOrUpdate(this, inBackground = false, bgFps = fps)
                    Toast.makeText(
                        this,
                        "Hintergrund aktiv ($fps FPS Sparmodus · bleibt online)",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    SparkKeepAliveService.stop(this)
                    Toast.makeText(this, "Hintergrund-Modus deaktiviert", Toast.LENGTH_SHORT).show()
                }
                dlg.dismiss()
            }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
    }

    private fun showGraphicsTierPicker() {
        val labels = arrayOf(
            "Standard (Empfohlen – leichtere Shader/Schatten, scharfe Texturen)",
            "Ultra-Sparsam (Standard + 512px Texturlimit & 2 GB RAM-Schutz)",
            "Hoch (Desktop-Maximum – höchste GPU-/VRAM-Last)"
        )
        val values = arrayOf("standard", "low", "high")
        val selected = values.indexOf(getGraphicsTierPref()).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Unity Grafik-Stufe wählen")
            .setSingleChoiceItems(labels, selected) { dlg, idx ->
                val tier = values[idx]
                prefs.edit().putString(KEY_GRAPHICS_TIER, tier).apply()
                reinstallDocumentStartPatch()
                dlg.dismiss()
                Toast.makeText(this, "Grafik-Stufe geändert, lade neu…", Toast.LENGTH_SHORT).show()
                webView.reload()
            }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
    }

    private fun toggleReducedMotion() {
        val next = !isReducedMotionPref()
        prefs.edit().putBoolean(KEY_REDUCED_MOTION, next).apply()
        reinstallDocumentStartPatch()
        webView.evaluateJavascript("window.__sparkReducedMotion = $next;", null)
        val msg = if (next) {
            "UI-Animationen reduziert (schnellere Menüs, wirkt vollständig nach Reload)"
        } else {
            "UI-Animationen normal (wirkt vollständig nach Reload)"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun openBatteryOptimizationSettings() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val alreadyIgnoring = pm?.isIgnoringBatteryOptimizations(packageName) == true
        if (alreadyIgnoring) {
            Toast.makeText(
                this,
                "Unity Spark ist bereits von der Akku-Optimierung ausgenommen.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            Toast.makeText(
                this,
                "Unity Spark auf 'Keine Einschränkungen' stellen, damit Android es nicht beendet.",
                Toast.LENGTH_LONG
            ).show()
        } catch (_: Exception) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Exception) {
            }
        }
    }

    private fun formatDprCapLabel(cap: Float): String = when {
        cap <= 0f -> "Nativ (volle Auflösung)"
        cap <= 0.8f -> "Ultra-Sparsam (0.75×)"
        cap <= 1.05f -> "Leistung (1.0× – Empfohlen)"
        cap <= 1.3f -> "Ausgewogen (1.25×)"
        else -> "Hoch (1.5×)"
    }

    private fun showRenderScalePicker() {
        val labels = arrayOf(
            "Ultra-Sparsam (0.75× – max. FPS & RAM-Schutz)",
            "Leistung (1.0× – Empfohlen, ~7× weniger GPU-Last)",
            "Ausgewogen (1.25× – schärfere 3D-Szene)",
            "Hoch (1.5× – hohe GPU-Last)",
            "Nativ (volle Display-Auflösung – langsam)"
        )
        val values = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 0f)
        val current = getRenderDprCapPref()
        val selected = values.indices.minByOrNull { abs(values[it] - current) } ?: 1

        AlertDialog.Builder(this)
            .setTitle("3D-Auflösung wählen (UI bleibt scharf)")
            .setSingleChoiceItems(labels, selected) { dlg, idx ->
                val newCap = values[idx]
                prefs.edit().putFloat(KEY_RENDER_DPR_CAP, newCap).apply()
                reinstallDocumentStartPatch()
                dlg.dismiss()
                Toast.makeText(this, "3D-Auflösung geändert, lade neu…", Toast.LENGTH_SHORT).show()
                webView.reload()
            }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
    }

    private fun showFpsPicker() {
        val labels = arrayOf(
            "30 FPS (sehr stabil & kühl)",
            "45 FPS (guter Kompromiss)",
            "60 FPS (Empfohlen – verhindert Überhitzung)",
            "Nativ (120 / 144 Hz – hoher Akku-/GPU-Verbrauch)"
        )
        val values = intArrayOf(30, 45, 60, 0)
        val selected = values.indexOf(getTargetFpsPref()).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("FPS-Limit wählen (wirkt sofort)")
            .setSingleChoiceItems(labels, selected) { dlg, idx ->
                val newFps = values[idx]
                prefs.edit().putInt(KEY_TARGET_FPS, newFps).apply()
                applyPreferredRefreshRate(newFps)
                reinstallDocumentStartPatch()
                webView.evaluateJavascript("window.__sparkTargetFps = $newFps;", null)
                dlg.dismiss()
                val label = if (newFps > 0) "$newFps FPS" else "Nativ"
                Toast.makeText(this, "FPS-Limit aktiv: $label", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Abbrechen", null)
            .setOnDismissListener { applyImmersiveFullscreen() }
            .show()
    }

    private fun restartAppProcess() {
        CookieManager.getInstance().flush()
        SparkKeepAliveService.stop(this)
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent != null && launchIntent.component != null) {
            val restartIntent = Intent.makeRestartActivityTask(launchIntent.component)
            startActivity(restartIntent)
            Process.killProcess(Process.myPid())
        } else {
            recreate()
        }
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
                reinstallDocumentStartPatch()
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
            "WASM32 (Empfohlen – 20–50% schneller & weniger RAM)",
            "WASM64 (64-Bit – mehr RAM-Verbrauch)",
            "Auto (Browser entscheidet)"
        )
        val values = arrayOf("32", "64", "auto")
        val selected = values.indexOf(getWasmModePref()).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Engine-Modus wählen")
            .setSingleChoiceItems(labels, selected) { dlg, idx ->
                val mode = values[idx]
                prefs.edit().putString(KEY_WASM_MODE, mode).apply()
                reinstallDocumentStartPatch()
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

    private fun formatRamSummary(): String {
        val info = getMemoryInfo()
        val availGb = info.availMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val totalGb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f / %.1f GB frei", availGb, totalGb)
    }

    private fun formatDiagnosticsText(rawJson: String?, includeErrors: Boolean = true): String {
        val ramLine = "RAM: ${formatRamSummary()}"
        if (rawJson.isNullOrBlank()) {
            return "WebView Chrome: ${chromeVersion.full} | $ramLine\nPrüfe Desktop-/GPU-Status…"
        }
        return try {
            val j = JSONObject(rawJson)
            val webgpuApi = j.optBoolean("webgpuApi", false)
            val webgpuAdapter = j.optString("webgpuAdapter", "unbekannt")
            val webgl2 = j.optBoolean("webgl2", false)
            val renderer = j.optString("renderer", "unbekannt")
            val viewport = j.optString("viewport", "-")
            val canvasSize = j.optString("canvasSize", "-")
            val effectiveDpr = j.optString("effectiveDpr", "-")
            val liveFps = j.optInt("liveFps", -1)
            val wasmHeapMb = j.optInt("wasmHeapMb", -1)
            val engine = j.optString("engineArch", "-")
            val graphicsTier = j.optString("graphicsTier", getGraphicsTierPref())
            val online = j.optBoolean("online", true)
            val surfaceVisible = j.optBoolean("surfaceVisible", true)
            val uaPlatform = j.optString("uaPlatform", "-")
            val uaMobile = j.opt("uaMobile")
            val fpsCap = getTargetFpsPref()
            val fpsCapText = if (fpsCap > 0) "$fpsCap" else "Nativ"
            val fpsText = if (liveFps >= 0) "$liveFps (Limit $fpsCapText)" else "Limit $fpsCapText"
            val bgStatus = if (isBgKeepAliveEnabled()) {
                "Aktiv (${getBgFpsPref()} FPS Sparmodus)"
            } else {
                "Aus"
            }
            val onlineStatus = if (online && surfaceVisible) {
                "Online & Aktiv"
            } else if (online) {
                "Online (verdeckt)"
            } else {
                "Offline"
            }

            buildString {
                appendLine("WebView: Chromium ${chromeVersion.full} | $ramLine")
                appendLine("Profil: $uaPlatform (mobile=$uaMobile) | Engine: $engine" +
                    if (wasmHeapMb > 0) " (${wasmHeapMb} MB)" else "")
                appendLine("3D-Canvas: $canvasSize (DPR $effectiveDpr) | FPS: $fpsText")
                appendLine("Grafik-Stufe: $graphicsTier | Status: $onlineStatus")
                appendLine("Hintergrund: $bgStatus")
                appendLine("Viewport: $viewport")
                appendLine("WebGL2: ${if (webgl2) "OK" else "FEHLT"} ($renderer)")
                appendLine("WebGPU: ${if (webgpuApi) webgpuAdapter else "nicht aktiv"}")
                if (gpuLostSinceStart) {
                    appendLine()
                    appendLine("⚠ GPU-Gerät wurde verloren. Bitte 'App neu starten' wählen, um den GPU-Adapter sauber zurückzusetzen.")
                } else if (!webgpuApi || !webgpuAdapter.startsWith("OK")) {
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
            "WebView Chrome: ${chromeVersion.full} | $ramLine"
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
        isActivityInBackground = false
        val bgEnabled = isBgKeepAliveEnabled()
        webView.keepAliveInBackground = bgEnabled
        webView.onResume()
        webView.evaluateJavascript(
            "window.__sparkBgKeepAlive = $bgEnabled; if (window.__sparkSetBgLowPower) window.__sparkSetBgLowPower(false);",
            null
        )
        if (bgEnabled) {
            SparkKeepAliveService.startOrUpdate(this, inBackground = false, bgFps = getBgFpsPref())
        } else {
            SparkKeepAliveService.stop(this)
        }
        applyPreferredRefreshRate(getTargetFpsPref())
        applyImmersiveFullscreen()
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        isActivityInBackground = true
        if (isBgKeepAliveEnabled() && !isFinishing) {
            val bgFps = getBgFpsPref()
            webView.keepAliveInBackground = true
            webView.evaluateJavascript(
                "window.__sparkBgKeepAlive = true; if (window.__sparkSetBgLowPower) window.__sparkSetBgLowPower(true, $bgFps);",
                null
            )
            SparkKeepAliveService.startOrUpdate(this, inBackground = true, bgFps = bgFps)
            val availMb = getMemoryInfo().availMem / (1024L * 1024L)
            if (availMb in 1..1536) {
                webView.clearCache(false)
            }
        } else {
            webView.keepAliveInBackground = false
            webView.onPause()
        }
        super.onPause()
    }

    override fun onDisableBackgroundFromNotification() {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            prefs.edit().putBoolean(KEY_BG_KEEP_ALIVE, false).apply()
            if (::webView.isInitialized) {
                webView.keepAliveInBackground = false
                reinstallDocumentStartPatch()
                webView.evaluateJavascript(
                    "window.__sparkBgKeepAlive = false; if (window.__sparkSetBgLowPower) window.__sparkSetBgLowPower(false);",
                    null
                )
                if (isActivityInBackground) {
                    webView.onPause()
                }
            }
            Toast.makeText(this, "Hintergrund-Sparmodus beendet", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onQuitAppFromNotification() {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.keepAliveInBackground = false
            }
            SparkKeepAliveService.stop(this)
            finishAndRemoveTask()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                val availMb = getMemoryInfo().availMem / (1024L * 1024L)
                appendNativeLog("MEM-TRIM: level=$level, frei=${availMb}MB")
                if (level != ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && ::webView.isInitialized) {
                    // Frees only Blink's in-RAM cache; preserves the ~335 MB disk cache.
                    webView.clearCache(false)
                }
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        val availMb = getMemoryInfo().availMem / (1024L * 1024L)
        appendNativeLog("MEM-LOW: frei=${availMb}MB")
        if (::webView.isInitialized) {
            webView.clearCache(false)
        }
    }

    override fun onDestroy() {
        if (SparkKeepAliveService.listener === this) {
            SparkKeepAliveService.listener = null
        }
        SparkKeepAliveService.stop(this)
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
        fun onGpuDeviceLost(reason: String) {
            gpuLostSinceStart = true
            appendNativeLog("GPU-LOST: ${reason.take(200)}")
            runOnUiThread {
                Toast.makeText(
                    this@MainActivity,
                    "GPU verloren – nach dem Speichern über ⚙ 'App neu starten' wählen",
                    Toast.LENGTH_LONG
                ).show()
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
        private const val KEY_RENDER_DPR_CAP = "render_dpr_cap"
        private const val KEY_TARGET_FPS = "target_fps"
        private const val KEY_WASM_MODE = "wasm_mode"
        private const val KEY_GRAPHICS_TIER = "graphics_tier"
        private const val KEY_REDUCED_MOTION = "reduced_motion"
        private const val KEY_BG_KEEP_ALIVE = "bg_keep_alive"
        private const val KEY_BG_FPS = "bg_fps"
        private const val KEY_NOTIF_PROMPTED = "notif_prompted"

        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val WARN_FILTER_REGEX = Regex(
            "unity|wasm|webgpu|webgl|phys|shader|exception|abort|memory|context|error|fail",
            RegexOption.IGNORE_CASE
        )
    }
}
