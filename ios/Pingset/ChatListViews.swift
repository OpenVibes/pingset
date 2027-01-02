import SwiftUI

/// Chat list on the left, the open chat on the right (iPad); a stack on iPhone.
struct ChatsSplit: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var visibility = NavigationSplitViewVisibility.all

    var body: some View {
        @Bindable var store = store
        NavigationSplitView(columnVisibility: $visibility) {
            ChatListView()
                .navigationSplitViewColumnWidth(min: 300, ideal: 340, max: 420)
        } detail: {
            if let id = store.selectedChat, store.chat(id) != nil {
                NavigationStack { ChatRoomView(chatId: id) }.id(id)
            } else {
                ZStack {
                    look.p.bg.ignoresSafeArea()
                    VStack(spacing: 12) {
                        BrandMark(size: 56).opacity(0.9)
                        Text("Pick a chat").font(.title3.weight(.semibold)).foregroundStyle(C.text)
                        Text("Messages, calls and files stay on your own server.").font(.subheadline).foregroundStyle(C.muted)
                    }
                }
            }
        }
        .navigationSplitViewStyle(.balanced)
    }
}

struct ChatListView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var query = ""
    @State private var showArchived = false
    @State private var newChat = false
    @State private var results: SearchEnv?
    @Bindable private var nav = Nav.shared

    private var list: [Chat] {
        let base = showArchived ? store.archived : store.chats
        guard !query.isEmpty else { return base }
        return base.filter { store.title($0).localizedCaseInsensitiveContains(query) || $0.lastMessage?.body.localizedCaseInsensitiveContains(query) == true }
    }

    var body: some View {
        @Bindable var store = store
        List(selection: $store.selectedChat) {
            if store.socketStatus != .open && store.loadedChats {
                Label(store.socketStatus == .connecting ? "Connecting…" : "Offline — reconnecting", systemImage: "wifi.exclamationmark")
                    .font(.footnote).foregroundStyle(C.warning)
                    .listRowBackground(Color.clear)
            }
            if !showArchived && !store.archived.isEmpty && query.isEmpty {
                Button { showArchived = true } label: {
                    HStack {
                        Image(systemName: "archivebox").frame(width: 44)
                        Text("Archived").foregroundStyle(C.text)
                        Spacer()
                        Text("\(store.archived.count)").foregroundStyle(C.muted)
                    }
                }
                .listRowBackground(look.p.bg)
            }
            ForEach(list) { c in
                ChatRow(chat: c)
                    .tag(c.id)
                    .listRowBackground(store.selectedChat == c.id ? look.p.elevated : look.p.bg)
                    .listRowInsets(EdgeInsets(top: look.rowPad, leading: 14, bottom: look.rowPad, trailing: 14))
                    .swipeActions(edge: .leading) {
                        Button { Task { await store.setPrefs(c.id, unread: c.unreadCount == 0) } } label: {
                            Label(c.unreadCount == 0 ? "Unread" : "Read", systemImage: c.unreadCount == 0 ? "message.badge" : "message")
                        }.tint(C.accentPressed)
                        Button { Task { await store.setPrefs(c.id, pinned: !c.pinned) } } label: {
                            Label(c.pinned ? "Unpin" : "Pin", systemImage: c.pinned ? "pin.slash" : "pin")
                        }.tint(Color(hex: 0x475569))
                    }
                    .swipeActions(edge: .trailing) {
                        Button { Task { await store.setPrefs(c.id, archived: !c.archived) } } label: {
                            Label(c.archived ? "Unarchive" : "Archive", systemImage: "archivebox")
                        }.tint(Color(hex: 0x64748B))
                        Button { Task { await store.setPrefs(c.id, muted: !c.muted) } } label: {
                            Label(c.muted ? "Unmute" : "Mute", systemImage: c.muted ? "bell" : "bell.slash")
                        }.tint(Color(hex: 0x334155))
                    }
                    .contextMenu { ChatMenu(chat: c) }
            }
            if let results, !query.isEmpty, let msgs = results.messages, !msgs.isEmpty {
                Section("Messages") {
                    ForEach(msgs.prefix(30)) { m in
                        Button { store.selectedChat = m.chatId } label: {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(store.chat(m.chatId).map(store.title) ?? m.senderName).font(.subheadline.weight(.semibold)).foregroundStyle(C.text)
                                Text(Fmt.preview(m)).font(.subheadline).foregroundStyle(C.muted).lineLimit(2)
                            }
                        }
                        .listRowBackground(look.p.bg)
                    }
                }
            }
            if list.isEmpty && store.loadedChats && query.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: showArchived ? "archivebox" : "bubble.left.and.bubble.right").font(.largeTitle).foregroundStyle(C.muted)
                    Text(showArchived ? "No archived chats" : "No chats yet").foregroundStyle(C.text)
                    if !showArchived {
                        Button("Start a chat") { newChat = true }.buttonStyle(.borderedProminent).tint(C.accent).foregroundStyle(C.accentInk)
                    }
                }
                .frame(maxWidth: .infinity).padding(.vertical, 60)
                .listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain)
        .themedList(look)
        .navigationTitle(showArchived ? "Archived" : "Chats")
        .searchable(text: $query, prompt: "Search chats and messages")
        .task(id: query) {
            guard query.count >= 2 else { results = nil; return }
            try? await Task.sleep(for: .milliseconds(300))
            results = try? await store.api.call("GET", "/search", query: ["q": query])
        }
        .refreshable { await store.loadChats() }
        .toolbar {
            if showArchived {
                ToolbarItem(placement: .topBarLeading) { Button { showArchived = false } label: { Label("Chats", systemImage: "chevron.left") } }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button { newChat = true } label: { Label("New chat", systemImage: "square.and.pencil") }
                    if store.may("groups") { Button { nav.newGroup = true } label: { Label("New group", systemImage: "person.3") } }
                } label: { Image(systemName: "square.and.pencil") }
            }
        }
        .sheet(isPresented: $newChat) { NewChatSheet() }
        .sheet(isPresented: $nav.newGroup) { NewGroupSheet() }
    }
}

