import QuickLook
import SwiftUI

struct ChatInfoView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(CallManager.self) private var calls
    @Environment(\.dismiss) private var dismiss
    let chatId: String
    @State private var summary: SummaryEnv?
    @State private var summarizing = false
    @State private var adding = false
    @State private var editing = false
    @State private var confirmLeave = false
    @State private var confirmClear = false
    @State private var searching = false

    private var chat: Chat? { store.chat(chatId) }

    var body: some View {
        if let chat {
            let other = chat.other(store.myId)
            let iAmAdmin = chat.role(of: store.myId) == "admin" || chat.role(of: store.myId) == "owner"
            List {
                Section {
                    VStack(spacing: 10) {
                        Avatar(id: other?.userId ?? chat.id, name: store.title(chat), url: chat.avatarUrl ?? other?.avatarUrl, size: 88,
                               online: store.online(chat), group: chat.isGroup)
                        Text(store.title(chat)).font(.title2.weight(.bold)).foregroundStyle(C.text)
                        Text(chat.isGroup ? "Group · \(chat.members.count) members" : store.subtitle(chat)).font(.subheadline).foregroundStyle(C.muted)
                        if chat.isGroup && !chat.description.isEmpty {
                            Text(chat.description).font(.subheadline).foregroundStyle(C.text).multilineTextAlignment(.center)
                        } else if let o = other, let u = store.user(o.userId), !u.about.isEmpty {
                            Text(u.about).font(.subheadline).foregroundStyle(C.text)
                        }
                        HStack(spacing: 12) {
                            if let agent = store.peerAgent(chat) {
                                pill("Profile", "cpu") { Nav.shared.agentProfile = agent.userId }
                            } else {
                                pill("Voice", "phone") { Task { await calls.start(chat: chat, video: false) } }
                                pill("Video", "video") { Task { await calls.start(chat: chat, video: true) } }
                            }
                            Button { searching = true } label: { pillLabel("Search", "magnifyingglass") }.buttonStyle(.plain)
                        }
                        .padding(.top, 6)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 8)
                    .listRowBackground(Color.clear)
                }

                if store.may("summaries") {
                Section("AI summary") {
                    if let s = summary {
                        if s.available == false {
                            Text("Summaries need a local Ollama model on the server (PINGSET_OLLAMA_URL).").font(.footnote).foregroundStyle(C.muted)
                        } else {
                            Text(s.summary ?? "").font(.subheadline).foregroundStyle(C.text)
                            if let m = s.model { Text("by \(m), on your server").font(.caption).foregroundStyle(C.muted) }
                        }
                    }
                    Button {
                        summarizing = true
                        Task {
                            do { summary = try await store.api.call("POST", "/chats/\(chatId)/summarize") } catch { store.flash(error) }
                            summarizing = false
                        }
                    } label: {
                        HStack { Label(summary == nil ? "Summarize this chat" : "Summarize again", systemImage: "text.badge.star"); if summarizing { Spacer(); ProgressView() } }
                    }
                    .disabled(summarizing)
                }
                .rowBackground(look)
                }

                Section {
                    NavigationLink { ChatSearchView(chatId: chatId, mode: .media) } label: { Label("Media, files and links", systemImage: "photo.on.rectangle") }
                    NavigationLink { ChatSearchView(chatId: chatId, mode: .starred) } label: { Label("Starred messages", systemImage: "star") }
                    NavigationLink { ChatSearchView(chatId: chatId, mode: .pinned) } label: { Label("Pinned messages", systemImage: "pin") }
                }
                .rowBackground(look)

                Section {
                    Toggle(isOn: Binding(get: { chat.muted }, set: { v in Task { await store.setPrefs(chatId, muted: v) } })) {
                        Label("Mute notifications", systemImage: "bell.slash")
                    }
                    Picker(selection: Binding(get: { chat.disappearingSeconds }, set: { v in Task { await store.updateChat(chatId, ["disappearing_seconds": v]) } })) {
                        ForEach(Fmt.disappearingOptions, id: \.0) { Text($0.1).tag($0.0) }
                    } label: { Label("Disappearing messages", systemImage: "timer") }
                    .disabled(chat.isGroup && !iAmAdmin)
                    Toggle(isOn: Binding(get: { chat.archived }, set: { v in Task { await store.setPrefs(chatId, archived: v) } })) {
                        Label("Archived", systemImage: "archivebox")
                    }
                }
                .tint(C.accent)
                .rowBackground(look)

                if chat.isGroup {
                    Section("\(chat.members.count) members") {
                        if iAmAdmin {
                            Button { adding = true } label: { Label("Add members", systemImage: "person.badge.plus") }
                            Button { editing = true } label: { Label("Edit name and description", systemImage: "pencil") }
                        }
                        ForEach(chat.members) { m in
                            HStack(spacing: 12) {
                                Avatar(id: m.userId, name: m.displayName, url: m.avatarUrl, size: 38, online: store.user(m.userId)?.online ?? m.online)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(m.userId == store.myId ? "You" : m.displayName).foregroundStyle(C.text)
                                    Text(store.user(m.userId)?.about ?? "").font(.caption).foregroundStyle(C.muted).lineLimit(1)
                                }
                                Spacer()
                                if m.role == "admin" || m.role == "owner" {
                                    Text("Admin").font(.caption2.weight(.semibold)).foregroundStyle(C.accent)
                                        .padding(.horizontal, 7).padding(.vertical, 3).background(C.accentSoft, in: Capsule())
                                }
                            }
                            .contextMenu {
                                if m.userId != store.myId {
                                    Button { Task { await store.openDirect(with: m.userId) } } label: { Label("Message", systemImage: "message") }
                                    if iAmAdmin {
                                        Button { Task { await store.setRole(chatId, m.userId, admin: m.role != "admin") } } label: {
                                            Label(m.role == "admin" ? "Remove admin" : "Make admin", systemImage: "star")
                                        }
                                        Button(role: .destructive) { Task { await store.removeMember(chatId, m.userId) } } label: { Label("Remove from group", systemImage: "person.badge.minus") }
                                    }
                                }
                            }
                        }
                    }
                    .rowBackground(look)
                }

                Section {
                    Button(role: .destructive) { confirmClear = true } label: { Label("Clear chat history", systemImage: "trash") }
                    if chat.isGroup {
                        Button(role: .destructive) { confirmLeave = true } label: { Label("Leave group", systemImage: "rectangle.portrait.and.arrow.right") }
                    } else if let o = other {
                        let blocked = store.user(o.userId)?.isBlocked == true
                        Button(role: blocked ? nil : .destructive) { Task { await store.block(o.userId, !blocked) } } label: {
                            Label(blocked ? "Unblock \(o.displayName)" : "Block \(o.displayName)", systemImage: "hand.raised")
                        }
                    }
                }
                .rowBackground(look)
            }
            .themedList(look)
            .navigationTitle(chat.isGroup ? "Group info" : "Contact info")
            .navigationBarTitleDisplayMode(.inline)
            .navigationDestination(isPresented: $searching) { ChatSearchView(chatId: chatId, mode: .search) }
            .sheet(isPresented: $adding) { AddMembersSheet(chat: chat) }
            .sheet(isPresented: $editing) { EditGroupSheet(chat: chat) }
            .confirmationDialog("Clear all messages in this chat for you?", isPresented: $confirmClear, titleVisibility: .visible) {
                Button("Clear history", role: .destructive) { Task { await store.clearHistory(chatId) } }
            }
            .confirmationDialog("Leave \(chat.name)?", isPresented: $confirmLeave, titleVisibility: .visible) {
                Button("Leave group", role: .destructive) { Task { await store.leave(chatId); dismiss() } }
            }
        }
    }

    private func pill(_ title: String, _ icon: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { pillLabel(title, icon) }.buttonStyle(.plain).disabled(calls.inCall)
    }

    private func pillLabel(_ title: String, _ icon: String) -> some View {
        VStack(spacing: 4) {
            Image(systemName: icon).font(.system(size: 18))
            Text(title).font(.caption)
        }
        .foregroundStyle(C.accent)
        .frame(width: 84, height: 58)
        .background(look.p.surface, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(look.p.border))
    }
}

