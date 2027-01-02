import Foundation
import SwiftUI
import UserNotifications

enum AppTab: Hashable { case chats, calls, agents, contacts, settings }
enum Phase { case setup, login, main }

struct TypingInfo: Hashable { var name: String; var until: Date }

/// The whole app state: session, chats, messages, presence, and the WebSocket event reducer.
@Observable @MainActor
final class Store {
    let api = Api()
    let socket = Socket()
    @ObservationIgnored lazy var calls = CallManager(store: self)

    var server: URL? = UserDefaults.standard.string(forKey: "server").flatMap(URL.init(string:))
    var me: User?
    var phase: Phase = .setup

    var chats: [Chat] = []
    var archived: [Chat] = []
    var messages: [String: [Message]] = [:]
    var hasMore: [String: Bool] = [:]
    var typing: [String: [String: TypingInfo]] = [:]
    var users: [User] = []
    var callLog: [Call] = []
    var packs: [StickerPack] = []
    /// Agents I own or may use (`GET /agents`), their live status, and open profiles.
    var agents: [User] = []
    var agentStatus: [String: AgentStatus] = [:]
    var profiles: [String: AgentProfile] = [:]
    /// Text to put in a chat's composer when it opens ("Change instructions").
    var pendingDraft: [String: String] = [:]
    var socketStatus: Socket.Status = .closed
    var loadedChats = false

    var tab: AppTab = .chats
    var selectedChat: String?
    /// The chat room that is on screen (for read receipts and notifications).
    var visibleChat: String?
    var isActive = true
    var toast: String?
    var notifyMessages = UserDefaults.standard.object(forKey: "notifyMessages") as? Bool ?? true {
        didSet { UserDefaults.standard.set(notifyMessages, forKey: "notifyMessages") }
    }
    var notifyCalls = UserDefaults.standard.object(forKey: "notifyCalls") as? Bool ?? true {
        didSet { UserDefaults.standard.set(notifyCalls, forKey: "notifyCalls") }
    }

    var myId: String { me?.id ?? "" }
    /// Signed in, but chats aren't switched on for this account (or it still waits for an admin).
    var shutOut: Bool { me.map { !$0.may("chat") } ?? false }
    /// Before the server has answered, nothing is hidden.
    func may(_ feature: String) -> Bool { me?.may(feature) ?? true }

    init() {
        api.base = server
        api.token = Keychain.get("token")
        api.onUnauthorized = { [weak self] in self?.signedOut() }
        socket.onEvent = { [weak self] in self?.apply($0) }
        socket.onStatus = { [weak self] s in
            guard let self else { return }
            let reconnected = s == .open && self.socketStatus != .open && self.loadedChats
            self.socketStatus = s
            if reconnected { Task { await self.refreshAfterReconnect() } }
            if s == .closed, self.phase == .main { Task { await self.lookAgain() } }      // the server hangs up when rights change
        }
        socket.onUnauthorized = { [weak self] in self?.signedOut() }
        phase = server == nil ? .setup : (api.token == nil ? .login : .main)
    }

    // MARK: Session

    func useServer(_ url: URL) {
        server = url
        api.base = url
        UserDefaults.standard.set(url.absoluteString, forKey: "server")
    }

    func start() async {
        guard api.token != nil, server != nil else { return }
        do {
            me = try await api.call("GET", "/auth/me", as: UserEnv.self).user
            phase = .main
            guard !shutOut else { return }
            connectSocket()
            async let a: Void = loadChats()
            async let b: Void = loadUsers()
            async let c: Void = loadPacks()
            async let d: Void = loadCalls()
            async let e: Void = loadAgents()
            _ = await (a, b, c, d, e)
            requestNotifications()
        } catch let e as ApiError where e.status == 401 {
            signedOut()
        } catch {
            // Offline or server down: stay signed in and retry on the socket.
            phase = .main
            connectSocket()
            flash(error)
        }
    }

    func signIn(email: String, password: String) async throws {
        let r: AuthResult = try await api.call("POST", "/auth/login", body: ["email": email, "password": password])
        await adopt(r)
    }

    func register(email: String, password: String, name: String, invite: String?) async throws {
        var body: [String: Any] = ["email": email, "password": password, "display_name": name]
        if let invite, !invite.isEmpty { body["invite_code"] = invite }
        let r: AuthResult = try await api.call("POST", "/auth/register", body: body)
        await adopt(r)
    }

