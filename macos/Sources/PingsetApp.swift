import AppKit
import SwiftUI
import WebKit

// MARK: - Theme

enum Theme {
    static let ground = NSColor(red: 0x0E / 255, green: 0x11 / 255, blue: 0x14 / 255, alpha: 1)
    static let panel = Color(red: 0x16 / 255, green: 0x1B / 255, blue: 0x20 / 255)
    static let ink = Color(red: 0xF2 / 255, green: 0xF5 / 255, blue: 0xF7 / 255)
    static let muted = Color(red: 0x8A / 255, green: 0x96 / 255, blue: 0xA3 / 255)
    static let teal = Color(red: 0x14 / 255, green: 0xB8 / 255, blue: 0xA6 / 255)
    static let tealDeep = Color(red: 0x0D / 255, green: 0x94 / 255, blue: 0x88 / 255)
}

// MARK: - App Model

/// Stores the user-configured Pingset server address and manages the shared WebHost.
@MainActor
final class AppModel: ObservableObject {
    static let shared = AppModel()
    private static let serverKey = "pingset.server"

    @Published var serverURL: String {
        didSet { UserDefaults.standard.set(serverURL, forKey: Self.serverKey) }
    }

    @Published var showServerSheet = false

    private(set) lazy var web = WebHost(model: self)

    private init() {
        let env = ProcessInfo.processInfo.environment
        serverURL = env["PINGSET_APP_SERVER"] ?? UserDefaults.standard.string(forKey: Self.serverKey) ?? ""
    }

    var server: URL? {
        let trimmed = serverURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let clean = trimmed.hasSuffix("/") ? String(trimmed.dropLast()) : trimmed
        return URL(string: clean)
    }

    /// Normalizes a user-entered address and verifies a Pingset server answers at `/api/v1/health`.
    static func checkServer(_ raw: String) async -> String? {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.isEmpty { return nil }
        if !value.contains("://") { value = "http://" + value }
        while value.hasSuffix("/") { value.removeLast() }

        if var components = URLComponents(string: value),
           components.port == nil,
           components.scheme == "http",
           URL(string: value + "/api/v1/health") != nil {
            if await ping(value) { return value }
            components.port = 8850
            if let withPort = components.string, await ping(withPort) {
                return withPort
            }
            return nil
        }

        return await ping(value) ? value : nil
    }

    private static func ping(_ base: String) async -> Bool {
        guard let url = URL(string: base + "/api/v1/health") else { return false }
        var request = URLRequest(url: url)
        request.timeoutInterval = 6
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return false
        }
        return json["app"] as? String == "pingset"
    }
}

// MARK: - WebHost

/// Single persistent WKWebView so active calls and sessions survive closing the window.
@MainActor
final class WebHost: NSObject, WKNavigationDelegate, WKUIDelegate, WKDownloadDelegate {
    let webView: WKWebView
    private unowned let model: AppModel
    private var loadedServer: URL?
    private var downloadDestinations: [ObjectIdentifier: URL] = [:]

    init(model: AppModel) {
        self.model = model
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.applicationNameForUserAgent = "PingsetMac/0.1 Safari/605.1.15"
        config.mediaTypesRequiringUserActionForPlayback = []
        config.preferences.isElementFullscreenEnabled = true
        config.preferences.javaScriptCanOpenWindowsAutomatically = false

        let mark = WKUserScript(
            source: "document.documentElement.classList.add('in-mac-app');",
            injectionTime: .atDocumentStart,
            forMainFrameOnly: true
        )
        config.userContentController.addUserScript(mark)

        webView = WKWebView(frame: .zero, configuration: config)
        super.init()
        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.allowsMagnification = false
        webView.underPageBackgroundColor = Theme.ground
        webView.setValue(false, forKey: "drawsBackground")
    }

    func loadIfNeeded() {
        guard let server = model.server else { return }
        if loadedServer == server { return }
        loadedServer = server
        webView.load(URLRequest(url: server.appendingPathComponent("/")))
    }

    func reload() {
        if webView.url == nil || webView.url?.scheme == "about" || webView.url?.host != model.server?.host {
            loadedServer = nil
            loadIfNeeded()
        } else {
            webView.reload()
        }
    }