struct AddMembersSheet: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    let chat: Chat
    @State private var selected: Set<String> = []
    var body: some View {
        NavigationStack {
            PeoplePicker(multiple: true, exclude: Set(chat.members.map(\.userId)), selected: $selected)
                .navigationTitle("Add members").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) { Button("Add") { let ids = Array(selected); Task { await store.addMembers(chat.id, ids); dismiss() } }.disabled(selected.isEmpty) }
                }
        }
    }
}

struct EditGroupSheet: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(\.dismiss) private var dismiss
    let chat: Chat
    @State private var name = ""
    @State private var about = ""
    var body: some View {
        NavigationStack {
            Form {
                TextField("Group name", text: $name).rowBackground(look)
                TextField("Description", text: $about, axis: .vertical).rowBackground(look)
            }
            .themedList(look)
            .navigationTitle("Edit group").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { await store.updateChat(chat.id, ["name": name, "description": about]); dismiss() } }
                        .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .onAppear { name = chat.name; about = chat.description }
        }
        .presentationDetents([.medium])
    }
}

/// Search, starred, pinned or media of one chat.
struct ChatSearchView: View {
    enum Mode { case search, starred, pinned, media }
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    let chatId: String
    let mode: Mode
    @State private var query = ""
    @State private var results: [Message] = []
    @State private var kind = "image"
    @State private var preview: URL?
    @State private var viewer: Message?