    /// Single sign-on in the system's sign-in window.
    func single() async throws {
        guard let server else { throw Sso.Trouble.address }
        let device = "Pingset on \(UIDevice.current.model)"
        let a = try await Sso.shared.begin(server: server, app: "com.openvibes.pingset", device: device)
        let r: AuthResult = try await api.call("POST", "/auth/sso/finish", body: ["code": a.code, "verifier": a.verifier, "device": device])
        await adopt(r)
    }

    /// Asks again what this account may do. Quiet when nobody answers.
    func lookAgain() async {
        guard api.token != nil, let u = try? await api.call("GET", "/auth/me", as: UserEnv.self).user, api.token != nil else { return }
        let was = shutOut
        me = u
        if shutOut {
            guard !was else { return }
            calls.hangUp(notify: false)
            socket.disconnect()
            chats = []; archived = []; messages = [:]; loadedChats = false; selectedChat = nil
        } else if was { await start() }
    }

    private func adopt(_ r: AuthResult) async {
        api.token = r.token
        Keychain.set("token", r.token)
        me = r.user
        phase = .main
        await start()
    }

    func signOut(everywhere: Bool = false) async {
        _ = try? await api.ok("POST", everywhere ? "/auth/logout-all" : "/auth/logout")
        signedOut()
    }

    func signedOut() {
        calls.hangUp(notify: false)
        socket.disconnect()
        api.token = nil
        Keychain.set("token", nil)
        me = nil
        chats = []; archived = []; messages = [:]; hasMore = [:]; users = []; callLog = []; typing = [:]
        agents = []; agentStatus = [:]; profiles = [:]; pendingDraft = [:]
        selectedChat = nil; loadedChats = false; tab = .chats
        phase = server == nil ? .setup : .login
    }

    func changeServer() {
        signedOut()
        phase = .setup
    }

    private func connectSocket() {
        guard let server, let token = api.token, let url = Fmt.socketURL(base: server, token: token) else { return }
        socket.connect(url)
    }

    func foreground() {
        isActive = true
        guard api.token != nil else { return }
        Task { await lookAgain() }
        guard !shutOut else { return }
        socket.kick()
        Task { await loadChats() }
        if let visibleChat { markRead(visibleChat) }
    }

    private func refreshAfterReconnect() async {
        await loadChats()
        await loadAgents()
        if let id = visibleChat { await loadMessages(id) }
    }

    // MARK: Loading

    func loadChats() async {
        do {
            async let a = api.call("GET", "/chats", as: ChatsEnv.self)
            async let b = api.call("GET", "/chats", query: ["archived": "true"], as: ChatsEnv.self)
            chats = sortChats(try await a.chats)
            archived = sortChats(try await b.chats)
            loadedChats = true
        } catch { flash(error) }
    }

    func loadUsers() async {
        if let u = try? await api.call("GET", "/users", as: UsersEnv.self) { users = u.users }
    }

    func loadAgents() async {
        if let a = try? await api.call("GET", "/agents", as: AgentsEnv.self) { agents = a.agents.filter { !($0.agent?.disabled ?? false) } }
    }

    func loadPacks() async {
        if let p = try? await api.call("GET", "/stickers/packs", as: PacksEnv.self) { packs = p.packs }
    }

    func loadCalls() async {
        if let c = try? await api.call("GET", "/calls", as: CallsEnv.self) { callLog = c.calls }
    }

    func loadMessages(_ chatId: String) async {
        do {
            let r: MessagesEnv = try await api.call("GET", "/chats/\(chatId)/messages", query: ["limit": "50"])
            let pending = (messages[chatId] ?? []).filter { $0.pending || $0.failed }
            messages[chatId] = r.messages + pending
            hasMore[chatId] = r.hasMore ?? false
        } catch { flash(error) }
    }

    func loadOlder(_ chatId: String) async {
        guard hasMore[chatId] == true, let first = messages[chatId]?.first(where: { !$0.pending }) else { return }
        hasMore[chatId] = false
        do {
            let r: MessagesEnv = try await api.call("GET", "/chats/\(chatId)/messages", query: ["limit": "50", "before_id": first.id])
            let known = Set((messages[chatId] ?? []).map(\.id))
            messages[chatId] = r.messages.filter { !known.contains($0.id) } + (messages[chatId] ?? [])
            hasMore[chatId] = r.hasMore ?? false
        } catch { hasMore[chatId] = true; flash(error) }
    }

