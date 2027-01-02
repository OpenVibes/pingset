import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

enum SettingsRoute: String, Hashable { case profile, appearance, privacy, storage, stickers, ai, admin }

struct SettingsRoot: View {
    @Bindable private var nav = Nav.shared
    var body: some View {
        NavigationStack(path: $nav.settings) {
            SettingsView()
                .navigationDestination(for: SettingsRoute.self) { r in
                    switch r {
                    case .profile: ProfileView()
                    case .appearance: AppearanceView()
                    case .privacy: PrivacyView()
                    case .storage: StorageView()
                    case .stickers: StickersView()
                    case .ai: AIAccessView()
                    case .admin: AdminView()
                    }
                }
        }
    }
}

struct SettingsView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var version = ""

    var body: some View {
        List {
            if let me = store.me {
                Section {
                    NavigationLink(value: SettingsRoute.profile) {
                        HStack(spacing: 14) {
                            Avatar(id: me.id, name: me.displayName, url: me.avatarUrl, size: 58)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(me.displayName).font(.title3.weight(.semibold)).foregroundStyle(C.text)
                                Text(me.about.isEmpty ? me.email : me.about).font(.subheadline).foregroundStyle(C.muted).lineLimit(1)
                            }
                        }
                        .padding(.vertical, 4)
                    }
                }
                .rowBackground(look)
            }
            Section {
                row(.appearance, "Notifications & appearance", "paintbrush", 0x0F766E)
                row(.privacy, "Privacy & security", "lock", 0x1D4ED8)
                row(.storage, "Storage & data", "internaldrive", 0x7C3AED)
                row(.stickers, "Stickers", "face.smiling", 0xB45309)
                if store.may("agents") { row(.ai, "AI access & MCP", "cpu", 0xBE185D) }
                if store.me?.isAdmin == true { row(.admin, "Admin", "person.badge.key", 0x15803D) }
            }
            .rowBackground(look)
            Section("Server") {
                LabeledContent("Address", value: store.server?.absoluteString ?? "")
                LabeledContent("Server version", value: version)
                LabeledContent("Realtime", value: store.socketStatus == .open ? "Connected" : (store.socketStatus == .connecting ? "Connecting…" : "Offline"))
                LabeledContent("App version", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "")
                Button("Use a different server") { store.changeServer() }
            }
            .rowBackground(look)
            Section {
                Button("Sign out", role: .destructive) { Task { await store.signOut() } }
            }
            .rowBackground(look)
        }
        .themedList(look)
        .navigationTitle("Settings")
        .task {
            if let h = try? await store.api.call("GET", "/health", as: Health.self) { version = h.version ?? "" }
            if let u = try? await store.api.call("GET", "/auth/me", as: UserEnv.self) { store.me = u.user }
        }
    }

    private func row(_ r: SettingsRoute, _ title: String, _ icon: String, _ color: UInt32) -> some View {
        NavigationLink(value: r) {
            Label {
                Text(title).foregroundStyle(C.text)
            } icon: {
                Image(systemName: icon).font(.system(size: 14, weight: .semibold)).foregroundStyle(.white)
                    .frame(width: 28, height: 28).background(Color(hex: color), in: RoundedRectangle(cornerRadius: 7))
            }
        }
    }
}

