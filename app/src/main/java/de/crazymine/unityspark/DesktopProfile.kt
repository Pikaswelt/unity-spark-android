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
    const val DEFAULT_RENDER_DPR_CAP = 1.0f
    const val DEFAULT_TARGET_FPS = 60
    const val DEFAULT_WASM_MODE = "32"
    const val DEFAULT_GRAPHICS_TIER = "standard"
    const val DEFAULT_REDUCED_MOTION = true
    const val DEFAULT_BG_KEEP_ALIVE = true
    const val DEFAULT_BG_FPS = 2

    data class PerformanceConfig(
        val viewportWidthPx: Int = DEFAULT_VIEWPORT_WIDTH,
        val renderDprCap: Float = DEFAULT_RENDER_DPR_CAP,
        val targetFps: Int = DEFAULT_TARGET_FPS,
        val wasmMode: String = DEFAULT_WASM_MODE,
        val graphicsTier: String = DEFAULT_GRAPHICS_TIER,
        val reducedMotion: Boolean = DEFAULT_REDUCED_MOTION,
        val bgKeepAlive: Boolean = DEFAULT_BG_KEEP_ALIVE,
        val bgFps: Int = DEFAULT_BG_FPS
    )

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
        perf: PerformanceConfig
    ): ScriptHandler? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return null
        }
        val script = buildDocumentStartJs(version, perf)
        return WebViewCompat.addDocumentStartJavaScript(webView, script, ALLOWED_ORIGINS)
    }

    fun buildDocumentStartJs(version: ChromeVersion, perf: PerformanceConfig): String {
        val major = version.major
        val full = version.full
        val viewportWidthPx = perf.viewportWidthPx
        val renderDprCap = perf.renderDprCap
        val targetFps = perf.targetFps
        val safeWasmMode = when (perf.wasmMode) {
            "32", "64" -> perf.wasmMode
            else -> "auto"
        }
        val safeGraphicsTier = when (perf.graphicsTier) {
            "low", "standard", "high" -> perf.graphicsTier
            else -> DEFAULT_GRAPHICS_TIER
        }
        val reducedMotion = perf.reducedMotion
        val bgKeepAlive = perf.bgKeepAlive
        val bgFps = perf.bgFps.coerceIn(1, 10)
        return """
            (function() {
              window.__sparkDprCap = $renderDprCap;
              window.__sparkTargetFps = $targetFps;
              window.__sparkGraphicsTier = '$safeGraphicsTier';
              window.__sparkReducedMotion = $reducedMotion;
              window.__sparkBgKeepAlive = $bgKeepAlive;
              window.__sparkBgFps = $bgFps;
              if (typeof window.__sparkInBg !== 'boolean') window.__sparkInBg = false;

              try {
                if (location.hostname === 'spark.unity.com') {
                  var wasmMode = '$safeWasmMode';
                  if (wasmMode === '32' || wasmMode === '64') {
                    sessionStorage.setItem('studio.wasmArch', wasmMode);
                  } else {
                    sessionStorage.removeItem('studio.wasmArch');
                  }
                }
              } catch (e) {}

              if (window.__unitySparkDesktopPatched) return;
              window.__unitySparkDesktopPatched = true;

              try {
                Object.defineProperty(navigator, 'platform', {
                  get: function() { return 'Win32'; },
                  configurable: true
                });
              } catch (e) {}

              try {
                if (window.__sparkGraphicsTier === 'low') {
                  Object.defineProperty(navigator, 'deviceMemory', {
                    get: function() { return 4; },
                    configurable: true
                  });
                }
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
                var patchWebGlGetParam = function(ctor) {
                  if (!ctor || !ctor.prototype || !ctor.prototype.getParameter) return;
                  var origGetParam = ctor.prototype.getParameter;
                  ctor.prototype.getParameter = function(pname) {
                    var realVal = origGetParam.call(this, pname);
                    if (pname === 0x9246 && typeof realVal === 'string') {
                      if (!window.__sparkRealRenderer) window.__sparkRealRenderer = realVal;
                      if (!this.__sparkDiagProbe &&
                          (window.__sparkGraphicsTier === 'standard' || window.__sparkGraphicsTier === 'low')) {
                        return 'ANGLE (Intel, Mobile Standard 0x00007D45)';
                      }
                    }
                    return realVal;
                  };
                };
                patchWebGlGetParam(window.WebGLRenderingContext);
                patchWebGlGetParam(window.WebGL2RenderingContext);
              } catch (e) {}

              try {
                var docProto = Document.prototype;
                var origHiddenDesc = Object.getOwnPropertyDescriptor(docProto, 'hidden');
                var origVisDesc = Object.getOwnPropertyDescriptor(docProto, 'visibilityState');
                var origWebkitHiddenDesc = Object.getOwnPropertyDescriptor(docProto, 'webkitHidden');
                var origWebkitVisDesc = Object.getOwnPropertyDescriptor(docProto, 'webkitVisibilityState');
                var origHasFocus = docProto.hasFocus;

                if (origHiddenDesc && origHiddenDesc.get) {
                  Object.defineProperty(docProto, 'hidden', {
                    configurable: true,
                    get: function() {
                      return window.__sparkBgKeepAlive ? false : origHiddenDesc.get.call(this);
                    }
                  });
                }
                if (origVisDesc && origVisDesc.get) {
                  Object.defineProperty(docProto, 'visibilityState', {
                    configurable: true,
                    get: function() {
                      return window.__sparkBgKeepAlive ? 'visible' : origVisDesc.get.call(this);
                    }
                  });
                }
                if (origWebkitHiddenDesc && origWebkitHiddenDesc.get) {
                  Object.defineProperty(docProto, 'webkitHidden', {
                    configurable: true,
                    get: function() {
                      return window.__sparkBgKeepAlive ? false : origWebkitHiddenDesc.get.call(this);
                    }
                  });
                }
                if (origWebkitVisDesc && origWebkitVisDesc.get) {
                  Object.defineProperty(docProto, 'webkitVisibilityState', {
                    configurable: true,
                    get: function() {
                      return window.__sparkBgKeepAlive ? 'visible' : origWebkitVisDesc.get.call(this);
                    }
                  });
                }
                if (typeof origHasFocus === 'function') {
                  docProto.hasFocus = function() {
                    if (window.__sparkBgKeepAlive && window.__sparkInBg) return true;
                    return origHasFocus.call(this);
                  };
                }

                var blockBgEvent = function(ev) {
                  if (window.__sparkBgKeepAlive) {
                    ev.stopImmediatePropagation();
                  }
                };
                document.addEventListener('visibilitychange', blockBgEvent, true);
                document.addEventListener('webkitvisibilitychange', blockBgEvent, true);
                window.addEventListener('visibilitychange', blockBgEvent, true);
                window.addEventListener('pagehide', blockBgEvent, true);
                document.addEventListener('freeze', blockBgEvent, true);
                window.addEventListener('blur', function(ev) {
                  if (window.__sparkBgKeepAlive && ev.target === window &&
                      (window.__sparkInBg || (typeof origHasFocus === 'function' && !origHasFocus.call(document)))) {
                    ev.stopImmediatePropagation();
                  }
                }, true);
              } catch (e) {}

              try {
                var nativeRaf = window.requestAnimationFrame.bind(window);
                var nativeCancelRaf = window.cancelAnimationFrame.bind(window);
                var nativeSetTimeout = window.setTimeout.bind(window);
                var nativeClearTimeout = window.clearTimeout.bind(window);
                var rafQueue = [];
                var rafById = new Map();
                var rafNextId = 1;
                var rafHandle = null;
                var bgTimer = null;
                var lastFgFlush = 0;

                var drainQueue = function(ts) {
                  var batch = rafQueue;
                  rafQueue = [];
                  for (var i = 0; i < batch.length; i++) {
                    var item = batch[i];
                    if (item.cancelled) continue;
                    rafById.delete(item.id);
                    try {
                      item.cb(ts);
                    } catch (err) {
                      try { console.error(err); } catch (_) {}
                    }
                  }
                };

                var flushBg = function() {
                  bgTimer = null;
                  if (!window.__sparkInBg || !window.__sparkBgKeepAlive) {
                    if (rafQueue.length > 0) scheduleTick();
                    return;
                  }
                  drainQueue(performance.now());
                  if (rafQueue.length > 0) scheduleTick();
                };

                var flushFg = function(ts) {
                  rafHandle = null;
                  if (window.__sparkInBg && window.__sparkBgKeepAlive) {
                    if (rafQueue.length > 0) scheduleTick();
                    return;
                  }
                  drainQueue(ts);
                  if (rafQueue.length > 0) scheduleTick();
                };

                var scheduleTick = function() {
                  if (rafHandle !== null || bgTimer !== null || rafQueue.length === 0) return;
                  if (window.__sparkInBg && window.__sparkBgKeepAlive) {
                    var bgFps = Math.max(1, Number(window.__sparkBgFps || 2));
                    var delay = Math.max(100, Math.round(1000 / bgFps));
                    bgTimer = nativeSetTimeout(flushBg, delay);
                  } else {
                    rafHandle = nativeRaf(flushFg);
                  }
                };

                window.requestAnimationFrame = function(cb) {
                  if (typeof cb !== 'function') return 0;
                  var id = rafNextId++;
                  var item = { id: id, cb: cb, cancelled: false };
                  rafQueue.push(item);
                  rafById.set(id, item);
                  scheduleTick();
                  return id;
                };

                window.cancelAnimationFrame = function(id) {
                  var item = rafById.get(id);
                  if (item) {
                    item.cancelled = true;
                    rafById.delete(id);
                  }
                };

                var ensureBgCss = function() {
                  try {
                    if (document.getElementById('__spark_bg_style')) return;
                    var head = document.head || document.documentElement;
                    if (!head) return;
                    var st = document.createElement('style');
                    st.id = '__spark_bg_style';
                    st.textContent = 'html.spark-bg-lowpower *, html.spark-bg-lowpower *::before, html.spark-bg-lowpower *::after { animation-play-state: paused !important; transition-duration: 0s !important; }';
                    head.appendChild(st);
                  } catch (_) {}
                };

                window.__sparkSetBgLowPower = function(active, bgFps) {
                  window.__sparkInBg = !!active;
                  if (typeof bgFps === 'number' && bgFps > 0) {
                    window.__sparkBgFps = bgFps;
                  }
                  try {
                    ensureBgCss();
                    if (document.documentElement) {
                      document.documentElement.classList.toggle('spark-bg-lowpower', !!active);
                    }
                  } catch (_) {}
                  if (rafHandle !== null) {
                    nativeCancelRaf(rafHandle);
                    rafHandle = null;
                  }
                  if (bgTimer !== null) {
                    nativeClearTimeout(bgTimer);
                    bgTimer = null;
                  }
                  lastFgFlush = 0;
                  if (rafQueue.length > 0) {
                    scheduleTick();
                  }
                };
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
                    else if (window.__sparkReducedMotion && q === '(prefers-reduced-motion: reduce)') override = true;
                    else if (window.__sparkReducedMotion && q === '(prefers-reduced-motion: no-preference)') override = false;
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
                var wrapUnityLoader = function() {
                  var fn = window.createUnityInstance;
                  if (typeof fn !== 'function' || fn.__sparkWrapped) return;
                  var wrapped = function(canvas, config, onProgress) {
                    try {
                      window.__sparkCanvas = canvas || null;
                      var cfg = Object.assign({}, config || {});
                      var dprCap = Number(window.__sparkDprCap || 0);
                      var nativeDpr = window.devicePixelRatio || 1;
                      if (dprCap > 0) {
                        cfg.devicePixelRatio = Math.min(nativeDpr, dprCap);
                      }
                      window.__sparkEffectiveDpr = cfg.devicePixelRatio || nativeDpr;

                      var origErrHandler = typeof cfg.errorHandler === 'function' ? cfg.errorHandler : null;
                      cfg.errorHandler = function(errMsg, url, line) {
                        if (String(errMsg || '').indexOf('ResizeObserver loop') !== -1) {
                          return true;
                        }
                        return origErrHandler ? origErrHandler.call(this, errMsg, url, line) : false;
                      };

                      var origPre = typeof cfg.preMainLoop === 'function' ? cfg.preMainLoop : null;
                      var lastFrameMs = 0;
                      var fpsCount = 0;
                      var fpsWindowMs = 0;
                      window.__sparkLiveFps = 0;
                      cfg.preMainLoop = function() {
                        if (origPre && origPre() === false) return false;
                        var now = performance.now();
                        var fpsCap = (window.__sparkInBg && window.__sparkBgKeepAlive)
                          ? Math.max(1, Number(window.__sparkBgFps || 2))
                          : Number(window.__sparkTargetFps || 0);
                        if (fpsCap > 0) {
                          var minInterval = (1000 / fpsCap) - 2.0;
                          if (lastFrameMs > 0 && (now - lastFrameMs) < minInterval) {
                            return false;
                          }
                        }
                        lastFrameMs = now;
                        if (fpsWindowMs === 0) {
                          fpsWindowMs = now;
                          fpsCount = 1;
                        } else {
                          fpsCount++;
                          var elapsed = now - fpsWindowMs;
                          if (elapsed >= 1000) {
                            window.__sparkLiveFps = Math.round((fpsCount * 1000) / elapsed);
                            fpsCount = 0;
                            fpsWindowMs = now;
                          }
                        }
                        return true;
                      };
                      return fn.call(this, canvas, cfg, onProgress);
                    } catch (err) {
                      return fn.call(this, canvas, config, onProgress);
                    }
                  };
                  wrapped.__sparkWrapped = true;
                  window.createUnityInstance = wrapped;
                };
                document.addEventListener('load', wrapUnityLoader, true);
                window.addEventListener('load', wrapUnityLoader, true);
                document.addEventListener('DOMContentLoaded', wrapUnityLoader, { once: true });
              } catch (e) {}

              try {
                window.__sparkErrorLog = [];
                var logWindowStart = 0;
                var logWindowCount = 0;
                var warnFilter = /unity|wasm|webgpu|webgl|phys|shader|exception|abort|memory|context|error|fail/i;
                var pushErr = function(msg) {
                  try {
                    var now = Date.now();
                    if (now - logWindowStart > 1000) {
                      logWindowStart = now;
                      logWindowCount = 0;
                    }
                    if (logWindowCount >= 8) return;
                    var s = String(msg || '').replace(/\s+/g, ' ').trim().slice(0, 240);
                    if (!s) return;
                    if (window.__sparkErrorLog[window.__sparkErrorLog.length - 1] === s) return;
                    logWindowCount++;
                    window.__sparkErrorLog.push(s);
                    if (window.__sparkErrorLog.length > 25) window.__sparkErrorLog.shift();
                  } catch (e) {}
                };
                var fmtArgs = function(args) {
                  var parts = [];
                  var len = Math.min(args.length, 4);
                  for (var i = 0; i < len; i++) {
                    var a = args[i];
                    if (typeof a === 'string') parts.push(a.slice(0, 200));
                    else if (a instanceof Error) parts.push(a.name + ': ' + a.message);
                    else if (a !== null && typeof a === 'object') parts.push(a.message ? String(a.message) : String(a));
                    else parts.push(String(a));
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
                  if (arguments.length > 0) {
                    if (arguments.length === 1 && typeof arguments[0] === 'string' && !warnFilter.test(arguments[0])) {
                      return origWarn.apply(console, arguments);
                    }
                    var msg = fmtArgs(arguments);
                    if (warnFilter.test(msg)) {
                      pushErr('WARN: ' + msg);
                    }
                  }
                  return origWarn.apply(console, arguments);
                };
                window.addEventListener('studio:gpu-device-lost', function(ev) {
                  var d = ev && ev.detail ? ev.detail : {};
                  var summary = (d.source || '?') + ' / ' + (d.reason || '?') + ' ' + (d.message || '');
                  pushErr('GPU-LOST: ' + summary);
                  try {
                    if (window.AndroidSpark && window.AndroidSpark.onGpuDeviceLost) {
                      window.AndroidSpark.onGpuDeviceLost(summary.slice(0, 240));
                    }
                  } catch (_) {}
                });
                window.addEventListener('studio:webgpu-error', function(ev) {
                  var d = ev && ev.detail ? ev.detail : {};
                  pushErr('WEBGPU: ' + (d.message || ''));
                });
                window.addEventListener('error', function(ev) {
                  var msg = ev && ev.message ? String(ev.message) : '';
                  if (msg.indexOf('ResizeObserver loop') !== -1) {
                    ev.stopImmediatePropagation();
                    ev.preventDefault();
                    return;
                  }
                  if (msg) pushErr('JS: ' + msg);
                }, true);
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
          var canvas = window.__sparkCanvas || document.querySelector('#unity-app canvas') || document.querySelector('canvas');
          var canvasSize = canvas ? (canvas.width + 'x' + canvas.height) : '-';
          var wasmHeapMb = -1;
          try {
            var inst = window.unityLite && window.unityLite.instance;
            var mod = inst && inst.Module;
            var buf = mod && (mod.HEAPU32 ? mod.HEAPU32.buffer : (mod.HEAPU8 ? mod.HEAPU8.buffer : null));
            if (buf && buf.byteLength) wasmHeapMb = Math.round(buf.byteLength / 1048576);
          } catch (_) {}
          var jsHeapMb = -1;
          try {
            if (performance && performance.memory && performance.memory.usedJSHeapSize) {
              jsHeapMb = Math.round(performance.memory.usedJSHeapSize / 1048576);
            }
          } catch (_) {}
          var surfaceVisible = true;
          try {
            if (window.unityLite && typeof window.unityLite.isSurfaceVisible === 'function') {
              surfaceVisible = !!window.unityLite.isSurfaceVisible();
            } else {
              surfaceVisible = !document.hidden;
            }
          } catch (_) {}

          var out = {
            url: location.href,
            ua: navigator.userAgent,
            platform: navigator.platform,
            uaMobile: navigator.userAgentData ? navigator.userAgentData.mobile : null,
            uaPlatform: navigator.userAgentData ? navigator.userAgentData.platform : null,
            viewport: window.innerWidth + 'x' + window.innerHeight + ' (dpr ' + (window.devicePixelRatio || 1).toFixed(2) + ')',
            canvasSize: canvasSize,
            effectiveDpr: window.__sparkEffectiveDpr ? Number(window.__sparkEffectiveDpr).toFixed(2) : '-',
            liveFps: typeof window.__sparkLiveFps === 'number' ? window.__sparkLiveFps : -1,
            wasmHeapMb: wasmHeapMb,
            jsHeapMb: jsHeapMb,
            engineArch: window.__studioEngineArch || 'noch nicht geladen',
            graphicsTier: window.__sparkGraphicsTier || 'standard',
            online: navigator.onLine !== false,
            surfaceVisible: surfaceVisible,
            webgl2: false,
            renderer: window.__sparkRealRenderer || 'unbekannt',
            webgpuApi: false,
            webgpuAdapter: 'nicht verfügbar',
            errors: Array.isArray(window.__sparkErrorLog) ? window.__sparkErrorLog.slice(-25) : []
          };

          var cached = window.__sparkGpuProbeCache;
          if (cached && cached.webgpuOk) {
            out.webgl2 = cached.webgl2;
            out.renderer = window.__sparkRealRenderer || cached.renderer;
            out.webgpuApi = cached.webgpuApi;
            out.webgpuAdapter = cached.webgpuAdapter;
          } else {
            try {
              var c = document.createElement('canvas');
              c.width = 1;
              c.height = 1;
              c.dataset.gpuMonitorIgnore = '';
              var gl = c.getContext('webgl2');
              if (gl) {
                gl.__sparkDiagProbe = true;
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
            window.__sparkGpuProbeCache = {
              webgl2: out.webgl2,
              renderer: out.renderer,
              webgpuApi: out.webgpuApi,
              webgpuAdapter: out.webgpuAdapter,
              webgpuOk: out.webgpuApi && out.webgpuAdapter.indexOf('OK') === 0
            };
          }

          if (window.AndroidSpark && window.AndroidSpark.onDiagnostics) {
            window.AndroidSpark.onDiagnostics(JSON.stringify(out));
          }
        })();
    """
}
