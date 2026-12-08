package de.crazymine.unityspark

import android.content.Context
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

object DesktopProfile {
    const val SPARK_EDITOR_URL = "https://spark.unity.com/editor/"
    const val DEFAULT_VIEWPORT_WIDTH = 0

    val ALLOWED_ORIGINS: Set<String> = setOf(
        "https://spark.unity.com",
        "https://*.unity.com",
        "https://*.unity3d.com"
    )

    data class ChromeVersion(val major: String, val full: String)

    fun detectWebViewChromeVersion(context: Context): ChromeVersion {
        val pkg = WebViewCompat.getCurrentLoadedWebViewPackage()
        val raw = pkg?.versionName.orEmpty()
        val match = Regex("""^(\d+)(?:\.(\d+)\.(\d+)\.(\d+))?""").find(raw)
        if (match != null) {
            val major = match.groupValues[1]
            val full = if (raw.count { it == '.' } >= 3) raw else "$major.0.0.0"
            return ChromeVersion(major = major, full = full)
        }
        return ChromeVersion(major = "136", full = "136.0.0.0")
    }

    fun desktopUserAgent(version: ChromeVersion): String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/${version.full} Safari/537.36"

    fun applyUserAgentAndHints(webView: WebView, version: ChromeVersion) {
        val settings = webView.settings
        settings.userAgentString = desktopUserAgent(version)

        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            val brands = listOf(
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Chromium")
                    .setMajorVersion(version.major)
                    .setFullVersion(version.full)
                    .build(),
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Google Chrome")
                    .setMajorVersion(version.major)
                    .setFullVersion(version.full)
                    .build(),
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Not.A/Brand")
                    .setMajorVersion("99")
                    .setFullVersion("99.0.0.0")
                    .build()
            )
            val metadata = UserAgentMetadata.Builder()
                .setBrandVersionList(brands)
                .setFullVersion(version.full)
                .setPlatform("Windows")
                .setPlatformVersion("15.0.0")
                .setArchitecture("x86")
                .setBitness(64)
                .setMobile(false)
                .build()
            WebSettingsCompat.setUserAgentMetadata(settings, metadata)
        }
    }

    fun installDocumentStartPatch(
        webView: WebView,
        version: ChromeVersion,
        viewportWidthPx: Int
    ): ScriptHandler? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return null
        }
        val script = buildDocumentStartJs(version, viewportWidthPx)
        return WebViewCompat.addDocumentStartJavaScript(webView, script, ALLOWED_ORIGINS)
    }

    fun buildDocumentStartJs(version: ChromeVersion, viewportWidthPx: Int): String {
        val major = version.major
        val full = version.full
        return """
            (function() {
              if (window.__unitySparkDesktopPatched) return;
              window.__unitySparkDesktopPatched = true;

              try {
                Object.defineProperty(navigator, 'platform', {
                  get: function() { return 'Win32'; },
                  configurable: true
                });
              } catch (e) {}

              try {
                var brands = [
                  { brand: 'Chromium', version: '$major' },
                  { brand: 'Google Chrome', version: '$major' },
                  { brand: 'Not.A/Brand', version: '99' }
                ];
                var fullBrands = [
                  { brand: 'Chromium', version: '$full' },
                  { brand: 'Google Chrome', version: '$full' },
                  { brand: 'Not.A/Brand', version: '99.0.0.0' }
                ];
                var uaData = {
                  brands: brands,
                  mobile: false,
                  platform: 'Windows',
                  getHighEntropyValues: function(hints) {
                    return Promise.resolve({
                      brands: brands,
                      fullVersionList: fullBrands,
                      mobile: false,
                      platform: 'Windows',
                      platformVersion: '15.0.0',
                      architecture: 'x86',
                      bitness: '64',
                      model: '',
                      uaFullVersion: '$full',
                      wow64: false
                    });
                  },
                  toJSON: function() {
                    return { brands: brands, mobile: false, platform: 'Windows' };
                  }
                };
                Object.defineProperty(navigator, 'userAgentData', {
                  get: function() { return uaData; },
                  configurable: true
                });
              } catch (e) {}

              try {
                if (typeof window.matchMedia === 'function') {
                  var origMatchMedia = window.matchMedia.bind(window);
                  window.matchMedia = function(query) {
                    var mql = origMatchMedia(query);
                    var q = String(query || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    var override = null;
                    if (q === '(pointer: coarse)' || q === '(any-pointer: coarse)') override = false;
                    else if (q === '(pointer: fine)' || q === '(any-pointer: fine)' || q === '(hover: hover)' || q === '(any-hover: hover)') override = true;
                    if (override === null) return mql;
                    return new Proxy(mql, {
                      get: function(target, prop) {
                        if (prop === 'matches') return override;
                        var val = target[prop];
                        return typeof val === 'function' ? val.bind(target) : val;
                      }
                    });
                  };
                }
              } catch (e) {}

              try {
                window.__sparkErrorLog = [];
                var pushErr = function(msg) {
                  try {
                    var s = String(msg || '').replace(/\s+/g, ' ').trim().slice(0, 240);
                    if (!s) return;
                    if (window.__sparkErrorLog[window.__sparkErrorLog.length - 1] === s) return;
                    window.__sparkErrorLog.push(s);
                    if (window.__sparkErrorLog.length > 25) window.__sparkErrorLog.shift();
                  } catch (e) {}
                };
                var fmtArgs = function(args) {
                  var parts = [];
                  for (var i = 0; i < args.length; i++) {
                    var a = args[i];
                    if (a instanceof Error) parts.push(a.name + ': ' + a.message);
                    else if (typeof a === 'object' && a !== null) {
                      try { parts.push(JSON.stringify(a)); } catch (_) { parts.push(String(a)); }
                    } else parts.push(String(a));
                  }
                  return parts.join(' ');
                };
                var origErr = console.error;
                console.error = function() {
                  pushErr('ERR: ' + fmtArgs(arguments));
                  return origErr.apply(console, arguments);
                };
                var origWarn = console.warn;
                console.warn = function() {
                  var msg = fmtArgs(arguments);
                  if (/unity|wasm|webgpu|webgl|phys|shader|exception|abort|memory|context|error|fail/i.test(msg)) {
                    pushErr('WARN: ' + msg);
                  }
                  return origWarn.apply(console, arguments);
                };
                window.addEventListener('studio:gpu-device-lost', function(ev) {
                  var d = ev && ev.detail ? ev.detail : {};
                  pushErr('GPU-LOST: ' + (d.source || '?') + ' / ' + (d.reason || '?') + ' ' + (d.message || ''));
                });
                window.addEventListener('studio:webgpu-error', function(ev) {
                  var d = ev && ev.detail ? ev.detail : {};
                  pushErr('WEBGPU: ' + (d.message || ''));
                });
                window.addEventListener('error', function(ev) {
                  if (ev && ev.message) pushErr('JS: ' + ev.message);
                });
                window.addEventListener('unhandledrejection', function(ev) {
                  var r = ev ? ev.reason : '';
                  pushErr('PROMISE: ' + (r && r.message ? r.message : r));
                });
              } catch (e) {}

              var targetWidth = $viewportWidthPx;
              function applyDesktopViewport() {
                try {
                  if (location.hostname !== 'spark.unity.com') return;
                  if (targetWidth <= 0) return;
                  var head = document.head || document.documentElement;
                  if (!head) return;
                  var meta = document.querySelector('meta[name="viewport"]');
                  if (!meta) {
                    meta = document.createElement('meta');
                    meta.name = 'viewport';
                    head.insertBefore(meta, head.firstChild);
                  }
                  meta.content = 'width=' + targetWidth + ', user-scalable=no';
                } catch (e) {}
              }
              if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', applyDesktopViewport, { once: true });
              } else {
                applyDesktopViewport();
              }
            })();
        """.trimIndent()
    }

    const val DIAGNOSTICS_JS: String = """
        (async function() {
          var out = {
            url: location.href,
            ua: navigator.userAgent,
            platform: navigator.platform,
            uaMobile: navigator.userAgentData ? navigator.userAgentData.mobile : null,
            uaPlatform: navigator.userAgentData ? navigator.userAgentData.platform : null,
            viewport: window.innerWidth + 'x' + window.innerHeight + ' (dpr ' + window.devicePixelRatio + ')',
            engineArch: window.__studioEngineArch || 'noch nicht geladen',
            webgl2: false,
            renderer: 'unbekannt',
            webgpuApi: false,
            webgpuAdapter: 'nicht verfügbar',
            errors: Array.isArray(window.__sparkErrorLog) ? window.__sparkErrorLog.slice(-25) : []
          };
          try {
            var c = document.createElement('canvas');
            c.width = 1;
            c.height = 1;
            c.dataset.gpuMonitorIgnore = '';
            var gl = c.getContext('webgl2');
            if (gl) {
              out.webgl2 = true;
              var ext = gl.getExtension('WEBGL_debug_renderer_info');
              out.renderer = String(gl.getParameter(ext ? ext.UNMASKED_RENDERER_WEBGL : gl.RENDERER) || 'WebGL2');
              var lose = gl.getExtension('WEBGL_lose_context');
              if (lose) lose.loseContext();
            }
          } catch (e) {
            out.renderer = 'Fehler: ' + e;
          }
          try {
            if (navigator.gpu && typeof navigator.gpu.requestAdapter === 'function') {
              out.webgpuApi = true;
              var adapter = await navigator.gpu.requestAdapter();
              if (adapter) {
                var info = adapter.info ? (adapter.info.vendor + ' ' + adapter.info.architecture).trim() : '';
                out.webgpuAdapter = info ? ('OK (' + info + ')') : 'OK';
              } else {
                out.webgpuAdapter = 'null (kein GPU-Adapter)';
              }
            }
          } catch (e) {
            out.webgpuAdapter = 'Fehler: ' + e;
          }
          if (window.AndroidSpark && window.AndroidSpark.onDiagnostics) {
            window.AndroidSpark.onDiagnostics(JSON.stringify(out));
          }
        })();
    """
}
