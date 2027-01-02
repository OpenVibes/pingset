import SwiftUI
import UserNotifications

final class NotificationRouter: NSObject, UNUserNotificationCenterDelegate {
    static let shared = NotificationRouter()
    var onOpenChat: ((String) -> Void)?

    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        [.banner, .sound, .list]
    }

    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        if let id = response.notification.request.content.userInfo["chat_id"] as? String {
            await MainActor.run { onOpenChat?(id) }
        }
    }
}

@main
struct PingsetApp: App {
    @State private var store = Store()
    @State private var look = Look()
    @Environment(\.scenePhase) private var phase

    init() { UNUserNotificationCenter.current().delegate = NotificationRouter.shared }

    var body: some Scene {
        WindowGroup {
            Root()
                .environment(store)
                .environment(look)
                .environment(store.calls)
                .preferredColorScheme(.dark)
                .tint(C.accent)
                .onAppear { NotificationRouter.shared.onOpenChat = { id in store.tab = .chats; store.selectedChat = id } }
        }
        .onChange(of: phase) { _, p in
            switch p {
            case .active: store.foreground()
            case .background: store.isActive = false
            default: break
            }
        }
    }
}

struct Root: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(CallManager.self) private var calls

    var body: some View {
        ZStack(alignment: .top) {
            look.p.bg.ignoresSafeArea()
            switch store.phase {
            case .setup: ServerSetupView()
            case .login: AuthView()
            case .main: if store.shutOut { NothingView() } else { MainTabs() }
            }
            if let call = calls.incoming { IncomingCallBanner(call: call).transition(.move(edge: .top).combined(with: .opacity)) }
            if let t = store.toast {
                VStack { Spacer(); ToastView(text: t).padding(.bottom, 90) }.allowsHitTesting(false)
            }
        }
        .animation(.snappy, value: calls.incoming?.id)
        .animation(.snappy, value: store.toast)
        .fullScreenCover(isPresented: Binding(get: { calls.active != nil && !calls.minimized }, set: { if !$0 { calls.minimized = true } })) {
            InCallView().environment(store).environment(look).environment(calls)
        }
        .task {
            await testHooks()
            if store.phase == .main && store.me == nil { await store.start() }
        }
    }

    /// Debug builds only: sign in to a throwaway test server and open a screen, for layout checks.
    /// xcrun simctl launch <dev> com.openvibes.pingset -TEST_SERVER http://127.0.0.1:8851 -TEST_EMAIL maya@example.com -TEST_PASSWORD demo-pass-123 -TEST_OPEN chat:first
    private func testHooks() async {
        #if DEBUG
        let d = UserDefaults.standard
        guard let server = d.string(forKey: "TEST_SERVER"), let url = Fmt.normalizeServer(server) else { return }
        if let email = d.string(forKey: "TEST_EMAIL"), let pw = d.string(forKey: "TEST_PASSWORD") {
            store.signedOut()
            store.useServer(url)
            store.phase = .login
            do { try await store.signIn(email: email, password: pw) } catch { store.flash(error); return }
        } else {
            store.useServer(url); store.phase = .login
        }
        guard let open = d.string(forKey: "TEST_OPEN") else { return }
        if !store.loadedChats { await store.loadChats() }
        let first = store.chats.first?.id
        switch open {
        case "chats": store.tab = .chats
        case "calls": store.tab = .calls
        case "agents": store.tab = .agents
        case "agent:first", "agent-profile:first":
            await store.loadAgents()
            guard let a = store.agents.first else { store.tab = .agents; return }
            if open == "agent:first" { await store.openAgentChat(a.id) } else { store.tab = .agents; Nav.shared.agentProfile = a.id }
        case "contacts": store.tab = .contacts
        case "settings": store.tab = .settings
        case "storage", "stickers", "ai", "admin", "profile", "appearance", "privacy":
            store.tab = .settings; Nav.shared.settings = [SettingsRoute(rawValue: open)!]
        case "newgroup": store.tab = .chats; Nav.shared.newGroup = true
        case "chat:first": store.selectedChat = first
        case "info:first": store.selectedChat = first; Nav.shared.showInfo = true
        case "call:demo": calls.showDemo(incoming: false)
        case "incoming:demo": calls.showDemo(incoming: true)
        default:
            if open.hasPrefix("chat:") { store.selectedChat = String(open.dropFirst(5)) }
            // dial:<name> calls the direct chat with that person (voice), for call tests against another client.
            if open.hasPrefix("dial:"), let c = store.chats.first(where: { !$0.isGroup && store.title($0).lowercased().hasPrefix(open.dropFirst(5).lowercased()) }) {
                store.selectedChat = c.id
                await calls.start(chat: c, video: false)
            }
        }
        #endif
    }
}

/// Navigation that test hooks and notifications can drive.
@Observable @MainActor
final class Nav {
    static let shared = Nav()
    var settings: [SettingsRoute] = []
    var newGroup = false
    var showInfo = false
    /// The agent whose profile sheet is open.
    var agentProfile: String?
}

struct MainTabs: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(CallManager.self) private var calls
    @Bindable private var nav = Nav.shared

    var body: some View {
        @Bindable var store = store
        VStack(spacing: 0) {
            if calls.active != nil && calls.minimized { ReturnToCallBar() }
            TabView(selection: $store.tab) {
                Tab("Chats", systemImage: "bubble.left.and.bubble.right", value: AppTab.chats) { ChatsSplit() }
                    .badge(store.chats.filter { !$0.muted }.reduce(0) { $0 + $1.unreadCount })
                Tab("Calls", systemImage: "phone", value: AppTab.calls) { NavigationStack { CallsView() } }
                Tab("Agents", systemImage: "cpu", value: AppTab.agents) { NavigationStack { AgentsView() } }
                    .badge(store.agents.filter { store.status(of: $0.id)?.state == "needs_you" }.count)
                Tab("Contacts", systemImage: "person.2", value: AppTab.contacts) { NavigationStack { ContactsView() } }
                Tab("Settings", systemImage: "gearshape", value: AppTab.settings) { SettingsRoot() }
            }
            .tabViewStyle(.sidebarAdaptable)
        }
        .sheet(item: Binding(get: { nav.agentProfile.map(ProfileTarget.init) }, set: { nav.agentProfile = $0?.id })) { t in
            AgentProfileView(agentId: t.id).environment(store).environment(look)
        }
    }
}

struct ToastView: View {
    @Environment(Look.self) private var look
    let text: String
    var body: some View {
        Text(text)
            .font(.subheadline.weight(.medium))
            .foregroundStyle(C.text)
            .multilineTextAlignment(.center)
            .padding(.horizontal, 16).padding(.vertical, 10)
            .background(look.p.elevated, in: Capsule())
            .overlay(Capsule().stroke(look.p.borderStrong))
            .padding(.horizontal, 24)
            .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}

struct ReturnToCallBar: View {
    @Environment(CallManager.self) private var calls
    var body: some View {
        Button { calls.minimized = false } label: {
            HStack {
                Image(systemName: calls.cameraOn ? "video.fill" : "phone.fill")
                Text("Return to call · \(calls.title)").lineLimit(1)
                Spacer()
                if let t = calls.connectedAt {
                    Text(t, style: .timer).monospacedDigit()
                }
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(C.accentInk)
            .padding(.horizontal, 16).padding(.vertical, 9)
            .background(C.accent)
        }
        .buttonStyle(.plain)
    }
}