    func resetAndLoad() {
        loadedServer = nil
        loadIfNeeded()
    }

    // MARK: Navigation

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationAction: WKNavigationAction,
        decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void
    ) {
        guard let url = navigationAction.request.url else {
            decisionHandler(.allow)
            return
        }

        if url.scheme == "pingset-app" {
            if url.host == "retry" {
                loadedServer = nil
                loadIfNeeded()
            } else if url.host == "server" {
                model.showServerSheet = true
            }
            decisionHandler(.cancel)
            return
        }

        if navigationAction.shouldPerformDownload {
            decisionHandler(.download)
            return
        }

        if Sso.shared.takes(navigationAction, in: webView, app: "com.openvibes.pingset", device: Host.current().localizedName ?? "Mac") { decisionHandler(.cancel); return }
        if Sso.shared.lets(navigationAction, server: model.server) { decisionHandler(.allow); return }
        let sameSite = url.host == model.server?.host && url.port == model.server?.port
        if url.scheme == "about" || url.scheme == "blob" || url.scheme == "data" || (sameSite && navigationAction.targetFrame != nil) {
            decisionHandler(.allow)
        } else {
            NSWorkspace.shared.open(url)
            decisionHandler(.cancel)
        }
    }

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationResponse: WKNavigationResponse,
        decisionHandler: @escaping @MainActor (WKNavigationResponsePolicy) -> Void
    ) {
        if let http = navigationResponse.response as? HTTPURLResponse,
           let disposition = http.value(forHTTPHeaderField: "Content-Disposition"),
           disposition.lowercased().contains("attachment") {
            decisionHandler(.download)
            return
        }
        if !navigationResponse.canShowMIMEType {
            decisionHandler(.download)
            return
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) {
        download.delegate = self
    }

    func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) {
        download.delegate = self
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        showOffline(error)
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        showOffline(error)
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        loadedServer = nil
        loadIfNeeded()
    }

    private func showOffline(_ error: Error) {
        let ns = error as NSError
        if ns.code == NSURLErrorCancelled || (ns.domain == "WebKitErrorDomain" && ns.code == 102) {
            return
        }
        let host = model.server?.absoluteString ?? "your server"
        NSLog("Pingset: unable to load %@: %@", host, ns.description)
        let html = """
        <!doctype html>
        <meta charset="utf-8">
        <style>
          body {
            margin: 0; height: 100vh; display: grid; place-items: center;
            background: #0e1114; color: #f2f5f7;
            font: 15px/1.55 -apple-system, BlinkMacSystemFont, "SF Pro Text", sans-serif;
          }
          .card { max-width: 30rem; padding: 2rem; }
          h1 { font-size: 1.9rem; font-weight: 800; letter-spacing: -.03em; margin: 0 0 .5rem; }
          p { color: #8a96a3; margin: 0 0 1.25rem; }
          a {
            display: inline-block; margin-right: .6rem; padding: .6rem 1.15rem;
            border-radius: 8px; text-decoration: none; font-weight: 600;
            background: #14b8a6; color: #041311;
          }
          a.secondary { background: transparent; color: #d6dde4; border: 1px solid #2b343e; }
        </style>
        <div class="card">
          <h1>Can’t reach Pingset</h1>
          <p>\(escape(host)) didn’t respond: \(escape(error.localizedDescription)). Check that the server is running and you’re on the same LAN or Tailscale network.</p>
          <a href="pingset-app://retry">Try again</a>
          <a class="secondary" href="pingset-app://server">Change server</a>
        </div>
        """
        webView.loadHTMLString(html, baseURL: nil)
        loadedServer = nil
    }

    private func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
    }

    // MARK: Media Capture Permissions (WebRTC Voice & Video Calls)

    func webView(
        _ webView: WKWebView,
        requestMediaCapturePermissionFor origin: WKSecurityOrigin,
        initiatedByFrame frame: WKFrameInfo,
        type: WKMediaCaptureType,
        decisionHandler: @escaping @MainActor (WKPermissionDecision) -> Void
    ) {
        if let serverHost = model.server?.host, origin.host == serverHost {
            decisionHandler(.grant)
        } else {
            decisionHandler(.prompt)
        }
    }

    // MARK: File Upload Panel

    func webView(
        _ webView: WKWebView,
        runOpenPanelWith parameters: WKOpenPanelParameters,
        initiatedByFrame frame: WKFrameInfo,
        completionHandler: @escaping @MainActor ([URL]?) -> Void
    ) {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = parameters.allowsDirectories
        panel.allowsMultipleSelection = parameters.allowsMultipleSelection
        panel.resolvesAliases = true

        if let window = webView.window {
            panel.beginSheetModal(for: window) { response in
                completionHandler(response == .OK ? panel.urls : nil)
            }
        } else {
            let response = panel.runModal()
            completionHandler(response == .OK ? panel.urls : nil)
        }
    }

    // MARK: Downloads (WKDownloadDelegate)

    func download(
        _ download: WKDownload,
        decideDestinationUsing response: URLResponse,
        suggestedFilename: String,
        completionHandler: @escaping @MainActor (URL?) -> Void
    ) {
        let panel = NSSavePanel()
        panel.nameFieldStringValue = suggestedFilename.isEmpty ? "download" : suggestedFilename
        panel.directoryURL = FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first
        panel.canCreateDirectories = true

        let finish: (NSApplication.ModalResponse) -> Void = { [weak self] result in
            guard result == .OK, let dest = panel.url else {
                completionHandler(nil)
                return
            }
            self?.downloadDestinations[ObjectIdentifier(download)] = dest
            completionHandler(dest)
        }

        if let window = webView.window {
            panel.beginSheetModal(for: window, completionHandler: finish)
        } else {
            finish(panel.runModal())
        }
    }

    func downloadDidFinish(_ download: WKDownload) {
        let key = ObjectIdentifier(download)
        if let dest = downloadDestinations.removeValue(forKey: key) {
            NSWorkspace.shared.activateFileViewerSelecting([dest])
        }
    }

    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
        downloadDestinations.removeValue(forKey: ObjectIdentifier(download))
        NSLog("Pingset download failed: %@", error.localizedDescription)
    }

    // MARK: JavaScript Panels & Popups

    func webView(
        _ webView: WKWebView,
        runJavaScriptAlertPanelWithMessage message: String,
        initiatedByFrame frame: WKFrameInfo,
        completionHandler: @escaping @MainActor () -> Void
    ) {
        let alert = NSAlert()
        alert.messageText = message
        alert.addButton(withTitle: "OK")
        runAlert(alert) { _ in completionHandler() }
    }

    func webView(
        _ webView: WKWebView,
        runJavaScriptConfirmPanelWithMessage message: String,
        initiatedByFrame frame: WKFrameInfo,
        completionHandler: @escaping @MainActor (Bool) -> Void
    ) {
        let alert = NSAlert()
        alert.messageText = message
        alert.addButton(withTitle: "OK")
        alert.addButton(withTitle: "Cancel")
        runAlert(alert) { completionHandler($0 == .alertFirstButtonReturn) }
    }

    func webView(
        _ webView: WKWebView,
        runJavaScriptTextInputPanelWithPrompt prompt: String,
        defaultText: String?,
        initiatedByFrame frame: WKFrameInfo,
        completionHandler: @escaping @MainActor (String?) -> Void
    ) {
        let alert = NSAlert()
        alert.messageText = prompt
        alert.addButton(withTitle: "OK")
        alert.addButton(withTitle: "Cancel")
        let input = NSTextField(frame: NSRect(x: 0, y: 0, width: 280, height: 24))
        input.stringValue = defaultText ?? ""
        alert.accessoryView = input
        runAlert(alert) { response in
            completionHandler(response == .alertFirstButtonReturn ? input.stringValue : nil)
        }
    }

    func webView(
        _ webView: WKWebView,
        createWebViewWith configuration: WKWebViewConfiguration,
        for navigationAction: WKNavigationAction,
        windowFeatures: WKWindowFeatures
    ) -> WKWebView? {
        if let url = navigationAction.request.url {
            NSWorkspace.shared.open(url)
        }
        return nil
    }

    private func runAlert(_ alert: NSAlert, _ done: @escaping (NSApplication.ModalResponse) -> Void) {
        if let window = webView.window {
            alert.beginSheetModal(for: window, completionHandler: done)
        } else {
            done(alert.runModal())
        }
    }
}