    func chat(_ id: String?) -> Chat? {
        guard let id else { return nil }
        return chats.first { $0.id == id } ?? archived.first { $0.id == id }
    }

    func user(_ id: String) -> User? { users.first { $0.id == id } }

    func title(_ c: Chat) -> String {
        if c.isGroup || !c.name.isEmpty && c.other(myId) == nil { return c.name }
        return c.other(myId)?.displayName ?? c.name
    }

    func online(_ c: Chat) -> Bool {
        guard let o = c.other(myId), !isAgent(o.userId, member: o) else { return false }
        return user(o.userId)?.online ?? o.online
    }

    func subtitle(_ c: Chat) -> String {
        let t = typingNames(c.id)
        if !t.isEmpty { return c.isGroup ? "\(t.joined(separator: ", ")) typing…" : "typing…" }
        if c.isGroup {
            let needs = c.members.filter { isAgent($0.userId, member: $0) }.compactMap { m -> String? in
                guard let s = agentStatus[m.userId], s.chatId == c.id, s.state == "needs_you" else { return nil }
                return "\(m.displayName): \(AgentStatus.text(s))"
            }
            if !needs.isEmpty { return needs.joined(separator: " · ") }
            return c.members.map { $0.userId == myId ? "You" : $0.displayName.split(separator: " ").first.map(String.init) ?? "" }.joined(separator: ", ")
        }
        guard let o = c.other(myId) else { return "" }
        if isAgent(o.userId, member: o) { return working(in: c).isEmpty ? AgentStatus.text(status(of: o.userId)) : "Working" }
        let u = user(o.userId)
        if u?.online ?? o.online { return "online" }
        return Fmt.lastSeen(u?.lastSeen ?? o.lastSeen)
    }

    // MARK: Agents

    func isAgent(_ userId: String, member: Member? = nil) -> Bool {
        if member?.isAgent == true { return true }
        return agents.contains { $0.id == userId } || user(userId)?.isAgent == true
    }

    func agentUser(_ id: String) -> User? { agents.first { $0.id == id } ?? user(id) }

    func status(of agentId: String) -> AgentStatus? {
        agentStatus[agentId] ?? agentUser(agentId)?.agent
    }

    /// The agent in a direct chat, if the other member is one.
    func peerAgent(_ c: Chat) -> Member? {
        guard let o = c.other(myId), isAgent(o.userId, member: o) else { return nil }
        return o
    }

    /// Agents working in this chat right now (a direct chat's agent counts without a chat_id too).
    func working(in c: Chat) -> [(member: Member, status: AgentStatus)] {
        let peer = peerAgent(c)?.userId
        return c.members.filter { isAgent($0.userId, member: $0) }.compactMap { m in
            guard let s = status(of: m.userId), s.state == "working", s.chatId == c.id || (s.chatId == nil && peer == m.userId) else { return nil }
            return (m, s)
        }
    }

    func directChat(with userId: String) -> Chat? {
        (chats + archived).first { !$0.isGroup && $0.members.contains { $0.userId == userId } && userId != myId }
    }

    /// Opens (or makes) my direct chat with the agent, optionally with text in the composer.
    func openAgentChat(_ agentId: String, draft: String? = nil) async {
        if let c = directChat(with: agentId) {
            if let draft { pendingDraft[c.id] = draft }
            tab = .chats
            selectedChat = c.id
            return
        }
        do {
            let r: ChatEnv = try await api.call("POST", "/chats/direct", body: ["user_id": agentId])
            upsertChat(r.chat)
            if let draft { pendingDraft[r.chat.id] = draft }
            tab = .chats
            selectedChat = r.chat.id
        } catch { flash(error) }
    }

    func loadProfile(_ agentId: String) async throws {
        let env = try await api.json("GET", "/agents/\(agentId)/profile")
        var p = AgentProfile.parse(env)
        if let live = agentStatus[agentId] { p.status = live }
        profiles[agentId] = p
    }

