import AuthenticationServices
import CryptoKit
import Foundation
import WebKit
#if canImport(UIKit)
import UIKit
#else
import AppKit
#endif

/// Single sign-on for Mac, iPhone and iPad. Accounts kit 1: the same file in every app, don't change it here.
///
/// `begin` opens the system's sign-in window at the app's own server, which sends the person to the sign-on service and back; whoever is
/// signed in there in their browser needs one click. The last page has a button that leads to `<bundle id>://sso?code=…&state=…`.
/// The server swaps the code for a session only together with the secret that never left this app.
@MainActor
final class Sso: NSObject, ASWebAuthenticationPresentationContextProviding {
    /// What the server needs at `POST /api/v1/auth/sso/finish`.
    struct Answer { let code: String, verifier: String }

    enum Trouble: LocalizedError {
        case cancelled, stale, address
        var errorDescription: String? {
            switch self {
            case .cancelled: return "You didn't finish signing in."
            case .stale: return "That sign-in is no longer valid. Try again."
            case .address: return "That server address can't be used to sign in."
            }
        }
    }

    static let shared = Sso()
    private var session: ASWebAuthenticationSession?
    private var connecting = false

    /// `app`: the scheme the server knows, the bundle id without endings such as `.debug`.
    func begin(server: URL, app: String, device: String) async throws -> Answer {
        let verifier = Self.random(), state = Self.random()
        let challenge = Self.encode(Data(SHA256.hash(data: Data(verifier.utf8))))
        guard var page = URLComponents(url: server.appendingPathComponent("api/v1/auth/sso/start"), resolvingAgainstBaseURL: false) else { throw Trouble.address }
        page.queryItems = [.init(name: "app", value: app), .init(name: "challenge", value: challenge), .init(name: "state", value: state), .init(name: "device", value: device)]
        guard let url = page.url, ["http", "https"].contains(url.scheme ?? "") else { throw Trouble.address }
        let back: URL = try await withCheckedThrowingContinuation { done in
            let s = ASWebAuthenticationSession(url: url, callbackURLScheme: app) { back, error in
                if let back { done.resume(returning: back) } else { done.resume(throwing: (error as? ASWebAuthenticationSessionError)?.code == .canceledLogin ? Trouble.cancelled : (error ?? Trouble.cancelled)) }
            }
            s.presentationContextProvider = self
            session?.cancel()
            session = s
            if !s.start() { s.cancel() }
        }
        session = nil
        let q = URLComponents(url: back, resolvingAgainstBaseURL: false)?.queryItems ?? []
        func said(_ name: String) -> String? { q.first { $0.name == name }?.value }
        guard back.host == "sso", said("state") == state, let code = said("code"), !code.isEmpty else { throw Trouble.stale }
        return Answer(code: code, verifier: verifier)
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        #if canImport(UIKit)
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        return scenes.flatMap(\.windows).first(where: \.isKeyWindow) ?? scenes.first.map(ASPresentationAnchor.init(windowScene:)) ?? ASPresentationAnchor()
        #else
        return NSApp.keyWindow ?? NSApp.windows.first(where: \.isVisible) ?? ASPresentationAnchor()
        #endif
    }

    private static func random() -> String { encode(Data((0 ..< 32).map { _ in UInt8.random(in: .min ... .max) })) }      // the system's own secure generator
    private static func encode(_ data: Data) -> String {
        data.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }

    // MARK: - Apps that show the web app in a window

    /// Ask this first in `decidePolicyFor navigationAction`. When the page's "Continue with single sign-on" was clicked, it does the sign-in in the
    /// system's window, fetches the session into this web view and opens `home`; the caller then answers `.cancel`.
    /// False for everything else; then ask `lets`.
    func takes(_ action: WKNavigationAction, in web: WKWebView, app: String, device: String, home: String = "/app/") -> Bool {
        guard let url = action.request.url, action.targetFrame?.isMainFrame != false, url.path == "/api/v1/auth/sso/start", url.host == web.url?.host, url.port == web.url?.port else { return false }
        let q = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        if q.contains(where: { $0.name == "connect" }) { connecting = true }
        if q.contains(where: { $0.name == "connect" || $0.name == "app" }) { return false }
        guard let server = URL(string: "/", relativeTo: url)?.absoluteURL else { return false }
        Task { @MainActor in
            do {
                let a = try await begin(server: server, app: app, device: device)
                let js = "const r = await fetch('/api/v1/auth/sso/finish', {method: 'POST', credentials: 'same-origin', headers: {'Content-Type': 'application/json'}, body: JSON.stringify({code, verifier, device})}); return r.ok ? '' : ((await r.json().catch(() => ({}))).detail || 'That sign-in didn\\'t work. Try again.')"
                let wrong = try await web.callAsyncJavaScript(js, arguments: ["code": a.code, "verifier": a.verifier, "device": device], contentWorld: .defaultClient) as? String ?? ""
                if wrong.isEmpty { web.load(URLRequest(url: server.appendingPathComponent(home))) } else { say(wrong, in: web) }
            } catch Trouble.cancelled {
            } catch { say(error.localizedDescription, in: web) }
        }
        return true
    }

    /// True while somebody connects single sign-on from the settings (`connect=1`): that goes to the sign-on service and back inside this web view,
    /// because only the web view is signed in here. Answer `.allow` then, also for an address of another server.
    func lets(_ action: WKNavigationAction, server: URL?) -> Bool {
        guard connecting, let url = action.request.url, ["http", "https"].contains(url.scheme ?? ""), action.targetFrame?.isMainFrame == true else { return false }
        if url.host == server?.host, url.port == server?.port, !url.path.hasPrefix("/api/v1/auth/sso/") { connecting = false }
        return true
    }

    private func say(_ text: String, in web: WKWebView) {
        web.callAsyncJavaScript("const p = document.querySelector('.acc-wrong'); if (p) p.textContent = text; else alert(text)", arguments: ["text": text], in: nil, in: .page, completionHandler: nil)
    }
}