// MARK: - SwiftUI Bridge & App Delegate

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.appearance = NSAppearance(named: .darkAqua)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag {
            NSApp.windows.first?.makeKeyAndOrderFront(nil)
        }
        return true
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        false
    }
}

struct WebContainer: NSViewRepresentable {
    let host: WebHost

    func makeNSView(context: Context) -> WKWebView {
        host.loadIfNeeded()
        return host.webView
    }

    func updateNSView(_ nsView: WKWebView, context: Context) {
        host.loadIfNeeded()
    }
}

struct WindowStyler: NSViewRepresentable {
    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        DispatchQueue.main.async {
            guard let window = view.window else { return }
            window.titlebarAppearsTransparent = true
            window.titleVisibility = .hidden
            window.backgroundColor = Theme.ground
            window.appearance = NSAppearance(named: .darkAqua)
            window.collectionBehavior.insert(.fullScreenPrimary)
            window.setFrameAutosaveName("PingsetMain")
        }
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {}
}

// MARK: - App Entry Point

@main
struct PingsetApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) var delegate
    @StateObject private var model = AppModel.shared

    var body: some Scene {
        Window("Pingset", id: "main") {
            MainView()
                .environmentObject(model)
                .frame(minWidth: 900, minHeight: 600)
                .background(WindowStyler())
        }
        .defaultSize(width: 1280, height: 820)
        .commands {
            CommandGroup(replacing: .newItem) {}
            CommandMenu("Server") {
                Button("Change Server…") {
                    model.showServerSheet = true
                }
                .keyboardShortcut("k", modifiers: [.command, .shift])

                Divider()

                Button("Back") {
                    model.web.webView.goBack()
                }
                .keyboardShortcut("[", modifiers: .command)

                Button("Forward") {
                    model.web.webView.goForward()
                }
                .keyboardShortcut("]", modifiers: .command)

                Button("Reload") {
                    model.web.reload()
                }
                .keyboardShortcut("r", modifiers: .command)
            }
        }

        Settings {
            ServerSettingsView()
                .environmentObject(model)
                .frame(width: 480)
        }
    }
}