struct ProfileView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var name = ""
    @State private var about = ""
    @State private var status = "available"
    @State private var photo: PhotosPickerItem?
    @State private var saving = false

    var body: some View {
        Form {
            Section {
                HStack {
                    Spacer()
                    PhotosPicker(selection: $photo, matching: .images) {
                        ZStack(alignment: .bottomTrailing) {
                            if let me = store.me { Avatar(id: me.id, name: me.displayName, url: me.avatarUrl, size: 96) }
                            Image(systemName: "camera.fill").font(.caption).foregroundStyle(C.accentInk).padding(7).background(C.accent, in: Circle())
                        }
                    }
                    Spacer()
                }
                .listRowBackground(Color.clear)
            }
            Section("Name") { TextField("Display name", text: $name) }.rowBackground(look)
            Section("About") { TextField("A line about you", text: $about, axis: .vertical) }.rowBackground(look)
            Section("Status") {
                Picker("Status", selection: $status) {
                    Text("Available").tag("available"); Text("Busy").tag("busy"); Text("Away").tag("away"); Text("Do not disturb").tag("dnd")
                }
                .pickerStyle(.menu)
            }
            .rowBackground(look)
            Section("Account") {
                LabeledContent("Email", value: store.me?.email ?? "")
                LabeledContent("Role", value: store.me?.role.capitalized ?? "")
            }
            .rowBackground(look)
        }
        .themedList(look)
        .navigationTitle("Profile")
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") { Task { await save() } }.disabled(saving || name.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        }
        .onAppear { name = store.me?.displayName ?? ""; about = store.me?.about ?? ""; status = store.me?.status.isEmpty == false ? store.me!.status : "available" }
        .onChange(of: photo) { _, item in
            guard let item else { return }
            Task {
                guard let data = try? await item.loadTransferable(type: Data.self), let img = UIImage(data: data) else { return }
                let side = min(img.size.width, img.size.height)
                let crop = CGRect(x: (img.size.width - side) / 2, y: (img.size.height - side) / 2, width: side, height: side)
                let r = UIGraphicsImageRenderer(size: CGSize(width: 512, height: 512))
                let out = r.jpegData(withCompressionQuality: 0.85) { _ in
                    img.draw(in: CGRect(x: -crop.minX * 512 / side, y: -crop.minY * 512 / side, width: img.size.width * 512 / side, height: img.size.height * 512 / side))
                }
                do {
                    let up: MediaEnv = try await store.api.upload("/media", data: out, filename: "avatar.jpg", mime: "image/jpeg", fields: ["category": "avatar"])
                    store.me = try await store.api.call("PATCH", "/auth/me", body: ["avatar_media_id": up.media.id], as: UserEnv.self).user
                    store.show("Photo updated")
                } catch { store.flash(error) }
            }
        }
    }

    private func save() async {
        saving = true
        defer { saving = false }
        do {
            store.me = try await store.api.call("PATCH", "/auth/me", body: ["display_name": name, "about": about, "status": status], as: UserEnv.self).user
            store.show("Saved")
        } catch { store.flash(error) }
    }
}