struct ChatMenu: View {
    @Environment(Store.self) private var store
    let chat: Chat
    @State private var confirmClear = false

    var body: some View {
        Button { Task { await store.setPrefs(chat.id, pinned: !chat.pinned) } } label: { Label(chat.pinned ? "Unpin" : "Pin", systemImage: "pin") }
        Button { Task { await store.setPrefs(chat.id, muted: !chat.muted) } } label: { Label(chat.muted ? "Unmute" : "Mute", systemImage: chat.muted ? "bell" : "bell.slash") }
        Button { Task { await store.setPrefs(chat.id, archived: !chat.archived) } } label: { Label(chat.archived ? "Unarchive" : "Archive", systemImage: "archivebox") }
        Button { Task { await store.setPrefs(chat.id, unread: chat.unreadCount == 0) } } label: { Label(chat.unreadCount == 0 ? "Mark as unread" : "Mark as read", systemImage: "message.badge") }
        Divider()
        Button(role: .destructive) { Task { await store.clearHistory(chat.id) } } label: { Label("Clear history", systemImage: "trash") }
    }
}

struct ChatRow: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    let chat: Chat

    var body: some View {
        let other = chat.other(store.myId)
        let typing = store.typingNames(chat.id)
        HStack(spacing: 12) {
            Avatar(id: other?.userId ?? chat.id, name: store.title(chat), url: chat.avatarUrl ?? other?.avatarUrl, size: 50,
                   online: !chat.isGroup && store.online(chat), group: chat.isGroup)
            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .firstTextBaseline) {
                    Text(store.title(chat)).font(.system(size: look.textSize.body, weight: .semibold)).foregroundStyle(C.text).lineLimit(1)
                    if store.peerAgent(chat) != nil { AgentBadge() }
                    if chat.muted { Image(systemName: "bell.slash.fill").font(.caption2).foregroundStyle(C.muted) }
                    Spacer(minLength: 6)
                    Text(Fmt.listTime(chat.lastMessage?.createdAt ?? chat.updatedAt))
                        .font(.caption).foregroundStyle(chat.unreadCount > 0 && !chat.muted ? C.accent : C.muted)
                }
                HStack(alignment: .center, spacing: 4) {
                    if typing.isEmpty, let m = chat.lastMessage, m.senderId == store.myId, !m.deletedForAll { Ticks(message: m, size: 11) }
                    Text(typing.isEmpty ? Fmt.preview(chat.lastMessage, me: store.myId, group: chat.isGroup) : (chat.isGroup ? "\(typing.joined(separator: ", ")) typing…" : "typing…"))
                        .font(.system(size: look.textSize.body - 1.5))
                        .foregroundStyle(typing.isEmpty ? C.muted : C.accent)
                        .lineLimit(1)
                    Spacer(minLength: 6)
                    if chat.pinned { Image(systemName: "pin.fill").font(.caption2).foregroundStyle(C.muted).rotationEffect(.degrees(45)) }
                    if chat.unreadCount > 0 {
                        Text("\(chat.unreadCount)")
                            .font(.caption2.weight(.bold)).monospacedDigit()
                            .foregroundStyle(chat.muted ? C.text : C.accentInk)
                            .padding(.horizontal, 6).frame(minWidth: 20, minHeight: 20)
                            .background(chat.muted ? look.p.borderStrong : C.accent, in: Capsule())
                    }
                }
            }
        }
        .contentShape(Rectangle())
    }
}