// MARK: - Views

struct MainView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        Group {
            if model.server == nil {
                SetupView()
            } else {
                WebContainer(host: model.web)
            }
        }
        .background(Color(nsColor: Theme.ground))
        .sheet(isPresented: $model.showServerSheet) {
            ChangeServerSheet()
                .environmentObject(model)
        }
    }
}

struct BrandMark: View {
    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .fill(LinearGradient(colors: [Theme.teal, Theme.tealDeep], startPoint: .topLeading, endPoint: .bottomTrailing))
            Image(systemName: "bubble.left.and.text.bubble.right.fill")
                .font(.system(size: 22, weight: .semibold))
                .foregroundStyle(Color(red: 0x04 / 255, green: 0x15 / 255, blue: 0x13 / 255))
        }
    }
}

struct SetupView: View {
    @EnvironmentObject var model: AppModel
    @State private var address = ""
    @State private var checking = false
    @State private var errorMessage: String?

    var body: some View {
        ZStack {
            Ellipse()
                .fill(Theme.tealDeep.opacity(0.32))
                .frame(width: 820, height: 340)
                .blur(radius: 120)
                .offset(y: 300)

            VStack(alignment: .leading, spacing: 18) {
                HStack(spacing: 12) {
                    BrandMark()
                        .frame(width: 48, height: 48)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Pingset")
                            .font(.system(size: 26, weight: .bold))
                            .kerning(-0.6)
                            .foregroundStyle(Theme.ink)
                        Text("Your private line, hosted at home.")
                            .font(.subheadline)
                            .foregroundStyle(Theme.muted)
                    }
                }

                Text("Connect to your server")
                    .font(.system(size: 34, weight: .heavy))
                    .kerning(-1.0)
                    .foregroundStyle(Theme.ink)

                Text("Enter the address of the machine running Pingset — for example http://100.64.0.1:8850 or http://my-server:8850.")
                    .foregroundStyle(Theme.muted)
                    .fixedSize(horizontal: false, vertical: true)

                TextField("http://my-server:8850", text: $address)
                    .textFieldStyle(.plain)
                    .font(.system(size: 15))
                    .padding(12)
                    .background(RoundedRectangle(cornerRadius: 8).fill(Theme.panel))
                    .overlay(RoundedRectangle(cornerRadius: 8).stroke(Color.white.opacity(0.14)))
                    .onSubmit(connect)

                if let errorMessage {
                    Text(errorMessage)
                        .font(.callout)
                        .foregroundStyle(Color(red: 1.0, green: 0.62, blue: 0.62))
                }

                HStack(spacing: 14) {
                    Button(action: connect) {
                        Text(checking ? "Checking…" : "Connect")
                            .fontWeight(.semibold)
                            .padding(.horizontal, 22)
                            .padding(.vertical, 10)
                            .background(RoundedRectangle(cornerRadius: 8).fill(Theme.teal))
                            .foregroundStyle(Color(red: 0x04 / 255, green: 0x15 / 255, blue: 0x13 / 255))
                    }
                    .buttonStyle(.plain)
                    .disabled(checking || address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .keyboardShortcut(.defaultAction)

                    Text("You’ll sign in on the next screen.")
                        .foregroundStyle(Theme.muted)
                        .font(.callout)
                }
            }
            .frame(maxWidth: 480, alignment: .leading)
            .padding(40)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipped()
    }

    private func connect() {
        checking = true
        errorMessage = nil
        let candidate = address
        Task {
            let resolved = await AppModel.checkServer(candidate)
            checking = false
            if let resolved {
                model.serverURL = resolved
                model.web.resetAndLoad()
            } else {
                errorMessage = "No Pingset server answered there. Check the address and make sure you’re on the same LAN or Tailscale network."
            }
        }
    }
}

struct ChangeServerSheet: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var address = ""
    @State private var checking = false
    @State private var note: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text("Change Pingset Server")
                .font(.title3.bold())
                .foregroundStyle(Theme.ink)