struct AppearanceView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look

    var body: some View {
        @Bindable var look = look
        @Bindable var store = store
        Form {
            Section("Theme") {
                HStack(spacing: 12) {
                    ForEach(ThemeName.allCases) { t in
                        let p = Palette.of(t)
                        Button { look.theme = t } label: {
                            VStack(spacing: 6) {
                                VStack(alignment: .trailing, spacing: 4) {
                                    RoundedRectangle(cornerRadius: 4).fill(p.bubbleOther).frame(width: 40, height: 10).frame(maxWidth: .infinity, alignment: .leading)
                                    RoundedRectangle(cornerRadius: 4).fill(p.bubbleOwn).overlay(RoundedRectangle(cornerRadius: 4).stroke(p.bubbleOwnBorder)).frame(width: 34, height: 10)
                                    RoundedRectangle(cornerRadius: 4).fill(C.accent).frame(width: 22, height: 6)
                                }
                                .padding(10)
                                .frame(height: 64)
                                .background(p.bg, in: RoundedRectangle(cornerRadius: 10))
                                .overlay(RoundedRectangle(cornerRadius: 10).stroke(look.theme == t ? C.accent : p.border, lineWidth: look.theme == t ? 2 : 1))
                                Text(t.label).font(.caption).foregroundStyle(look.theme == t ? C.accent : C.muted)
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.vertical, 4)
            }
            .rowBackground(look)
            Section("Layout") {
                Picker("Density", selection: $look.density) { Text("Comfortable").tag(Density.comfortable); Text("Compact").tag(Density.compact) }
                Picker("Text size", selection: $look.textSize) { ForEach(TextSize.allCases) { Text($0.label).tag($0) } }
            }
            .rowBackground(look)
            Section {
                Toggle("Message notifications", isOn: $store.notifyMessages)
                Toggle("Call notifications", isOn: $store.notifyCalls)
            } header: { Text("Notifications") } footer: {
                Text("Pingset has no push service, so iOS only delivers notifications while the app is open or was used in the last moments. Calls ring while the app is open.")
            }
            .tint(C.accent)
            .rowBackground(look)
        }
        .themedList(look)
        .navigationTitle("Notifications & appearance")
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct PrivacyView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var blocked: [User] = []
    @State private var current = ""
    @State private var next = ""
    @State private var confirmAll = false

    var body: some View {
        Form {
            Section("Blocked contacts") {
                ForEach(blocked) { u in
                    HStack {
                        Avatar(id: u.id, name: u.displayName, url: u.avatarUrl, size: 34)
                        Text(u.displayName)
                        Spacer()
                        Button("Unblock") { Task { await store.block(u.id, false); await load() } }.foregroundStyle(C.accent)
                    }
                }
                if blocked.isEmpty { Text("No one").foregroundStyle(C.muted) }
            }
            .rowBackground(look)
            Section {
                SecureField("Current password", text: $current).textContentType(.password)
                SecureField("New password (10+ characters)", text: $next).textContentType(.newPassword)
                Button("Change password") { Task { await change() } }.disabled(current.isEmpty || next.count < 10)
            } header: { Text("Password") } footer: { Text("Changing it signs out your other devices and voids old file links.") }
            .rowBackground(look)
            if store.me?.features != nil, let url = store.server.flatMap({ URL(string: $0.absoluteString + "/app/#/settings/profile") }) {
                Section {
                    Link("Single sign-on and devices", destination: url)
                } footer: { Text("Opens your account in the browser.") }
                .rowBackground(look)
            }
            Section {
                Button("Sign out everywhere", role: .destructive) { confirmAll = true }
            } footer: { Text("Ends every session and revokes every API key on this account.") }
            .rowBackground(look)
        }
        .themedList(look)
        .navigationTitle("Privacy & security")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .confirmationDialog("Sign out on every device and revoke all API keys?", isPresented: $confirmAll, titleVisibility: .visible) {
            Button("Sign out everywhere", role: .destructive) { Task { await store.signOut(everywhere: true) } }
        }
    }

    private func load() async { blocked = (try? await store.api.call("GET", "/contacts/blocked", as: UsersEnv.self).users) ?? [] }

    private func change() async {
        do {
            let r: PasswordEnv = try await store.api.call("POST", "/auth/password", body: ["current_password": current, "new_password": next])
            if let t = r.token { store.api.token = t; Keychain.set("token", t) }
            current = ""; next = ""
            store.show("Password changed")
        } catch { store.flash(error) }
    }
}

struct StorageView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var s: Storage?

    private let cats: [(String, String, UInt32)] = [("image", "Images", 0x14B8A6), ("video", "Videos", 0x6366F1), ("audio", "Audio", 0xF59E0B),
                                                     ("pdf", "PDFs", 0xEF4444), ("file", "Files", 0x64748B), ("sticker", "Stickers", 0xEC4899)]

    var body: some View {
        List {
            if let s {
                Section {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(Fmt.bytes(s.totalBytes)).font(.largeTitle.weight(.bold)).foregroundStyle(C.text)
                        Text("on your server").font(.subheadline).foregroundStyle(C.muted)
                        GeometryReader { g in
                            HStack(spacing: 2) {
                                ForEach(cats, id: \.0) { c in
                                    let v = s.byCategory?[c.0] ?? 0
                                    if v > 0 { Rectangle().fill(Color(hex: c.2)).frame(width: max(3, g.size.width * CGFloat(v) / CGFloat(max(s.totalBytes, 1)))) }
                                }
                            }
                        }
                        .frame(height: 10).clipShape(Capsule())
                        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], alignment: .leading, spacing: 8) {
                            ForEach(cats, id: \.0) { c in
                                HStack(spacing: 6) {
                                    Circle().fill(Color(hex: c.2)).frame(width: 8, height: 8)
                                    Text(c.1).foregroundStyle(C.text)
                                    Spacer()
                                    Text(Fmt.bytes(s.byCategory?[c.0] ?? 0)).foregroundStyle(C.muted).monospacedDigit()
                                }
                                .font(.subheadline)
                            }
                        }
                    }
                    .padding(.vertical, 6)
                }
                .rowBackground(look)
                Section("By chat") {
                    ForEach(s.byChat) { c in
                        HStack {
                            Text(store.chat(c.chatId).map(store.title) ?? c.chatName).foregroundStyle(C.text)
                            Spacer()
                            Text("\(c.fileCount) files · \(Fmt.bytes(c.totalBytes))").font(.subheadline).foregroundStyle(C.muted)
                        }
                    }
                }
                .rowBackground(look)
                Section("Largest files") {
                    ForEach(s.largestFiles) { f in
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(f.filename).foregroundStyle(C.text).lineLimit(1)
                                Text("\(f.category == "pdf" ? "PDF" : f.category.capitalized) · \(Fmt.listTime(f.createdAt))").font(.caption).foregroundStyle(C.muted)
                            }
                            Spacer()
                            Text(Fmt.bytes(f.sizeBytes)).font(.subheadline).foregroundStyle(C.muted).monospacedDigit()
                        }
                        .swipeActions {
                            Button(role: .destructive) { Task { await delete(f) } } label: { Label("Delete", systemImage: "trash") }
                        }
                    }
                }
                .rowBackground(look)
            } else {
                ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
            }
        }
        .themedList(look)
        .navigationTitle("Storage & data")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { await load() }
        .task { await load() }
    }

    private func load() async { s = try? await store.api.call("GET", "/storage") }

    private func delete(_ f: MediaRef) async {
        do { try await store.api.ok("DELETE", "/media/\(f.id)"); await load(); store.show("Deleted \(f.filename)") } catch { store.flash(error) }
    }
}

