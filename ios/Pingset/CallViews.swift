import SwiftUI
import WebRTC

struct CallsView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(CallManager.self) private var calls

    var body: some View {
        List {
            ForEach(store.callLog) { c in
                let outgoing = c.callerId == store.myId
                let missed = c.status == "missed" || (c.status == "declined" && outgoing)
                HStack(spacing: 12) {
                    let chat = store.chat(c.chatId)
                    let o = chat?.other(store.myId)
                    Avatar(id: o?.userId ?? c.chatId, name: chat.map(store.title) ?? c.chatName, url: chat?.avatarUrl ?? o?.avatarUrl, size: 44, group: chat?.isGroup ?? false)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(chat.map(store.title) ?? c.chatName).font(.body.weight(.semibold)).foregroundStyle(missed && !outgoing ? C.danger : C.text)
                        HStack(spacing: 5) {
                            Image(systemName: outgoing ? "arrow.up.right" : "arrow.down.left").font(.caption.weight(.bold))
                                .foregroundStyle(missed ? C.danger : C.success)
                            Text(statusText(c, outgoing: outgoing)).font(.caption).foregroundStyle(C.muted)
                        }
                    }
                    Spacer()
                    Text(Fmt.listTime(c.startedAt)).font(.caption).foregroundStyle(C.muted)
                    Button {
                        if let chat { Task { await calls.start(chat: chat, video: c.isVideo) } }
                    } label: {
                        Image(systemName: c.isVideo ? "video" : "phone").foregroundStyle(C.accent).frame(width: 36, height: 36)
                    }
                    .buttonStyle(.borderless)
                    .disabled(calls.inCall || chat == nil)
                }
                .padding(.vertical, look.rowPad / 2)
                .listRowBackground(look.p.bg)
            }
            if store.callLog.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "phone").font(.largeTitle).foregroundStyle(C.muted)
                    Text("No calls yet").foregroundStyle(C.text)
                    Text("Start a voice or video call from any chat.").font(.subheadline).foregroundStyle(C.muted)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 60).listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain)
        .themedList(look)
        .navigationTitle("Calls")
        .refreshable { await store.loadCalls() }
        .task { await store.loadCalls() }
    }

    private func statusText(_ c: Call, outgoing: Bool) -> String {
        let kind = c.isVideo ? "Video" : "Voice"
        switch c.status {
        case "missed": return outgoing ? "\(kind) · No answer" : "\(kind) · Missed"
        case "declined": return "\(kind) · Declined"
        case "ringing": return "\(kind) · Ringing"
        case "active": return "\(kind) · In progress"
        default: return c.durationSeconds > 0 ? "\(kind) · \(Fmt.duration(c.durationSeconds))" : kind
        }
    }
}

struct IncomingCallBanner: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(CallManager.self) private var calls
    let call: Call

    var body: some View {
        let chat = store.chat(call.chatId)
        VStack(spacing: 14) {
            HStack(spacing: 12) {
                Avatar(id: call.callerId, name: call.callerName, url: store.user(call.callerId)?.avatarUrl, size: 50)
                VStack(alignment: .leading, spacing: 2) {
                    Text(call.callerName).font(.headline).foregroundStyle(C.text)
                    Text("\(call.isVideo ? "Video" : "Voice") call\(chat?.isGroup == true ? " · \(chat!.name)" : "")").font(.subheadline).foregroundStyle(C.muted)
                }
                Spacer()
            }
            HStack(spacing: 10) {
                Button { Task { await calls.decline() } } label: {
                    Label("Decline", systemImage: "phone.down.fill").frame(maxWidth: .infinity).padding(.vertical, 11)
                        .background(C.danger, in: RoundedRectangle(cornerRadius: 10)).foregroundStyle(.white)
                }
                if call.isVideo {
                    Button { Task { await calls.accept(video: false) } } label: {
                        Image(systemName: "phone.fill").padding(.vertical, 11).padding(.horizontal, 16)
                            .background(look.p.elevated, in: RoundedRectangle(cornerRadius: 10)).foregroundStyle(C.accent)
                    }
                }
                Button { Task { await calls.accept(video: call.isVideo) } } label: {
                    Label("Accept", systemImage: call.isVideo ? "video.fill" : "phone.fill").frame(maxWidth: .infinity).padding(.vertical, 11)
                        .background(C.success, in: RoundedRectangle(cornerRadius: 10)).foregroundStyle(.white)
                }
            }
            .font(.subheadline.weight(.semibold))
            .buttonStyle(.plain)
        }
        .padding(16)
        .background(look.p.elevated, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).stroke(look.p.borderStrong))
        .shadow(color: .black.opacity(0.4), radius: 20, y: 8)
        .padding(.horizontal, 12)
        .frame(maxWidth: 520)
    }
}