            Text("Point this Mac app at another self-hosted Pingset instance (default port 8850).")
                .font(.callout)
                .foregroundStyle(Theme.muted)

            TextField("http://my-server:8850", text: $address)
                .textFieldStyle(.roundedBorder)
                .onSubmit(save)

            if let note {
                Text(note)
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }

            HStack {
                Button("Cancel") { dismiss() }
                    .keyboardShortcut(.cancelAction)
                Spacer()
                Button(checking ? "Checking…" : "Connect", action: save)
                    .buttonStyle(.borderedProminent)
                    .tint(Theme.teal)
                    .disabled(checking || address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .keyboardShortcut(.defaultAction)
            }
        }
        .padding(24)
        .frame(width: 440)
        .onAppear { address = model.serverURL }
    }

    private func save() {
        checking = true
        note = "Checking server…"
        let candidate = address
        Task {
            let resolved = await AppModel.checkServer(candidate)
            checking = false
            if let resolved {
                model.serverURL = resolved
                model.web.resetAndLoad()
                dismiss()
            } else {
                note = "No Pingset server answered at that address."
            }
        }
    }
}

struct ServerSettingsView: View {
    @EnvironmentObject var model: AppModel
    @State private var address = ""
    @State private var note: String?

    var body: some View {
        Form {
            Section("Server") {
                HStack {
                    TextField("Address", text: $address, prompt: Text("http://my-server:8850"))
                        .onSubmit(save)
                    Button("Save", action: save)
                }
                if let note {
                    Text(note)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
                Text("Accounts, API keys, stickers, and storage settings live inside the Pingset web interface.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .onAppear { address = model.serverURL }
    }

    private func save() {
        let candidate = address
        note = "Checking…"
        Task {
            if let resolved = await AppModel.checkServer(candidate) {
                model.serverURL = resolved
                model.web.resetAndLoad()
                note = "Connected."
            } else {
                note = "No Pingset server answered at that address."
            }
        }
    }
}