struct StickersView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var newPack = ""
    @State private var addingTo: StickerPack?
    @State private var item: PhotosPickerItem?
    @State private var label = ""
    @State private var emoji = ""
    @State private var pick = false

    var body: some View {
        List {
            Section {
                HStack {
                    TextField("New pack name", text: $newPack)
                    Button("Create") {
                        Task {
                            do { _ = try await store.api.call("POST", "/stickers/packs", body: ["name": newPack], as: PackEnv.self); newPack = ""; await store.loadPacks() } catch { store.flash(error) }
                        }
                    }
                    .disabled(newPack.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .rowBackground(look)
            ForEach(store.packs) { p in
                Section {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 64), spacing: 10)], spacing: 10) {
                        ForEach(p.stickers) { s in
                            StickerImage(sticker: s).frame(width: 60, height: 60)
                                .contextMenu {
                                    Text(s.label)
                                    if !p.builtIn {
                                        Button(role: .destructive) {
                                            Task { do { try await store.api.ok("DELETE", "/stickers/items/\(s.id)"); await store.loadPacks() } catch { store.flash(error) } }
                                        } label: { Label("Delete", systemImage: "trash") }
                                    }
                                }
                        }
                    }
                    .padding(.vertical, 4)
                    if !p.builtIn {
                        Button { addingTo = p } label: { Label("Add a sticker (PNG or WebP)", systemImage: "plus") }
                    }
                } header: {
                    HStack { Text(p.name); if p.builtIn { Text("Built in").foregroundStyle(C.muted) } }
                }
                .rowBackground(look)
            }
        }
        .themedList(look)
        .navigationTitle("Stickers")
        .navigationBarTitleDisplayMode(.inline)
        .task { await store.loadPacks() }
        .sheet(item: $addingTo) { p in
            NavigationStack {
                Form {
                    PhotosPicker(selection: $item, matching: .images) { Label(item == nil ? "Choose a picture" : "Picture chosen", systemImage: "photo") }
                    TextField("Label", text: $label)
                    TextField("Emoji (optional)", text: $emoji)
                }
                .themedList(look)
                .navigationTitle("Add to \(p.name)").navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { addingTo = nil } }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Add") { Task { await add(p) } }.disabled(item == nil || label.isEmpty)
                    }
                }
            }
            .presentationDetents([.medium])
        }
    }

    private func add(_ p: StickerPack) async {
        guard let item, let data = try? await item.loadTransferable(type: Data.self), let img = UIImage(data: data),
              let png = img.preparingThumbnail(of: CGSize(width: 384, height: 384 * img.size.height / max(img.size.width, 1)))?.pngData() ?? img.pngData() else { return }
        do {
            let _: StickerEnv = try await store.api.upload("/stickers/packs/\(p.id)/items", data: png, filename: "sticker.png", mime: "image/png",
                                                            fields: ["label": label, "emoji": emoji])
            await store.loadPacks()
            addingTo = nil; self.item = nil; label = ""; emoji = ""
        } catch { store.flash(error) }
    }
}

