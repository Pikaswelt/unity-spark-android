import UIKit
import WebKit

private final class WeakScriptMessageHandler: NSObject, WKScriptMessageHandler {
    weak var target: WKScriptMessageHandler?
    init(_ target: WKScriptMessageHandler) { self.target = target }
    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.userContentController(userContentController, didReceive: message)
    }
}

final class SparkViewController: UIViewController, WKNavigationDelegate, WKUIDelegate, WKScriptMessageHandler, WKDownloadDelegate {

    private let prefs = UserDefaults.standard
    private let keyViewportWidth = "viewport_width"
    private let keyWasmMode = "wasm_mode"

    private var webView: WKWebView!
    private var progressView: UIProgressView!
    private var menuPill: UIButton!
    private var progressObservation: NSKeyValueObservation?

    private weak var popupController: UIViewController?
    private weak var popupWebView: WKWebView?

    private var latestDiagnosticsJSON: String?
    private var activeDownloadURL: URL?

    override var prefersStatusBarHidden: Bool { true }
    override var prefersHomeIndicatorAutoHidden: Bool { true }
    override var preferredScreenEdgesDeferringSystemGestures: UIRectEdge { .all }
    override var supportedInterfaceOrientations: UIInterfaceOrientationMask { .landscape }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black

        setupWebView()
        setupProgressBar()
        setupFloatingMenuPill()

