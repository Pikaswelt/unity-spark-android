import Foundation

enum DesktopProfile {
    static let sparkEditorURL = "https://spark.unity.com/editor/"
    static let defaultViewportWidth = 0

    // Authentic macOS Safari 26 desktop User-Agent so WebKit + Metal WebGPU match Safari 26 on macOS.
    static let desktopUserAgent =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"

    static func buildDocumentStartJS(viewportWidthPx: Int) -> String {
        return """
        (function() {
          if (window.__unitySparkDesktopPatched) return;
          window.__unitySparkDesktopPatched = true;

          // Unity Spark checks:
          // /iPhone|iPad|iPod/.test(ua) || (maxTouchPoints > 1 && platform === 'MacIntel' && /AppleWebKit/.test(ua) && !/Chrome/.test(ua))
          // Setting maxTouchPoints = 0 passes desktop detection while native touch/pointer events stay intact.
          try {
            Object.defineProperty(navigator, 'platform', {
              get: function() { return 'MacIntel'; },
              configurable: true
            });
          } catch (e) {}

          try {
            Object.defineProperty(navigator, 'maxTouchPoints', {
              get: function() { return 0; },
              configurable: true
            });
          } catch (e) {}

          try {
            if (typeof window.matchMedia === 'function') {
              var origMatchMedia = window.matchMedia.bind(window);
              window.matchMedia = function(query) {
                var mql = origMatchMedia(query);
                var q = String(query || '').replace(/\\s+/g, ' ').trim().toLowerCase();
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
                var s = String(msg || '').replace(/\\s+/g, ' ').trim().slice(0, 240);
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

          var targetWidth = \(viewportWidthPx);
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
        """
    }

    static let diagnosticsJS: String = """
    (async function() {
      var out = {
        url: location.href,
        ua: navigator.userAgent,
        platform: navigator.platform,
        maxTouchPoints: navigator.maxTouchPoints,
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
            var info = adapter.info ? ((adapter.info.vendor || '') + ' ' + (adapter.info.architecture || '')).trim() : '';
            out.webgpuAdapter = info ? ('OK (' + info + ')') : 'OK';
          } else {
            out.webgpuAdapter = 'null (kein GPU-Adapter)';
          }
        }
      } catch (e) {
        out.webgpuAdapter = 'Fehler: ' + e;
      }
      if (window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.sparkDiag) {
        window.webkit.messageHandlers.sparkDiag.postMessage(JSON.stringify(out));
      }
    })();
    """
}