struct AIAccessView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var keys: [ApiKey] = []
    @State private var activity: [Activity] = []
    @State private var name = ""
    @State private var full = false
    @State private var created: NewKey?

    var body: some View {
        List {
            if let created {
                Section {
                    Text(created.key).font(.system(.footnote, design: .monospaced)).foregroundStyle(C.text).textSelection(.enabled)
                    Button { UIPasteboard.general.string = created.key; store.show("Key copied") } label: { Label("Copy key", systemImage: "doc.on.doc") }
                } header: { Text("New key") } footer: { Text("Copy it now. Pingset only stores a hash, so it can't show this key again.") }
                .rowBackground(look)
            }
            Section {
                TextField("Name (e.g. Claude Code on my laptop)", text: $name)
                Toggle("Full access (can send messages)", isOn: $full).tint(C.accent)
                Button("Create key") { Task { await create() } }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
            } header: { Text("New API key") } footer: {
                Text("Agents connect to the MCP server at \(store.server?.absoluteString ?? "<server>")/mcp with the header Authorization: Bearer <key>. Read-only keys can list and search; full keys can also send messages.")
            }
            .rowBackground(look)
            Section("Keys") {
                ForEach(keys) { k in
                    VStack(alignment: .leading, spacing: 2) {
                        HStack {
                            Text(k.name).foregroundStyle(C.text)
                            Spacer()
                            Text(k.scope).font(.caption.weight(.semibold)).foregroundStyle(k.scope == "full" ? C.warning : C.accent)
                        }
                        Text("\(k.prefix)… · \(k.lastUsedAt.map { "used \(Fmt.listTime($0))" } ?? "never used")").font(.caption).foregroundStyle(C.muted)
                    }
                    .swipeActions {
                        Button(role: .destructive) { Task { await revoke(k) } } label: { Label("Revoke", systemImage: "trash") }
                    }
                }
                if keys.isEmpty { Text("No keys yet").foregroundStyle(C.muted) }
            }
            .rowBackground(look)
            Section("Agent activity") {
                ForEach(activity) { a in
                    HStack(alignment: .top) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(a.summary.isEmpty ? a.action : a.summary).foregroundStyle(a.undone ? C.muted : C.text).strikethrough(a.undone)
                            Text("\(a.actor)\(a.via.isEmpty ? "" : " via \(a.via)") · \(Fmt.listTime(a.createdAt))").font(.caption).foregroundStyle(C.muted)
                        }
                        Spacer()
                        if a.undoable && !a.undone {
                            Button("Undo") { Task { await undo(a) } }.font(.subheadline).foregroundStyle(C.accent).buttonStyle(.borderless)
                        }
                    }
                }
                if activity.isEmpty { Text("Nothing yet").foregroundStyle(C.muted) }
            }
            .rowBackground(look)
        }
        .themedList(look)
        .navigationTitle("AI access & MCP")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
    }

    private func load() async {
        keys = (try? await store.api.call("GET", "/keys", as: KeysEnv.self).keys) ?? []
        activity = (try? await store.api.call("GET", "/activity", as: ActivityEnv.self).items) ?? []
    }

    private func create() async {
        do {
            created = try await store.api.call("POST", "/keys", body: ["name": name, "scope": full ? "full" : "read"])
            name = ""
            await load()
        } catch { store.flash(error) }
    }

    private func revoke(_ k: ApiKey) async {
        do { try await store.api.ok("DELETE", "/keys/\(k.id)"); await load() } catch { store.flash(error) }
    }

    private func undo(_ a: Activity) async {
        do { try await store.api.ok("POST", "/activity/\(a.id)/undo"); await load(); store.show("Undone") } catch { store.flash(error) }
    }
}