    /// stop | undo | new_conversation, sent with my direct chat with the agent when there is one.
    @discardableResult
    func agentAction(_ agentId: String, _ action: String, value: String? = nil, chatId: String? = nil, done: String) async -> Bool {
        var body: [String: Any] = ["action": action]
        if let value { body["value"] = value }
        if let id = chatId ?? directChat(with: agentId)?.id { body["chat_id"] = id }
        do {
            try await api.ok("POST", "/agents/\(agentId)/action", body: body)
            show(done)
            return true
        } catch { flash(error); return false }
    }

    /// Asks the agent, in my direct chat with it, to forget one fact.
    func forget(_ agentId: String, _ fact: String) async -> Bool {
        var chat = directChat(with: agentId)
        if chat == nil {
            chat = try? await api.call("POST", "/chats/direct", body: ["user_id": agentId], as: ChatEnv.self).chat
            if let chat { upsertChat(chat) }
        }
        guard let chat else { show("Couldn't open the chat with this agent"); return false }
        sendText(chat.id, "Forget this: \(fact)", reply: nil)
        show("Asked the agent to forget it")
        return true
    }

    func press(_ m: Message, _ buttonId: String) async {
        do {
            let r: MessageEnv = try await api.call("POST", "/messages/\(m.id)/press", body: ["button_id": buttonId])
            mutateMessage(m.chatId, m.id) { $0 = r.message }
        } catch let e as ApiError where e.status == 409 {
            show("This card was already answered")
        } catch { flash(error) }
    }

    func typingNames(_ chatId: String) -> [String] {
        (typing[chatId] ?? [:]).values.filter { $0.until > .now }.map { $0.name.split(separator: " ").first.map(String.init) ?? $0.name }.sorted()
    }

    private func sortChats(_ list: [Chat]) -> [Chat] {
        list.sorted { a, b in
            if a.pinned != b.pinned { return a.pinned }
            return (a.lastMessage?.createdAt ?? a.updatedAt ?? "") > (b.lastMessage?.createdAt ?? b.updatedAt ?? "")
        }
    }

    private func upsertChat(_ c: Chat) {
        chats.removeAll { $0.id == c.id }
        archived.removeAll { $0.id == c.id }
        guard c.members.isEmpty || c.members.contains(where: { $0.userId == myId }) else {
            if selectedChat == c.id { selectedChat = nil }
            return
        }
        if c.archived { archived = sortChats(archived + [c]) } else { chats = sortChats(chats + [c]) }
    }

    private func mutateChat(_ id: String, _ f: (inout Chat) -> Void) {
        if let i = chats.firstIndex(where: { $0.id == id }) { f(&chats[i]); chats = sortChats(chats) }
        if let i = archived.firstIndex(where: { $0.id == id }) { f(&archived[i]) }
    }

    private func mutateMessage(_ chatId: String, _ id: String, _ f: (inout Message) -> Void) {
        if var list = messages[chatId], let i = list.firstIndex(where: { $0.id == id }) {
            f(&list[i]); messages[chatId] = list
        }
        mutateChat(chatId) { c in if c.lastMessage?.id == id, var m = c.lastMessage { f(&m); c.lastMessage = m } }
    }

    // MARK: Sending

    static func local(chatId: String, me: User?, kind: String, body: String, reply: Message?, sticker: Sticker? = nil) -> Message {
        var o: [String: Any] = ["id": "tmp_\(UUID().uuidString)", "chat_id": chatId, "sender_id": me?.id ?? "", "sender_name": me?.displayName ?? "",
                                "kind": kind, "body": body, "status": "sent", "pending": true,
                                "created_at": ISO8601DateFormatter().string(from: .now)]
        if let reply { o["reply_to"] = ["id": reply.id, "sender_name": reply.senderName, "kind": reply.kind, "body": reply.body] }
        if let sticker { o["sticker"] = ["id": sticker.id, "pack_id": sticker.packId, "label": sticker.label, "emoji": sticker.emoji, "url": sticker.url] }
        let d = try! JSONSerialization.data(withJSONObject: o)
        return try! JSONDecoder.pingset.decode(Message.self, from: d)
    }