struct Ticks: View {
    let message: Message
    var size: CGFloat = 12
    var body: some View {
        Group {
            if message.failed {
                Image(systemName: "exclamationmark.circle.fill").foregroundStyle(C.danger)
            } else if message.pending {
                Image(systemName: "clock").foregroundStyle(C.muted)
            } else {
                switch message.status {
                case "read": Image(systemName: "checkmark.circle.fill").foregroundStyle(C.accent)
                case "delivered": Image(systemName: "checkmark.circle").foregroundStyle(C.muted)
                default: Image(systemName: "checkmark").foregroundStyle(C.muted)
                }
            }
        }
        .font(.system(size: size, weight: .semibold))
    }
}

/// Pick people (one for a direct chat, several for a group or to add to one).
struct PeoplePicker: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    var multiple: Bool
    var exclude: Set<String> = []
    @Binding var selected: Set<String>
    var onPick: ((User) -> Void)?
    @State private var query = ""
    @State private var found: [User] = []

    var body: some View {
        List {
            ForEach(found.filter { $0.id != store.myId && !exclude.contains($0.id) && !$0.isBlocked }) { u in
                Button {
                    if multiple { if selected.contains(u.id) { selected.remove(u.id) } else { selected.insert(u.id) } } else { onPick?(u) }
                } label: {
                    HStack(spacing: 12) {
                        Avatar(id: u.id, name: u.displayName, url: u.avatarUrl, size: 40, online: u.online)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(u.displayName).foregroundStyle(C.text)
                            Text(u.about.isEmpty ? u.email : u.about).font(.caption).foregroundStyle(C.muted).lineLimit(1)
                        }
                        Spacer()
                        if multiple {
                            Image(systemName: selected.contains(u.id) ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(selected.contains(u.id) ? C.accent : C.muted).font(.title3)
                        }
                    }
                }
                .rowBackground(look)
            }
        }
        .themedList(look)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search people")
        .task(id: query) {
            if !query.isEmpty { try? await Task.sleep(for: .milliseconds(250)) }
            found = (try? await store.api.call("GET", "/users", query: ["q": query.isEmpty ? nil : query], as: UsersEnv.self).users) ?? store.users
        }
    }
}

struct NewChatSheet: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    @State private var none: Set<String> = []

    var body: some View {
        NavigationStack {
            PeoplePicker(multiple: false, selected: $none) { u in
                Task { await store.openDirect(with: u.id); dismiss() }
            }
            .navigationTitle("New chat")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
    }
}

struct NewGroupSheet: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(\.dismiss) private var dismiss
    @State private var selected: Set<String> = []
    @State private var step = 0
    @State private var name = ""
    @State private var about = ""
    @State private var busy = false

    var body: some View {
        NavigationStack {
            Group {
                if step == 0 {
                    PeoplePicker(multiple: true, selected: $selected)
                } else {
                    Form {
                        Section {
                            TextField("Group name", text: $name)
                            TextField("Description (optional)", text: $about, axis: .vertical)
                        }.rowBackground(look)
                        Section("\(selected.count) members") {
                            ForEach(store.users.filter { selected.contains($0.id) }) { u in
                                HStack { Avatar(id: u.id, name: u.displayName, url: u.avatarUrl, size: 30); Text(u.displayName) }
                            }
                        }.rowBackground(look)
                    }
                    .themedList(look)
                }
            }
            .navigationTitle(step == 0 ? "Add members" : "New group")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(step == 0 ? "Cancel" : "Back") { if step == 0 { dismiss() } else { step = 0 } } }
                ToolbarItem(placement: .confirmationAction) {
                    if step == 0 {
                        Button("Next") { step = 1 }.disabled(selected.isEmpty)
                    } else {
                        Button("Create") {
                            busy = true
                            Task {
                                if await store.createGroup(name: name, description: about, members: Array(selected)) { dismiss() }
                                busy = false
                            }
                        }
                        .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty || busy)
                    }
                }
            }
        }
    }
}