struct AdminView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var users: [User] = []
    @State private var invites: [Invite] = []
    @State private var open = false
    @State private var uses = 1
    @State private var hours = 168

    var body: some View {
        List {
            Section {
                Toggle("Open registration", isOn: Binding(get: { open }, set: { v in Task { await setOpen(v) } })).tint(C.accent)
            } footer: { Text("When off, new people need an invite code to create an account.") }
            .rowBackground(look)
            Section("Invites") {
                Stepper("Uses: \(uses)", value: $uses, in: 1...50)
                Picker("Expires", selection: $hours) { Text("1 day").tag(24); Text("7 days").tag(168); Text("30 days").tag(720) }
                Button { Task { await invite() } } label: { Label("Create invite code", systemImage: "ticket") }
                ForEach(invites) { i in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(i.code).font(.system(.body, design: .monospaced)).foregroundStyle(C.text).textSelection(.enabled)
                            Text("\(i.uses ?? 0)/\(i.maxUses.map(String.init) ?? "∞") used\(i.expiresAt.map { " · expires \(Fmt.date($0)?.formatted(date: .abbreviated, time: .omitted) ?? "")" } ?? "")")
                                .font(.caption).foregroundStyle(C.muted)
                        }
                        Spacer()
                        Button { UIPasteboard.general.string = i.code; store.show("Code copied") } label: { Image(systemName: "doc.on.doc") }.buttonStyle(.borderless)
                    }
                    .swipeActions {
                        Button(role: .destructive) { Task { try? await store.api.ok("DELETE", "/admin/invites/\(i.code)"); await load() } } label: { Label("Revoke", systemImage: "trash") }
                    }
                }
            }
            .rowBackground(look)
            if store.me?.features != nil, let url = store.server.flatMap({ URL(string: $0.absoluteString + "/app/#/settings/people") }) {
                Section {
                    Link("People and rights", destination: url)
                } footer: { Text("Who may chat, find others, make groups and connect agents. Opens in the browser.") }
                .rowBackground(look)
            }
            Section("\(users.count) accounts") {
                ForEach(users) { u in
                    HStack(spacing: 12) {
                        Avatar(id: u.id, name: u.displayName, url: u.avatarUrl, size: 36, online: u.online)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(u.displayName).foregroundStyle(C.text)
                            Text(u.email).font(.caption).foregroundStyle(C.muted)
                        }
                        Spacer()
                        Text(u.role.capitalized).font(.caption.weight(.semibold)).foregroundStyle(u.isAdmin ? C.accent : C.muted)
                    }
                }
            }
            .rowBackground(look)
        }
        .themedList(look)
        .navigationTitle("Admin")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
    }

    private func load() async {
        users = (try? await store.api.call("GET", "/admin/users", as: UsersEnv.self).users) ?? []
        invites = (try? await store.api.call("GET", "/admin/invites", as: InvitesEnv.self).invites) ?? []
        if let s = try? await store.api.call("GET", "/auth/status", as: AuthStatus.self) { open = s.registrationOpen }
    }

    private func setOpen(_ v: Bool) async {
        do { open = try await store.api.call("PATCH", "/admin/settings", body: ["open_registration": v], as: AdminSettingsEnv.self).openRegistration ?? v } catch { store.flash(error) }
    }

    private func invite() async {
        do {
            let i: Invite = try await store.api.call("POST", "/admin/invites", body: ["max_uses": uses, "expires_hours": hours])
            UIPasteboard.general.string = i.code
            store.show("Invite \(i.code) copied")
            await load()
        } catch { store.flash(error) }
    }
}