    func sendText(_ chatId: String, _ text: String, reply: Message?) {
        let body = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !body.isEmpty else { return }
        let tmp = Self.local(chatId: chatId, me: me, kind: "text", body: body, reply: reply)
        var payload: [String: Any] = ["kind": "text", "body": body]
        if let reply { payload["reply_to_id"] = reply.id }
        post(chatId, tmp, payload)
    }

    func sendSticker(_ chatId: String, _ s: Sticker, reply: Message?) {
        let tmp = Self.local(chatId: chatId, me: me, kind: "sticker", body: "", reply: reply, sticker: s)
        var payload: [String: Any] = ["kind": "sticker", "sticker_id": s.id]
        if let reply { payload["reply_to_id"] = reply.id }
        post(chatId, tmp, payload)
    }

    static func kind(forCategory c: String) -> String { ["image", "video", "audio", "pdf"].contains(c) ? c : "file" }

    static func category(mime: String, filename: String) -> String {
        if mime.hasPrefix("image/") { return "image" }
        if mime.hasPrefix("video/") { return "video" }
        if mime.hasPrefix("audio/") { return "audio" }
        if mime == "application/pdf" || filename.lowercased().hasSuffix(".pdf") { return "pdf" }
        return "file"
    }

    func sendFile(_ chatId: String, data: Data, filename: String, mime: String, caption: String = "", reply: Message?, category: String? = nil) {
        let cat = category ?? Self.category(mime: mime, filename: filename)
        let kind = Self.kind(forCategory: cat)
        let tmp = Self.local(chatId: chatId, me: me, kind: kind, body: caption.isEmpty ? filename : caption, reply: reply)
        appendLocal(chatId, tmp)
        Task {
            do {
                let up: MediaEnv = try await api.upload("/media", data: data, filename: filename, mime: mime, fields: ["chat_id": chatId, "category": cat])
                var payload: [String: Any] = ["kind": kind, "media_id": up.media.id]
                if !caption.isEmpty { payload["body"] = caption }
                if let reply { payload["reply_to_id"] = reply.id }
                await finishPost(chatId, tmp.id, payload)
            } catch {
                mutateMessage(chatId, tmp.id) { $0.pending = false; $0.failed = true }
                flash(error)
            }
        }
    }

    private func appendLocal(_ chatId: String, _ m: Message) {
        messages[chatId, default: []].append(m)
        mutateChat(chatId) { $0.lastMessage = m }
    }

    private func post(_ chatId: String, _ tmp: Message, _ payload: [String: Any]) {
        appendLocal(chatId, tmp)
        Task { await finishPost(chatId, tmp.id, payload) }
    }

    private func finishPost(_ chatId: String, _ tmpId: String, _ payload: [String: Any]) async {
        do {
            let r: MessageEnv = try await api.call("POST", "/chats/\(chatId)/messages", body: payload)
            var list = messages[chatId] ?? []
            if list.contains(where: { $0.id == r.message.id }) {
                list.removeAll { $0.id == tmpId }   // the socket was faster
            } else if let i = list.firstIndex(where: { $0.id == tmpId }) {
                list[i] = r.message
            } else {
                list.append(r.message)
            }
            messages[chatId] = list
            mutateChat(chatId) { $0.lastMessage = r.message }
        } catch {
            mutateMessage(chatId, tmpId) { $0.pending = false; $0.failed = true }
            flash(error)
        }
    }

    /// Re-sends a failed text or sticker message.
    func retry(_ m: Message) {
        messages[m.chatId]?.removeAll { $0.id == m.id }
        if m.kind == "sticker", let s = m.sticker { sendSticker(m.chatId, s, reply: nil) } else if m.kind == "text" { sendText(m.chatId, m.body, reply: nil) }
    }

    func discard(_ m: Message) { messages[m.chatId]?.removeAll { $0.id == m.id } }

    func forward(_ m: Message, to chatIds: [String]) async {
        for id in chatIds {
            do {
                let r: MessageEnv = try await api.call("POST", "/chats/\(id)/messages", body: ["forwarded_from_id": m.id])
                if messages[id] != nil, !(messages[id]!.contains { $0.id == r.message.id }) { messages[id]!.append(r.message) }
                mutateChat(id) { $0.lastMessage = r.message }
            } catch { flash(error) }
        }
        show("Forwarded")
    }