        if let url = URL(string: buildStartURL()) {
            webView.load(URLRequest(url: url))
        }
    }

    deinit {
        progressObservation?.invalidate()
        webView?.configuration.userContentController.removeScriptMessageHandler(forName: "sparkDiag")
    }

    private func viewportWidthPref() -> Int {
        if prefs.object(forKey: keyViewportWidth) == nil {
            return DesktopProfile.defaultViewportWidth
        }
        return prefs.integer(forKey: keyViewportWidth)
    }

    private func wasmModePref() -> String {
        return prefs.string(forKey: keyWasmMode) ?? "auto"
    }

    private func buildStartURL() -> String {
        switch wasmModePref() {
        case "32": return "\(DesktopProfile.sparkEditorURL)?wasm=32"
        case "64": return "\(DesktopProfile.sparkEditorURL)?wasm=64"
        default: return DesktopProfile.sparkEditorURL
        }
    }

    private func makeWebViewConfiguration() -> WKWebViewConfiguration {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.preferences.javaScriptCanOpenWindowsAutomatically = true
        config.defaultWebpagePreferences.preferredContentMode = .desktop
        config.defaultWebpagePreferences.allowsContentJavaScript = true

        let ucc = WKUserContentController()
        let patchScript = WKUserScript(
            source: DesktopProfile.buildDocumentStartJS(viewportWidthPx: viewportWidthPref()),
            injectionTime: .atDocumentStart,
            forMainFrameOnly: false
        )
        ucc.addUserScript(patchScript)
        ucc.add(WeakScriptMessageHandler(self), name: "sparkDiag")
        config.userContentController = ucc
        return config
    }

    private func setupWebView() {
        let config = makeWebViewConfiguration()
        let wv = WKWebView(frame: view.bounds, configuration: config)
        wv.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        wv.backgroundColor = .black
        wv.isOpaque = false
        wv.scrollView.backgroundColor = .black
        wv.scrollView.contentInsetAdjustmentBehavior = .never
        wv.scrollView.bounces = false
        wv.customUserAgent = DesktopProfile.desktopUserAgent
        wv.navigationDelegate = self
        wv.uiDelegate = self
        wv.allowsBackForwardNavigationGestures = false

        view.addSubview(wv)
        self.webView = wv

        progressObservation = wv.observe(\.estimatedProgress, options: [.new]) { [weak self] webView, _ in
            guard let self = self else { return }
            let p = Float(webView.estimatedProgress)
            self.progressView.setProgress(p, animated: true)
            self.progressView.isHidden = (p <= 0.0 || p >= 1.0)
        }
    }

    private func recreateWebView(loadURL: String) {
        progressObservation?.invalidate()
        webView.configuration.userContentController.removeScriptMessageHandler(forName: "sparkDiag")
        webView.removeFromSuperview()
        setupWebView()
        view.bringSubviewToFront(progressView)
        view.bringSubviewToFront(menuPill)
        if let url = URL(string: loadURL) {
            webView.load(URLRequest(url: url))
        }
    }

    private func setupProgressBar() {
        let bar = UIProgressView(progressViewStyle: .bar)
        bar.translatesAutoresizingMaskIntoConstraints = false
        bar.progressTintColor = UIColor(red: 0.13, green: 0.59, blue: 0.95, alpha: 1.0)
        bar.trackTintColor = .clear
        bar.isHidden = true
        view.addSubview(bar)
        NSLayoutConstraint.activate([
            bar.topAnchor.constraint(equalTo: view.topAnchor),
            bar.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            bar.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            bar.heightAnchor.constraint(equalToConstant: 3)
        ])
        self.progressView = bar
    }

    private func setupFloatingMenuPill() {
        let btn = UIButton(type: .system)
        btn.setTitle("⚙", for: .normal)
        btn.setTitleColor(.white, for: .normal)
        btn.titleLabel?.font = UIFont.systemFont(ofSize: 15, weight: .medium)
        btn.backgroundColor = UIColor(red: 22/255, green: 26/255, blue: 34/255, alpha: 0.65)
        btn.layer.cornerRadius = 13
        btn.layer.borderWidth = 1
        btn.layer.borderColor = UIColor.white.withAlphaComponent(0.4).cgColor
        btn.alpha = 0.45
        btn.frame = CGRect(x: (view.bounds.width - 40) / 2, y: 10, width: 40, height: 26)
        btn.addTarget(self, action: #selector(onMenuPillTapped), for: .touchUpInside)

        let pan = UIPanGestureRecognizer(target: self, action: #selector(onMenuPillDragged(_:)))
        btn.addGestureRecognizer(pan)

        view.addSubview(btn)
        self.menuPill = btn
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        // Keep draggable pill inside bounds after orientation/layout changes
        let maxX = max(0, view.bounds.width - menuPill.frame.width)
        let maxY = max(0, view.bounds.height - menuPill.frame.height)
        menuPill.frame.origin.x = min(max(0, menuPill.frame.origin.x), maxX)
        menuPill.frame.origin.y = min(max(0, menuPill.frame.origin.y), maxY)
    }

    @objc private func onMenuPillDragged(_ gesture: UIPanGestureRecognizer) {
        let translation = gesture.translation(in: view)
        if gesture.state == .began {
            menuPill.alpha = 0.9
        } else if gesture.state == .changed {
            let maxX = max(0, view.bounds.width - menuPill.frame.width)
            let maxY = max(0, view.bounds.height - menuPill.frame.height)
            let nx = min(max(0, menuPill.frame.origin.x + translation.x), maxX)
            let ny = min(max(0, menuPill.frame.origin.y + translation.y), maxY)
            menuPill.frame.origin = CGPoint(x: nx, y: ny)
            gesture.setTranslation(.zero, in: view)
        } else {
            menuPill.alpha = 0.45
        }
    }

    @objc private func onMenuPillTapped() {
        webView.evaluateJavaScript(DesktopProfile.diagnosticsJS, completionHandler: nil)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.15) { [weak self] in
            self?.presentControlMenu()
        }
    }

    private func presentControlMenu() {
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.2"
        let vpLabel: String = {
            switch viewportWidthPref() {
            case 1280: return "1280px (Groß)"
            case 1440: return "1440px (Kompakt)"
            case 1680: return "1680px (Viel Platz)"
            default: return "Nativ (Standard)"
            }
        }()
        let wasmLabel: String = {
            switch wasmModePref() {
            case "32": return "WASM32 (RAM-sparend)"
            case "64": return "WASM64"
            default: return "Auto"
            }
        }()
        let status = formatDiagnostics(latestDiagnosticsJSON, includeErrors: true)

        let sheet = UIAlertController(
            title: "Unity Spark – v\(version) (iOS/iPadOS)",
            message: status,
            preferredStyle: .actionSheet
        )
        sheet.addAction(UIAlertAction(title: "Unity-Fehlerlog anzeigen & kopieren", style: .default) { [weak self] _ in
            self?.presentConsoleLog()
        })
        sheet.addAction(UIAlertAction(title: "Engine-Modus: \(wasmLabel)", style: .default) { [weak self] _ in
            self?.presentWasmPicker()
        })
        sheet.addAction(UIAlertAction(title: "Desktop-Skalierung: \(vpLabel)", style: .default) { [weak self] _ in
            self?.presentViewportPicker()
        })
        sheet.addAction(UIAlertAction(title: "Neu laden", style: .default) { [weak self] _ in
            self?.webView.reload()
        })
        sheet.addAction(UIAlertAction(title: "Editor-Startseite öffnen", style: .default) { [weak self] _ in
            guard let self = self, let url = URL(string: self.buildStartURL()) else { return }
            self.webView.load(URLRequest(url: url))
        })
        sheet.addAction(UIAlertAction(title: "HTTP-Cache leeren (Login bleibt)", style: .default) { [weak self] _ in
            let types: Set<String> = [WKWebsiteDataTypeDiskCache, WKWebsiteDataTypeMemoryCache]
            WKWebsiteDataStore.default().removeData(ofTypes: types, modifiedSince: .distantPast) {
                self?.webView.reload()
            }
        })
        sheet.addAction(UIAlertAction(title: "Alle App-Daten & Login zurücksetzen", style: .destructive) { [weak self] _ in
            self?.confirmFullReset()
        })
        sheet.addAction(UIAlertAction(title: "Schließen", style: .cancel, handler: nil))

        if let popover = sheet.popoverPresentationController {
            popover.sourceView = menuPill
            popover.sourceRect = menuPill.bounds
        }
        present(sheet, animated: true)
    }

    private func presentWasmPicker() {
        let sheet = UIAlertController(title: "Engine-Modus wählen", message: nil, preferredStyle: .actionSheet)
        let options: [(String, String)] = [
            ("Auto (Standard)", "auto"),
            ("WASM32 (RAM-sparend)", "32"),
            ("WASM64 (64-Bit)", "64")
        ]
        for (label, value) in options {
            let prefix = (wasmModePref() == value) ? "✓ " : ""
            sheet.addAction(UIAlertAction(title: prefix + label, style: .default) { [weak self] _ in
                guard let self = self else { return }
                self.prefs.set(value, forKey: self.keyWasmMode)
                let target = "\(DesktopProfile.sparkEditorURL)?wasm=\(value)"
                if let url = URL(string: target) {
                    self.webView.load(URLRequest(url: url))
                }
            })
        }
        sheet.addAction(UIAlertAction(title: "Abbrechen", style: .cancel, handler: nil))
        if let popover = sheet.popoverPresentationController {
            popover.sourceView = menuPill
            popover.sourceRect = menuPill.bounds
        }
        present(sheet, animated: true)
    }

    private func presentViewportPicker() {
        let sheet = UIAlertController(title: "Desktop-Skalierung wählen", message: nil, preferredStyle: .actionSheet)
        let options: [(String, Int)] = [
            ("Nativ (Standard – 1:1 Unity)", 0),
            ("1280px (Größere UI)", 1280),
            ("1440px (Kompakt)", 1440),
            ("1680px (Viel Platz)", 1680)
        ]
        for (label, value) in options {
            let prefix = (viewportWidthPref() == value) ? "✓ " : ""
            sheet.addAction(UIAlertAction(title: prefix + label, style: .default) { [weak self] _ in
                guard let self = self else { return }
                self.prefs.set(value, forKey: self.keyViewportWidth)
                let currentURL = self.webView.url?.absoluteString ?? self.buildStartURL()
                self.recreateWebView(loadURL: currentURL)
            })
        }
        sheet.addAction(UIAlertAction(title: "Abbrechen", style: .cancel, handler: nil))
        if let popover = sheet.popoverPresentationController {
            popover.sourceView = menuPill
            popover.sourceRect = menuPill.bounds
        }
        present(sheet, animated: true)
    }

    private func presentConsoleLog() {
        let report = buildFullLogReport()
        let alert = UIAlertController(title: "Unity-Fehlerlog", message: report, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "Kopieren", style: .default) { _ in
            UIPasteboard.general.string = report
        })
        alert.addAction(UIAlertAction(title: "Leeren", style: .destructive) { [weak self] _ in
            self?.webView.evaluateJavaScript("if(window.__sparkErrorLog) window.__sparkErrorLog.length=0;", completionHandler: nil)
        })
        alert.addAction(UIAlertAction(title: "Schließen", style: .cancel, handler: nil))
        present(alert, animated: true)
    }

    private func confirmFullReset() {
        let alert = UIAlertController(
            title: "Alle Daten zurücksetzen?",
            message: "Löscht Cookies, Login, IndexedDB und Cache (~335 MB Engine wird neu geladen).",
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: "Zurücksetzen", style: .destructive) { [weak self] _ in
            guard let self = self else { return }
            let allTypes = WKWebsiteDataStore.allWebsiteDataTypes()
            WKWebsiteDataStore.default().removeData(ofTypes: allTypes, modifiedSince: .distantPast) {
                self.recreateWebView(loadURL: self.buildStartURL())
            }
        })
        alert.addAction(UIAlertAction(title: "Abbrechen", style: .cancel, handler: nil))
        present(alert, animated: true)
    }

    private func parseDiagnostics(_ raw: String?) -> [String: Any]? {
        guard let raw = raw, let data = raw.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    private func formatDiagnostics(_ raw: String?, includeErrors: Bool) -> String {
        let osVersion = UIDevice.current.systemVersion
        guard let j = parseDiagnostics(raw) else {
            return "iOS/iPadOS \(osVersion) • Prüfe GPU-Status…"
        }
        let webgpuApi = (j["webgpuApi"] as? Bool) ?? false
        let webgpuAdapter = (j["webgpuAdapter"] as? String) ?? "unbekannt"
        let webgl2 = (j["webgl2"] as? Bool) ?? false
        let renderer = (j["renderer"] as? String) ?? "unbekannt"
        let viewport = (j["viewport"] as? String) ?? "-"
        let engine = (j["engineArch"] as? String) ?? "-"

        var lines: [String] = [
            "System: iOS/iPadOS \(osVersion)",
            "Viewport: \(viewport) | Engine: \(engine)",
            "WebGL2: \(webgl2 ? "OK" : "FEHLT") (\(renderer))",
            "WebGPU: \(webgpuApi ? webgpuAdapter : "nicht aktiv")"
        ]
        if !webgpuApi || !webgpuAdapter.hasPrefix("OK") {
            lines.append("⚠ Unity Spark braucht WebGPU (nativ ab iOS/iPadOS 26).")
        }
        if includeErrors, let errs = j["errors"] as? [String], !errs.isEmpty {
            lines.append("Letzte Hinweise:")
            for e in errs.suffix(3) {
                lines.append("• \(String(e.prefix(110)))")
            }
        }
        return lines.joined(separator: "\n")
    }

    private func buildFullLogReport() -> String {
        let header = formatDiagnostics(latestDiagnosticsJSON, includeErrors: false)
        let errs = (parseDiagnostics(latestDiagnosticsJSON)?["errors"] as? [String]) ?? []
        if errs.isEmpty {
            return "\(header)\n\n(Keine Fehler protokolliert)"
        }
        return "\(header)\n\n" + errs.map { "• \($0)" }.joined(separator: "\n")
    }

    // MARK: - WKScriptMessageHandler

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        if message.name == "sparkDiag", let json = message.body as? String {
            latestDiagnosticsJSON = json
        }
    }

    // MARK: - WKUIDelegate (OAuth / Login Popups)

    func webView(
        _ webView: WKWebView,
        createWebViewWith configuration: WKWebViewConfiguration,
        for navigationAction: WKNavigationAction,
        windowFeatures: WKWindowFeatures
    ) -> WKWebView? {
        configuration.defaultWebpagePreferences.preferredContentMode = .desktop
        let popup = WKWebView(frame: .zero, configuration: configuration)
        popup.customUserAgent = DesktopProfile.desktopUserAgent
        popup.navigationDelegate = self
        popup.uiDelegate = self
        popup.backgroundColor = .black

        let vc = UIViewController()
        vc.view.backgroundColor = .black
        vc.title = "Anmeldung"
        vc.navigationItem.rightBarButtonItem = UIBarButtonItem(
            barButtonSystemItem: .close,
            target: self,
            action: #selector(closePopup)
        )
        popup.translatesAutoresizingMaskIntoConstraints = false
        vc.view.addSubview(popup)
        NSLayoutConstraint.activate([
            popup.topAnchor.constraint(equalTo: vc.view.safeAreaLayoutGuide.topAnchor),
            popup.bottomAnchor.constraint(equalTo: vc.view.bottomAnchor),
            popup.leadingAnchor.constraint(equalTo: vc.view.leadingAnchor),
            popup.trailingAnchor.constraint(equalTo: vc.view.trailingAnchor)
        ])

        let nav = UINavigationController(rootViewController: vc)
        nav.modalPresentationStyle = .pageSheet
        present(nav, animated: true)

        self.popupController = nav
        self.popupWebView = popup
        return popup
    }

    func webViewDidClose(_ webView: WKWebView) {
        if webView === popupWebView {
            closePopup()
        }
    }

    @objc private func closePopup() {
        popupController?.dismiss(animated: true)
        popupController = nil
        popupWebView = nil
    }

    func webView(
        _ webView: WKWebView,
        runJavaScriptAlertPanelWithMessage message: String,
        initiatedByFrame frame: WKFrameInfo,
        completionHandler: @escaping () -> Void
    ) {
        let alert = UIAlertController(title: "Unity Spark", message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler() })
        present(alert, animated: true)
    }

    func webView(
        _ webView: WKWebView,
        runJavaScriptConfirmPanelWithMessage message: String,
        initiatedByFrame frame: WKFrameInfo,
        completionHandler: @escaping (Bool) -> Void
    ) {
        let alert = UIAlertController(title: "Unity Spark", message: message, preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: "OK", style: .default) { _ in completionHandler(true) })
        alert.addAction(UIAlertAction(title: "Abbrechen", style: .cancel) { _ in completionHandler(false) })
        present(alert, animated: true)
    }

    // MARK: - WKNavigationDelegate & Downloads

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationResponse: WKNavigationResponse,
        decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void
    ) {
        if !navigationResponse.canShowMIMEType {
            decisionHandler(.download)
        } else {
            decisionHandler(.allow)
        }
    }

    func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) {
        download.delegate = self
    }

    func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) {
        download.delegate = self
    }

    func download(
        _ download: WKDownload,
        decideDestinationUsing response: URLResponse,
        suggestedFilename: String,
        completionHandler: @escaping (URL?) -> Void
    ) {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
        let safeName = suggestedFilename.isEmpty ? "unity-spark-export.bin" : suggestedFilename
        let target = docs.appendingPathComponent(safeName)
        try? FileManager.default.removeItem(at: target)
        activeDownloadURL = target
        completionHandler(target)
    }

    func downloadDidFinish(_ download: WKDownload) {
        guard let url = activeDownloadURL else { return }
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            let share = UIActivityViewController(activityItems: [url], applicationActivities: nil)
            if let popover = share.popoverPresentationController {
                popover.sourceView = self.view
                popover.sourceRect = CGRect(x: self.view.bounds.midX, y: self.view.bounds.midY, width: 1, height: 1)
            }
            self.present(share, animated: true)
        }
    }
}