struct VideoView: UIViewRepresentable {
    let track: RTCVideoTrack?
    var mirror = false
    var fill = true

    final class Holder { var track: RTCVideoTrack? }

    func makeCoordinator() -> Holder { Holder() }

    func makeUIView(context: Context) -> RTCMTLVideoView {
        let v = RTCMTLVideoView(frame: .zero)
        v.videoContentMode = fill ? .scaleAspectFill : .scaleAspectFit
        v.clipsToBounds = true
        return v
    }

    func updateUIView(_ v: RTCMTLVideoView, context: Context) {
        v.transform = mirror ? CGAffineTransform(scaleX: -1, y: 1) : .identity
        if context.coordinator.track !== track {
            context.coordinator.track?.remove(v)
            track?.add(v)
            context.coordinator.track = track
        }
    }

    static func dismantleUIView(_ v: RTCMTLVideoView, coordinator: Holder) {
        coordinator.track?.remove(v)
        coordinator.track = nil
    }
}

struct InCallView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(CallManager.self) private var calls

    var body: some View {
        ZStack {
            Color(hex: 0x080A0D).ignoresSafeArea()
            stage.ignoresSafeArea()
            VStack {
                header
                Spacer()
                if let note = calls.mediaNote {
                    Text(note).font(.footnote).foregroundStyle(C.warning).padding(.horizontal, 14).padding(.vertical, 8)
                        .background(.black.opacity(0.5), in: Capsule())
                }
                controls
            }
            .padding()
            if calls.cameraOn, calls.localVideo != nil || calls.demo, calls.peers.contains(where: { $0.video != nil && $0.videoEnabled }) || calls.demo {
                VStack { HStack { Spacer(); selfView.frame(width: 110, height: 160).padding(.top, 90).padding(.trailing, 16) }; Spacer() }
            }
        }
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
    }

    private var header: some View {
        HStack {
            Button { calls.minimized = true } label: {
                Image(systemName: "chevron.down").font(.title3.weight(.semibold)).foregroundStyle(.white)
                    .frame(width: 44, height: 44).background(.white.opacity(0.12), in: Circle())
            }
            Spacer()
            VStack(spacing: 2) {
                Text(calls.title).font(.headline).foregroundStyle(.white)
                Group {
                    if let t = calls.connectedAt { Text(t, style: .timer).monospacedDigit() }
                    else { Text(calls.peers.isEmpty ? "Ringing…" : "Connecting…") }
                }
                .font(.subheadline).foregroundStyle(.white.opacity(0.7))
            }
            Spacer()
            Color.clear.frame(width: 44, height: 44)
        }
    }

    /// Remote participants: one fills the screen; several share a grid.
    @ViewBuilder private var stage: some View {
        let peers = calls.peers
        if peers.count <= 1 {
            if let p = peers.first, p.video != nil, p.videoEnabled {
                VideoView(track: p.video)
            } else if calls.cameraOn && (calls.localVideo != nil) && peers.first?.videoEnabled != true {
                VideoView(track: calls.localVideo, mirror: calls.frontCamera).overlay(Color.black.opacity(0.15))
                    .overlay(alignment: .center) { placeholder(peers.first) }
            } else {
                placeholder(peers.first)
            }
        } else {
            let cols = peers.count <= 4 ? 2 : 3
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: cols), spacing: 6) {
                ForEach(peers) { p in
                    ZStack(alignment: .bottomLeading) {
                        if p.video != nil && p.videoEnabled { VideoView(track: p.video) } else {
                            Color(hex: 0x15191F)
                            Avatar(id: p.id, name: p.name, url: store.user(p.id)?.avatarUrl, size: 64).frame(maxWidth: .infinity, maxHeight: .infinity)
                        }
                        HStack(spacing: 4) {
                            if p.muted { Image(systemName: "mic.slash.fill") }
                            Text(p.name).lineLimit(1)
                        }
                        .font(.caption.weight(.semibold)).foregroundStyle(.white).padding(6).background(.black.opacity(0.5), in: Capsule()).padding(6)
                    }
                    .aspectRatio(3 / 4, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                }
            }
            .padding(.horizontal, 8).padding(.vertical, 110)
        }
    }

    private func placeholder(_ p: Peer?) -> some View {
        let chat = store.chat(calls.active?.chatId)
        let name = p?.name ?? calls.title
        return VStack(spacing: 14) {
            Avatar(id: p?.id ?? chat?.id ?? "x", name: name, url: p.flatMap { store.user($0.id)?.avatarUrl }, size: 120, group: p == nil && chat?.isGroup == true)
            if p?.muted == true { Label("Muted", systemImage: "mic.slash.fill").font(.subheadline).foregroundStyle(.white.opacity(0.7)) }
            if let s = p?.state, s == "reconnecting" || s == "failed" {
                Text(s == "failed" ? "Connection lost" : "Reconnecting…").font(.subheadline).foregroundStyle(C.warning)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var selfView: some View {
        ZStack {
            if calls.demo { Color(hex: 0x1C222B); Image(systemName: "person.fill").font(.largeTitle).foregroundStyle(C.muted) }
            else { VideoView(track: calls.localVideo, mirror: calls.frontCamera) }
        }
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(.white.opacity(0.25)))
        .onTapGesture(count: 2) { calls.flipCamera() }
    }

    private var controls: some View {
        HStack(spacing: 18) {
            round(calls.muted ? "mic.slash.fill" : "mic.fill", on: calls.muted) { calls.toggleMute() }
            round(calls.cameraOn ? "video.fill" : "video.slash.fill", on: !calls.cameraOn) { calls.toggleCamera() }
            if calls.cameraOn { round("arrow.triangle.2.circlepath.camera", on: false) { calls.flipCamera() } }
            if UIDevice.current.userInterfaceIdiom == .phone { round(calls.speaker ? "speaker.wave.3.fill" : "speaker.fill", on: calls.speaker) { calls.toggleSpeaker() } }
            Button { calls.hangUp() } label: {
                Image(systemName: "phone.down.fill").font(.title2).foregroundStyle(.white)
                    .frame(width: 64, height: 64).background(C.danger, in: Circle())
            }
        }
        .padding(.bottom, 10)
    }

    private func round(_ icon: String, on: Bool, _ run: @escaping () -> Void) -> some View {
        Button(action: run) {
            Image(systemName: icon).font(.title3).foregroundStyle(on ? Color.black : .white)
                .frame(width: 56, height: 56).background(on ? Color.white : .white.opacity(0.14), in: Circle())
        }
    }
}

struct ContactsView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @State private var query = ""

    private var people: [User] {
        store.users.filter { $0.id != store.myId && (query.isEmpty || $0.displayName.localizedCaseInsensitiveContains(query) || $0.email.localizedCaseInsensitiveContains(query)) }
            .sorted { ($0.online ? 0 : 1, $0.displayName) < ($1.online ? 0 : 1, $1.displayName) }
    }

    var body: some View {
        List {
            ForEach(people) { u in
                Button { Task { await store.openDirect(with: u.id) } } label: {
                    HStack(spacing: 12) {
                        Avatar(id: u.id, name: u.displayName, url: u.avatarUrl, size: 46, online: u.online)
                        VStack(alignment: .leading, spacing: 2) {
                            HStack {
                                Text(u.displayName).font(.body.weight(.semibold)).foregroundStyle(C.text)
                                if u.isAgent { AgentBadge() }
                                if u.isBlocked { Text("Blocked").font(.caption2).foregroundStyle(C.danger) }
                            }
                            Text(u.about.isEmpty ? (u.online ? "online" : Fmt.lastSeen(u.lastSeen)) : u.about).font(.subheadline).foregroundStyle(C.muted).lineLimit(1)
                        }
                        Spacer()
                        Text(u.online ? "online" : "").font(.caption).foregroundStyle(C.success)
                    }
                }
                .listRowBackground(look.p.bg)
                .contextMenu {
                    Button { Task { await store.openDirect(with: u.id) } } label: { Label("Message", systemImage: "message") }
                    Button(role: u.isBlocked ? nil : .destructive) { Task { await store.block(u.id, !u.isBlocked) } } label: {
                        Label(u.isBlocked ? "Unblock" : "Block", systemImage: "hand.raised")
                    }
                }
            }
            if people.isEmpty {
                Text(!query.isEmpty ? "No one found" : store.may("people") ? "Nobody else is on this server yet." + (store.me?.isAdmin == true ? " Invite people from Settings → Admin." : "")
                     : "People who write to you show up here. To find others yourself, ask an admin of this server.")
                    .font(.subheadline).foregroundStyle(C.muted).frame(maxWidth: .infinity).padding(.vertical, 40).listRowBackground(Color.clear)
            }
        }
        .listStyle(.plain)
        .themedList(look)
        .navigationTitle("Contacts")
        .searchable(text: $query, prompt: "Search people")
        .refreshable { await store.loadUsers() }
        .task { await store.loadUsers() }
    }
}