    func edit(_ m: Message, _ body: String) async {
        do {
            let r: MessageEnv = try await api.call("PATCH", "/messages/\(m.id)", body: ["body": body])
            mutateMessage(m.chatId, m.id) { $0 = r.message }
        } catch { flash(error) }
    }

    func delete(_ m: Message, everyone: Bool) async {
        do {
            try await api.ok("DELETE", "/messages/\(m.id)", query: ["scope": everyone ? "everyone" : "me"])
            removeOrBlank(m.chatId, m.id, everyone: everyone)
        } catch { flash(error) }
    }

    private func removeOrBlank(_ chatId: String, _ id: String, everyone: Bool) {
        if everyone {
            mutateMessage(chatId, id) { $0.deletedForAll = true; $0.body = ""; $0.media = nil; $0.sticker = nil; $0.reactions = [] }
        } else {
            messages[chatId]?.removeAll { $0.id == id }
            mutateChat(chatId) { c in if c.lastMessage?.id == id { c.lastMessage = self.messages[chatId]?.last } }
        }
    }

    func react(_ m: Message, _ emoji: String) async {
        do {
            let r: ReactionsEnv = try await api.call("POST", "/messages/\(m.id)/reactions", body: ["emoji": emoji])
            mutateMessage(m.chatId, m.id) { $0.reactions = r.reactions }
        } catch { flash(error) }
    }

    func pin(_ m: Message, _ on: Bool) async {
        do { try await api.ok("POST", "/messages/\(m.id)/pin", body: ["pinned": on]); mutateMessage(m.chatId, m.id) { $0.pinned = on } } catch { flash(error) }
    }

    func star(_ m: Message, _ on: Bool) async {
        do { try await api.ok("POST", "/messages/\(m.id)/star", body: ["starred": on]); mutateMessage(m.chatId, m.id) { $0.starred = on } } catch { flash(error) }
    }

    func markRead(_ chatId: String) {
        guard let c = chat(chatId) else { return }
        let last = messages[chatId]?.last(where: { !$0.pending })
        if c.unreadCount == 0, last == nil || last!.senderId == myId || last!.status == "read" { return }
        mutateChat(chatId) { $0.unreadCount = 0 }
        var body: [String: Any] = [:]
        if let last { body["up_to_message_id"] = last.id }
        Task { _ = try? await api.ok("POST", "/chats/\(chatId)/read", body: body) }
    }

    func sendTyping(_ chatId: String, _ on: Bool) {
        socket.send(["type": "typing", "chat_id": chatId, "is_typing": on])
    }

    // MARK: Chats

    func openDirect(with userId: String) async {
        do {
            let r: ChatEnv = try await api.call("POST", "/chats/direct", body: ["user_id": userId])
            upsertChat(r.chat)
            tab = .chats
            selectedChat = r.chat.id
        } catch { flash(error) }
    }

    func createGroup(name: String, description: String, members: [String]) async -> Bool {
        do {
            let r: ChatEnv = try await api.call("POST", "/chats/group", body: ["name": name, "description": description, "member_ids": members])
            upsertChat(r.chat)
            selectedChat = r.chat.id
            return true
        } catch { flash(error); return false }
    }

    func setPrefs(_ chatId: String, pinned: Bool? = nil, muted: Bool? = nil, archived arch: Bool? = nil, unread: Bool? = nil) async {
        var body: [String: Any] = [:]
        if let pinned { body["pinned"] = pinned }
        if let muted { body["muted"] = muted }
        if let arch { body["archived"] = arch }
        if let unread { body["mark_unread"] = unread }
        do {
            try await api.ok("PATCH", "/chats/\(chatId)/prefs", body: body)
            if let c = try? await api.call("GET", "/chats/\(chatId)", as: ChatEnv.self).chat { upsertChat(c) }
        } catch { flash(error) }
    }

    func updateChat(_ chatId: String, _ body: [String: Any]) async {
        do { upsertChat(try await api.call("PATCH", "/chats/\(chatId)", body: body, as: ChatEnv.self).chat) } catch { flash(error) }
    }

    func clearHistory(_ chatId: String) async {
        do { try await api.ok("DELETE", "/chats/\(chatId)/messages"); messages[chatId] = []; mutateChat(chatId) { $0.lastMessage = nil } } catch { flash(error) }
    }