    var body: some View {
        List {
            if mode == .media {
                Picker("Kind", selection: $kind) {
                    Text("Photos").tag("image"); Text("Videos").tag("video"); Text("Files").tag("file"); Text("PDFs").tag("pdf"); Text("Voice").tag("audio")
                }
                .pickerStyle(.segmented)
                .listRowBackground(Color.clear)
            }
            if mode == .media && (kind == "image" || kind == "video") {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 100), spacing: 4)], spacing: 4) {
                    ForEach(results) { m in
                        if let media = m.media {
                            Button { viewer = m } label: {
                                ZStack {
                                    if kind == "image" { RemoteImage(path: media.url, key: "img:\(media.id)") } else {
                                        Color.black.opacity(0.4); Image(systemName: "play.fill").foregroundStyle(.white)
                                    }
                                }
                                .frame(height: 100).clipShape(RoundedRectangle(cornerRadius: 6))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
                .listRowBackground(Color.clear)
            } else {
                ForEach(results) { m in
                    Button { open(m) } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            HStack {
                                Text(m.senderId == store.myId ? "You" : m.senderName).font(.subheadline.weight(.semibold)).foregroundStyle(C.text)
                                Spacer()
                                Text(Fmt.listTime(m.createdAt)).font(.caption).foregroundStyle(C.muted)
                            }
                            Text(Fmt.preview(m)).font(.subheadline).foregroundStyle(C.muted).lineLimit(3)
                        }
                    }
                    .rowBackground(look)
                }
            }
            if results.isEmpty {
                Text(mode == .search && query.isEmpty ? "Type to search this chat" : "Nothing here yet").foregroundStyle(C.muted)
                    .frame(maxWidth: .infinity).padding(.vertical, 40).listRowBackground(Color.clear)
            }
        }
        .themedList(look)
        .navigationTitle(["Search", "Starred", "Pinned", "Media and files"][[Mode.search, .starred, .pinned, .media].firstIndex(of: mode)!])
        .navigationBarTitleDisplayMode(.inline)
        .modifier(SearchableIf(on: mode == .search, text: $query))
        .task(id: "\(query)|\(kind)") { await load() }
        .quickLookPreview($preview)
        .fullScreenCover(item: $viewer) { m in MediaViewer(message: m) }
    }

    private func load() async {
        var q: [String: String?] = ["limit": "100"]
        switch mode {
        case .search:
            guard !query.isEmpty else { results = []; return }
            try? await Task.sleep(for: .milliseconds(250))
            q["q"] = query
        case .starred: q["starred"] = "true"
        case .pinned: q["pinned"] = "true"
        case .media: q["kind"] = kind
        }
        results = ((try? await store.api.call("GET", "/chats/\(chatId)/messages", query: q, as: MessagesEnv.self).messages) ?? []).reversed()
    }

    private func open(_ m: Message) {
        guard let media = m.media else { return }
        if m.kind == "image" || m.kind == "video" { viewer = m; return }
        if m.kind == "audio", let url = Fmt.resolve(media.url, base: store.server) { AudioPlayback.shared.toggle(id: m.id, url: url); return }
        guard let url = Fmt.resolve(media.downloadUrl, base: store.server) else { return }
        Task { preview = try? await store.api.download(url, filename: media.filename) }
    }
}

struct SearchableIf: ViewModifier {
    let on: Bool
    @Binding var text: String
    func body(content: Content) -> some View {
        if on { content.searchable(text: $text, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search messages") } else { content }
    }
}