    func leave(_ chatId: String) async {
        do {
            try await api.ok("POST", "/chats/\(chatId)/leave")
            chats.removeAll { $0.id == chatId }; archived.removeAll { $0.id == chatId }
            if selectedChat == chatId { selectedChat = nil }
        } catch { flash(error) }
    }

    func addMembers(_ chatId: String, _ ids: [String]) async {
        do { upsertChat(try await api.call("POST", "/chats/\(chatId)/members", body: ["user_ids": ids], as: ChatEnv.self).chat) } catch { flash(error) }
    }

    func removeMember(_ chatId: String, _ userId: String) async {
        do { upsertChat(try await api.call("DELETE", "/chats/\(chatId)/members/\(userId)", as: ChatEnv.self).chat) } catch { flash(error) }
    }

    func setRole(_ chatId: String, _ userId: String, admin: Bool) async {
        do { upsertChat(try await api.call("PATCH", "/chats/\(chatId)/members/\(userId)", body: ["role": admin ? "admin" : "member"], as: ChatEnv.self).chat) } catch { flash(error) }
    }

    func block(_ userId: String, _ on: Bool) async {
        do {
            try await api.ok(on ? "POST" : "DELETE", "/contacts/\(userId)/block")
            if let i = users.firstIndex(where: { $0.id == userId }) { users[i].isBlocked = on }
            show(on ? "Blocked" : "Unblocked")
        } catch { flash(error) }
    }

    // MARK: Socket events

    private func obj<T: Decodable>(_ any: Any?, _ t: T.Type) -> T? {
        guard let any, let d = try? JSONSerialization.data(withJSONObject: any) else { return nil }
        return try? JSONDecoder.pingset.decode(T.self, from: d)
    }

    func apply(_ e: [String: Any]) {
        let type = e["type"] as? String ?? ""
        switch type {
        case "message.new":
            guard let m = obj(e["message"], Message.self) else { return }
            receive(m)
        case "message.update":
            guard let m = obj(e["message"], Message.self) else { return }
            mutateMessage(m.chatId, m.id) { $0 = m }
        case "message.delete":
            guard let c = e["chat_id"] as? String, let id = e["message_id"] as? String else { return }
            removeOrBlank(c, id, everyone: (e["scope"] as? String) == "everyone")
        case "message.reaction":
            guard let c = e["chat_id"] as? String, let id = e["message_id"] as? String, let r = obj(e["reactions"], [Reaction].self) else { return }
            mutateMessage(c, id) { $0.reactions = r }
        case "chat.read":
            guard let c = e["chat_id"] as? String, let u = e["user_id"] as? String else { return }
            if u == myId { mutateChat(c) { $0.unreadCount = 0 }; return }
            markOwnRead(c, upTo: e["up_to_message_id"] as? String)
        case "chat.update":
            guard let c = obj(e["chat"], Chat.self) else { return }
            upsertChat(c)
        case "presence":
            guard let u = e["user_id"] as? String else { return }
            let on = e["online"] as? Bool ?? false
            let seen = e["last_seen"] as? String
            if let i = users.firstIndex(where: { $0.id == u }) { users[i].online = on; if let seen { users[i].lastSeen = seen } }
            for list in [\Store.chats, \Store.archived] {
                for i in self[keyPath: list].indices {
                    if let j = self[keyPath: list][i].members.firstIndex(where: { $0.userId == u }) {
                        self[keyPath: list][i].members[j].online = on
                        if let seen { self[keyPath: list][i].members[j].lastSeen = seen }
                    }
                }
            }
        case "typing":
            guard let c = e["chat_id"] as? String, let u = e["user_id"] as? String, u != myId else { return }
            if e["is_typing"] as? Bool == true {
                typing[c, default: [:]][u] = TypingInfo(name: e["display_name"] as? String ?? "", until: .now.addingTimeInterval(6))
                Task { try? await Task.sleep(for: .seconds(6.2)); self.pruneTyping(c) }
            } else {
                typing[c]?[u] = nil
            }
        case "call.ring":
            guard let call = obj(e["call"], Call.self) else { return }
            upsertCall(call)
            calls.ring(call)
        case "call.update":
            guard let call = obj(e["call"], Call.self) else { return }
            upsertCall(call)
            calls.update(call)
        case "call.signal":
            calls.signal(e)
        case "agent.status":
            guard let u = e["user_id"] as? String else { return }
            let s = AgentStatus(state: e["state"] as? String ?? "", line: e["line"] as? String ?? "",
                                chatId: e["chat_id"] as? String, updatedAt: e["at"] as? String)
            agentStatus[u] = s
            if profiles[u] != nil { profiles[u]?.status = s; refreshProfile(u) }
        default: break
        }
    }

    private func pruneTyping(_ chatId: String) {
        typing[chatId] = typing[chatId]?.filter { $0.value.until > .now }
    }

    /// Refetches an open profile (after a status change or a new message from the agent).
    @ObservationIgnored private var profileRefresh: [String: Task<Void, Never>] = [:]
    func refreshProfile(_ agentId: String) {
        guard profiles[agentId] != nil else { return }
        profileRefresh[agentId]?.cancel()
        profileRefresh[agentId] = Task {
            try? await Task.sleep(for: .milliseconds(400))
            guard !Task.isCancelled, profiles[agentId] != nil else { return }
            try? await loadProfile(agentId)
        }
    }

    private func receive(_ m: Message) {
        typing[m.chatId]?[m.senderId] = nil
        if profiles[m.senderId] != nil { refreshProfile(m.senderId) }
        if var list = messages[m.chatId] {
            if let i = list.firstIndex(where: { $0.id == m.id }) { list[i] = m } else { list.append(m) }
            messages[m.chatId] = list
        }
        let mine = m.senderId == myId
        let visible = visibleChat == m.chatId && isActive
        if chat(m.chatId) == nil {
            Task {
                if let c = try? await api.call("GET", "/chats/\(m.chatId)", as: ChatEnv.self).chat { upsertChat(c) }
                if !mine { notify(m) }
            }
            return
        }
        mutateChat(m.chatId) { c in
            c.lastMessage = m
            c.updatedAt = m.createdAt
            if !mine && !visible { c.unreadCount += 1 }
        }
        if visible && !mine { markRead(m.chatId) }
        if !mine && !visible { notify(m) }
    }

    private func markOwnRead(_ chatId: String, upTo: String?) {
        guard var list = messages[chatId] else {
            mutateChat(chatId) { c in if c.lastMessage?.senderId == self.myId { c.lastMessage?.status = "read" } }
            return
        }
        let limit = upTo.flatMap { id in list.firstIndex { $0.id == id } } ?? (list.count - 1)
        guard limit >= 0 else { return }
        for i in 0...limit where list[i].senderId == myId && !list[i].pending { list[i].status = "read" }
        messages[chatId] = list
        mutateChat(chatId) { c in if c.lastMessage?.senderId == self.myId { c.lastMessage?.status = "read" } }
    }

    func upsertCall(_ call: Call) {
        if let i = callLog.firstIndex(where: { $0.id == call.id }) { callLog[i] = call } else { callLog.insert(call, at: 0) }
    }

    // MARK: Notifications and toasts

    func requestNotifications() {
        #if DEBUG
        if UserDefaults.standard.string(forKey: "TEST_SERVER") != nil { return }   // layout checks: no system prompt
        #endif
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) { _, _ in }
    }

    private func notify(_ m: Message) {
        guard notifyMessages, let c = chat(m.chatId), !c.muted else { return }
        let n = UNMutableNotificationContent()
        n.title = c.isGroup ? title(c) : m.senderName
        if c.isGroup { n.subtitle = m.senderName }
        n.body = Fmt.preview(m)
        n.sound = .default
        n.threadIdentifier = c.id
        n.userInfo = ["chat_id": c.id]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: m.id, content: n, trigger: nil))
    }

    func notifyCall(_ call: Call) {
        guard notifyCalls, !isActive else { return }
        let n = UNMutableNotificationContent()
        n.title = call.callerName
        n.body = call.isVideo ? "Incoming video call" : "Incoming voice call"
        n.sound = .defaultRingtone
        n.userInfo = ["call_id": call.id]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: call.id, content: n, trigger: nil))
    }

    func show(_ text: String) {
        toast = text
        Task { try? await Task.sleep(for: .seconds(2.4)); if toast == text { toast = nil } }
    }

    func flash(_ error: Error) {
        if (error as? URLError)?.code == .cancelled || error is CancellationError { return }
        show(error.localizedDescription)
    }
}
