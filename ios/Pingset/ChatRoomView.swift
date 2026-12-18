import AVKit
import PhotosUI
import QuickLook
import SwiftUI
import UniformTypeIdentifiers

struct ChatRoomView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(CallManager.self) private var calls
    let chatId: String

    @State private var draft = ""
    @State private var replyTo: Message?
    @State private var editing: Message?
    @State private var actionsFor: Message?
    @State private var forwarding: Message?
    @State private var viewer: Message?
    @State private var preview: URL?
    @State private var pinned: Message?
    @State private var loadingOlder = false
    @State private var loaded = false
    @State private var jump: String?
    @Bindable private var nav = Nav.shared

    private var chat: Chat? { store.chat(chatId) }
    private var list: [Message] { store.messages[chatId] ?? [] }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: 2) {
                    if store.hasMore[chatId] == true {
                        ProgressView().tint(C.muted).padding()
                            .onAppear { Task { await older(proxy) } }
                    } else if loaded {
                        Text(chat?.disappearingSeconds ?? 0 > 0 ? "Messages disappear after \(Fmt.disappearingLabel(chat!.disappearingSeconds))." : "Messages and files stay on your Pingset server.")
                            .font(.caption).foregroundStyle(C.muted)
                            .padding(.horizontal, 12).padding(.vertical, 6)
                            .background(look.p.surface, in: Capsule())
                            .padding(.vertical, 14)
                    }
                    ForEach(Array(list.enumerated()), id: \.element.id) { i, m in
                        let prev = i > 0 ? list[i - 1] : nil
                        if needsDay(m, prev) { DaySeparator(date: Fmt.date(m.createdAt) ?? .now) }
                        MessageRow(message: m, chat: chat, grouped: prev.map { sameRun($0, m) } ?? false,
                                   onReply: { replyTo = m; editing = nil },
                                   onActions: { actionsFor = m },
                                   onOpen: { open(m) },
                                   onJump: { id in withAnimation { proxy.scrollTo(id, anchor: .center) }; flash(id) })
                            .id(m.id)
                            .background(jump == m.id ? C.accentSoft : Color.clear)
                    }
                    let t = store.typingNames(chatId)
                    if !t.isEmpty { TypingBubble(names: chat?.isGroup == true ? t : []).id("typing") }
                    Color.clear.frame(height: 4).id("bottom")
                }
                .padding(.horizontal, 10)
            }
            .defaultScrollAnchor(.bottom)
            .scrollDismissesKeyboard(.interactively)
            .background(look.p.bg)
            .safeAreaInset(edge: .top, spacing: 0) {
                VStack(spacing: 0) {
                    if let chat { AgentStrip(chat: chat) }
                    if let pinned { PinnedBar(message: pinned) { withAnimation { proxy.scrollTo(pinned.id, anchor: .center) }; flash(pinned.id) } }
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                Composer(chatId: chatId, draft: $draft, replyTo: $replyTo, editing: $editing)
            }
            .onChange(of: list.last?.id) { _, _ in
                withAnimation(.snappy) { proxy.scrollTo("bottom", anchor: .bottom) }
            }
            .onChange(of: store.typingNames(chatId).isEmpty) { _, empty in
                if !empty { withAnimation { proxy.scrollTo("bottom", anchor: .bottom) } }
            }
        }
        .toolbar { header }
        .toolbar(UIDevice.current.userInterfaceIdiom == .phone ? .hidden : .automatic, for: .tabBar)
        .navigationBarTitleDisplayMode(.inline)
        .toolbarBackground(look.p.surface, for: .navigationBar)
        .toolbarBackground(.visible, for: .navigationBar)
        .navigationDestination(isPresented: $nav.showInfo) { ChatInfoView(chatId: chatId) }
        .sheet(item: $actionsFor) { m in MessageActions(message: m, chat: chat, onReply: { replyTo = m; editing = nil }, onEdit: { editing = m; replyTo = nil; draft = m.body }, onForward: { forwarding = m }) }
        .sheet(item: $forwarding) { m in ForwardSheet(message: m) }
        .fullScreenCover(item: $viewer) { m in MediaViewer(message: m) }
        .quickLookPreview($preview)
        .onAppear { takeDraft() }
        .onChange(of: store.pendingDraft[chatId]) { _, _ in takeDraft() }
        .task {
            store.visibleChat = chatId
            if store.messages[chatId] == nil { await store.loadMessages(chatId) }
            loaded = true
            store.markRead(chatId)
            pinned = try? await store.api.call("GET", "/chats/\(chatId)/messages", query: ["pinned": "true", "limit": "20"], as: MessagesEnv.self).messages.last
            await store.loadMessages(chatId)
        }
        .onChange(of: list.filter(\.pinned).last?.id) { _, _ in
            if let p = list.filter(\.pinned).last { pinned = p } else if let cur = pinned, list.contains(where: { $0.id == cur.id && !$0.pinned }) { pinned = nil }
        }
        .onDisappear { if store.visibleChat == chatId { store.visibleChat = nil } }
    }

    @ToolbarContentBuilder private var header: some ToolbarContent {
        ToolbarItem(placement: .principal) {
            if let chat {
                Button { nav.showInfo = true } label: {
                    HStack(spacing: 10) {
                        let o = chat.other(store.myId)
                        Avatar(id: o?.userId ?? chat.id, name: store.title(chat), url: chat.avatarUrl ?? o?.avatarUrl, size: 34, group: chat.isGroup)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(store.title(chat)).font(.headline).foregroundStyle(C.text).lineLimit(1)
                            let sub = store.subtitle(chat)
                            let agentState = store.peerAgent(chat).flatMap { store.status(of: $0.userId)?.state }
                            Text(sub).font(.caption)
                                .foregroundStyle(sub.hasSuffix("typing…") || sub == "online" || agentState == "working" ? C.accent : (agentState == "needs_you" ? C.warning : C.muted))
                                .lineLimit(1)
                        }
                    }
                    .frame(maxWidth: 360, alignment: .leading)
                }
                .buttonStyle(.plain)
            }
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            if let chat, let agent = store.peerAgent(chat) {
                // Agents can't take calls (CONTRACT §10): their profile instead.
                Button { nav.agentProfile = agent.userId } label: { Image(systemName: "cpu") }
                    .accessibilityLabel("Agent profile")
            } else if let chat {
                Button { Task { await calls.start(chat: chat, video: true) } } label: { Image(systemName: "video") }
                    .disabled(calls.inCall)
                Button { Task { await calls.start(chat: chat, video: false) } } label: { Image(systemName: "phone") }
                    .disabled(calls.inCall)
            }
        }
    }

    /// Text the agent profile asked for ("Change instructions"), put in the composer once.
    private func takeDraft() {
        if let d = store.pendingDraft.removeValue(forKey: chatId) { draft = d; replyTo = nil; editing = nil }
    }

    private func needsDay(_ m: Message, _ prev: Message?) -> Bool {
        guard let prev else { return true }
        guard let a = Fmt.date(prev.createdAt), let b = Fmt.date(m.createdAt) else { return false }
        return !Calendar.current.isDate(a, inSameDayAs: b)
    }

    private func sameRun(_ a: Message, _ b: Message) -> Bool {
        guard a.senderId == b.senderId, a.kind != "system", b.kind != "system", let x = Fmt.date(a.createdAt), let y = Fmt.date(b.createdAt) else { return false }
        return y.timeIntervalSince(x) < 300 && Calendar.current.isDate(x, inSameDayAs: y)
    }

    private func older(_ proxy: ScrollViewProxy) async {
        guard !loadingOlder else { return }
        loadingOlder = true
        let anchor = list.first?.id
        await store.loadOlder(chatId)
        if let anchor { proxy.scrollTo(anchor, anchor: .top) }
        loadingOlder = false
    }

    private func flash(_ id: String) {
        withAnimation { jump = id }
        Task { try? await Task.sleep(for: .seconds(1.4)); withAnimation { if jump == id { jump = nil } } }
    }

    private func open(_ m: Message) {
        guard let media = m.media else { return }
        switch m.kind {
        case "image", "video": viewer = m
        case "audio": break
        default:
            guard let url = Fmt.resolve(media.downloadUrl.isEmpty ? media.url : media.downloadUrl, base: store.server) else { return }
            Task {
                do { preview = try await store.api.download(url, filename: media.filename) } catch {
                    store.flash(error)
                    await store.loadMessages(chatId)   // signed links expire; refresh them
                }
            }
        }
    }
}

struct DaySeparator: View {
    @Environment(Look.self) private var look
    let date: Date
    var body: some View {
        Text(Fmt.dayLabel(date))
            .font(.caption.weight(.semibold)).foregroundStyle(C.muted)
            .padding(.horizontal, 10).padding(.vertical, 4)
            .background(look.p.surface, in: Capsule())
            .overlay(Capsule().stroke(look.p.border))
            .padding(.vertical, 10)
    }
}

struct PinnedBar: View {
    @Environment(Look.self) private var look
    let message: Message
    let onTap: () -> Void
    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 10) {
                Rectangle().fill(C.accent).frame(width: 3, height: 30).clipShape(Capsule())
                VStack(alignment: .leading, spacing: 1) {
                    Text("Pinned message").font(.caption.weight(.semibold)).foregroundStyle(C.accent)
                    Text(Fmt.preview(message)).font(.subheadline).foregroundStyle(C.text).lineLimit(1)
                }
                Spacer()
                Image(systemName: "pin.fill").foregroundStyle(C.muted).rotationEffect(.degrees(45))
            }
            .padding(.horizontal, 14).padding(.vertical, 8)
            .background(look.p.surface)
            .overlay(alignment: .bottom) { Rectangle().fill(look.p.border).frame(height: 1) }
        }
        .buttonStyle(.plain)
    }
}

struct TypingBubble: View {
    @Environment(Look.self) private var look
    let names: [String]
    @State private var phase = 0.0
    var body: some View {
        HStack {
            HStack(spacing: 6) {
                if !names.isEmpty { Text(names.joined(separator: ", ")).font(.caption).foregroundStyle(C.muted) }
                HStack(spacing: 4) {
                    ForEach(0..<3) { i in
                        Circle().fill(C.muted).frame(width: 6, height: 6)
                            .opacity(0.35 + 0.65 * max(0, sin(phase + Double(i) * 0.9)))
                    }
                }
            }
            .padding(.horizontal, 12).padding(.vertical, 10)
            .background(look.p.bubbleOther, in: RoundedRectangle(cornerRadius: 12))
            Spacer()
        }
        .padding(.top, 4)
        .onAppear { withAnimation(.linear(duration: 1.2).repeatForever(autoreverses: false)) { phase = .pi * 2 } }
    }
}

// MARK: - Message row

struct MessageRow: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    let message: Message
    let chat: Chat?
    let grouped: Bool
    let onReply: () -> Void
    let onActions: () -> Void
    let onOpen: () -> Void
    let onJump: (String) -> Void
    @State private var drag: CGFloat = 0

    private var mine: Bool { message.senderId == store.myId }

    var body: some View {
        if message.note && !message.deletedForAll {
            NoteRow(message: message)
        } else if message.kind == "system" {
            Text(message.body).font(.caption).foregroundStyle(C.muted).multilineTextAlignment(.center)
                .padding(.horizontal, 12).padding(.vertical, 6)
                .background(look.p.surface, in: Capsule()).padding(.vertical, 6)
        } else {
            HStack(alignment: .bottom, spacing: 6) {
                if mine { Spacer(minLength: 48) }
                if !mine && chat?.isGroup == true {
                    if grouped { Color.clear.frame(width: 28, height: 1) } else {
                        Avatar(id: message.senderId, name: message.senderName, url: message.senderAvatarUrl, size: 28)
                    }
                }
                VStack(alignment: mine ? .trailing : .leading, spacing: 3) {
                    bubble
                        .onTapGesture(count: 1) { if message.media != nil { onOpen() } else if message.failed { store.retry(message) } }
                        .onLongPressGesture(minimumDuration: 0.35) { UIImpactFeedbackGenerator(style: .medium).impactOccurred(); onActions() }
                    if !message.reactions.isEmpty { reactions }
                    if message.failed {
                        HStack(spacing: 10) {
                            Text("Not sent").foregroundStyle(C.danger)
                            if message.kind == "text" || message.kind == "sticker" { Button("Retry") { store.retry(message) } }
                            Button("Remove") { store.discard(message) }
                        }.font(.caption)
                    }
                }
                if !mine { Spacer(minLength: 48) }
            }
            .padding(.top, grouped ? 1 : 6)
            .offset(x: drag)
            .simultaneousGesture(
                DragGesture(minimumDistance: 20)
                    .onChanged { v in if abs(v.translation.width) > abs(v.translation.height), v.translation.width > 0 { drag = min(v.translation.width, 70) } }
                    .onEnded { _ in
                        if drag > 55 { UIImpactFeedbackGenerator(style: .light).impactOccurred(); onReply() }
                        withAnimation(.snappy) { drag = 0 }
                    }
            )
        }
    }

    @ViewBuilder private var bubble: some View {
        if message.deletedForAll {
            Label("This message was deleted", systemImage: "nosign").font(.subheadline.italic()).foregroundStyle(C.muted)
                .padding(look.bubblePad)
                .background(bubbleShape.fill(mine ? look.p.bubbleOwn : look.p.bubbleOther))
        } else if message.kind == "sticker" {
            VStack(alignment: mine ? .trailing : .leading, spacing: 2) {
                if let r = message.replyTo { ReplyQuote(reply: r).onTapGesture { onJump(r.id) } }
                StickerImage(sticker: message.sticker).frame(width: 128, height: 128)
                meta.padding(.horizontal, 6).padding(.vertical, 2).background(.black.opacity(0.35), in: Capsule())
            }
        } else {
            VStack(alignment: .leading, spacing: 5) {
                if chat?.isGroup == true && !mine && !grouped {
                    Text(message.senderName).font(.caption.weight(.semibold))
                        .foregroundStyle(C.avatars[Fmt.colorIndex(message.senderId, count: C.avatars.count)].mix(with: .white, by: 0.35))
                }
                if message.forwarded {
                    Label("Forwarded", systemImage: "arrowshape.turn.up.right").font(.caption.italic()).foregroundStyle(C.muted)
                }
                if let r = message.replyTo { ReplyQuote(reply: r).onTapGesture { onJump(r.id) } }
                content
                meta.frame(maxWidth: .infinity, alignment: .trailing)
            }
            .padding(message.kind == "image" || message.kind == "video" ? EdgeInsets(top: 4, leading: 4, bottom: 6, trailing: 4) : look.bubblePad)
            .background(bubbleShape.fill(mine ? look.p.bubbleOwn : look.p.bubbleOther))
            .overlay(bubbleShape.stroke(mine ? look.p.bubbleOwnBorder : look.p.border, lineWidth: 1))
            .frame(maxWidth: 520, alignment: mine ? .trailing : .leading)
        }
    }

    private var bubbleShape: some Shape { RoundedRectangle(cornerRadius: 12, style: .continuous) }

    @ViewBuilder private var content: some View {
        let media = message.media
        switch message.kind {
        case "image":
            if let media {
                RemoteImage(path: media.url, key: "img:\(media.id)")
                    .frame(width: 250, height: imageHeight(media))
                    .clipShape(RoundedRectangle(cornerRadius: 9))
                caption
            }
        case "video":
            if let media {
                ZStack {
                    RoundedRectangle(cornerRadius: 9).fill(Color.black.opacity(0.5))
                    Image(systemName: "play.circle.fill").font(.system(size: 46)).foregroundStyle(.white.opacity(0.9))
                    VStack { Spacer(); HStack { Text(media.filename).lineLimit(1); Spacer(); Text(Fmt.bytes(media.sizeBytes)) }.font(.caption2).foregroundStyle(.white.opacity(0.8)).padding(8) }
                }
                .frame(width: 250, height: 160)
                caption
            }
        case "audio":
            if let media { VoiceNoteView(message: message, media: media) }
        case "pdf", "file":
            if let media {
                HStack(spacing: 10) {
                    Image(systemName: message.kind == "pdf" ? "doc.richtext.fill" : "doc.fill").font(.title2)
                        .foregroundStyle(message.kind == "pdf" ? C.danger : C.accent)
                        .frame(width: 40, height: 46).background(Color.white.opacity(0.06), in: RoundedRectangle(cornerRadius: 6))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(media.filename).font(.subheadline.weight(.medium)).foregroundStyle(C.text).lineLimit(2)
                        Text("\(Fmt.bytes(media.sizeBytes)) · \(message.kind == "pdf" ? "PDF" : (media.filename.split(separator: ".").last.map { $0.uppercased() } ?? "File"))")
                            .font(.caption).foregroundStyle(C.muted)
                    }
                    Spacer(minLength: 0)
                    Image(systemName: "arrow.down.circle").foregroundStyle(C.muted)
                }
                .frame(minWidth: 220, maxWidth: 280)
                caption
            } else if message.pending {
                HStack { ProgressView().tint(C.muted); Text(message.body).font(.subheadline).foregroundStyle(C.muted) }
            }
        default:
            if let card = message.card {
                CardView(message: message, card: card, chat: chat)
            } else {
                Text(linkified(message.body)).font(look.bodyFont).foregroundStyle(C.text).textSelection(.enabled)
            }
        }
        if media == nil && message.pending && ["image", "video", "audio"].contains(message.kind) {
            HStack(spacing: 8) { ProgressView().tint(C.muted); Text("Uploading…").font(.subheadline).foregroundStyle(C.muted) }
                .frame(minWidth: 160)
        }
    }

    @ViewBuilder private var caption: some View {
        if let media = message.media, !message.body.isEmpty, message.body != media.filename {
            Text(linkified(message.body)).font(look.bodyFont).foregroundStyle(C.text).padding(.horizontal, message.kind == "image" || message.kind == "video" ? 6 : 0)
        }
    }

    private func imageHeight(_ m: MediaRef) -> CGFloat {
        guard let w = m.width, let h = m.height, w > 0 else { return 190 }
        return min(340, max(120, 250 * CGFloat(h) / CGFloat(w)))
    }

    private var meta: some View {
        HStack(spacing: 4) {
            if message.starred { Image(systemName: "star.fill").font(.system(size: 9)) }
            if message.pinned { Image(systemName: "pin.fill").font(.system(size: 9)) }
            if message.editedAt != nil { Text("edited") }
            if message.expiresAt != nil { Image(systemName: "timer").font(.system(size: 9)) }
            Text(Fmt.date(message.createdAt).map(Fmt.time) ?? "")
            if mine { Ticks(message: message, size: 11) }
        }
        .font(.system(size: 11)).foregroundStyle(C.muted)
        .padding(.horizontal, message.kind == "image" || message.kind == "video" ? 6 : 0)
    }

    private var reactions: some View {
        HStack(spacing: 4) {
            ForEach(message.reactions, id: \.emoji) { r in
                let me = r.userIds.contains(store.myId)
                Button { Task { await store.react(message, r.emoji) } } label: {
                    HStack(spacing: 3) {
                        Text(r.emoji).font(.system(size: 14))
                        if r.userIds.count > 1 { Text("\(r.userIds.count)").font(.caption2.weight(.semibold)).foregroundStyle(me ? C.accent : C.muted) }
                    }
                    .padding(.horizontal, 7).padding(.vertical, 3)
                    .background(me ? C.accentSoft : look.p.surface, in: Capsule())
                    .overlay(Capsule().stroke(me ? C.accent.opacity(0.6) : look.p.border))
                }
                .buttonStyle(.plain)
            }
        }
        .offset(y: -6)
    }

    private func linkified(_ s: String) -> AttributedString {
        var a = AttributedString(s)
        guard let det = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue) else { return a }
        for m in det.matches(in: s, range: NSRange(s.startIndex..., in: s)) {
            guard let url = m.url, let r = Range(m.range, in: s), let lo = AttributedString.Index(r.lowerBound, within: a),
                  let hi = AttributedString.Index(r.upperBound, within: a) else { continue }
            a[lo..<hi].link = url
            a[lo..<hi].foregroundColor = C.accent
            a[lo..<hi].underlineStyle = .single
        }
        return a
    }
}

struct ReplyQuote: View {
    @Environment(Look.self) private var look
    let reply: ReplyRef
    var body: some View {
        HStack(spacing: 8) {
            Rectangle().fill(C.accent).frame(width: 3).clipShape(Capsule())
            VStack(alignment: .leading, spacing: 1) {
                Text(reply.senderName).font(.caption.weight(.semibold)).foregroundStyle(C.accent)
                Text(replyText).font(.caption).foregroundStyle(C.muted).lineLimit(2)
            }
            Spacer(minLength: 0)
        }
        .padding(6)
        .frame(minWidth: 160)
        .background(Color.black.opacity(0.18), in: RoundedRectangle(cornerRadius: 7))
        .fixedSize(horizontal: false, vertical: true)
    }
    private var replyText: String {
        switch reply.kind {
        case "image": "📷 Photo"
        case "video": "🎬 Video"
        case "audio": "🎤 Voice note"
        case "pdf": "📄 PDF"
        case "file": "📎 File"
        case "sticker": "Sticker"
        default: reply.body
        }
    }
}

struct StickerImage: View {
    let sticker: Sticker?
    var body: some View {
        if let s = sticker, !s.url.isEmpty {
            RemoteImage(path: s.url, key: "stk:\(s.id)", mode: .fit).background(Color.clear)
        } else {
            Text(sticker?.emoji ?? "🏷️").font(.system(size: 64))
        }
    }
}

struct VoiceNoteView: View {
    @Environment(Store.self) private var store
    let message: Message
    let media: MediaRef
    private var player: AudioPlayback { AudioPlayback.shared }

    var body: some View {
        let on = player.playing == message.id
        HStack(spacing: 10) {
            Button {
                if let url = Fmt.resolve(media.url, base: store.server) { player.toggle(id: message.id, url: url) }
            } label: {
                Image(systemName: on ? "pause.fill" : "play.fill").font(.system(size: 15, weight: .bold))
                    .foregroundStyle(C.accentInk).frame(width: 36, height: 36).background(C.accent, in: Circle())
            }
            .buttonStyle(.plain)
            VStack(alignment: .leading, spacing: 5) {
                Waveform(seed: media.id, progress: on ? player.progress : 0).frame(height: 22)
                Text(on && player.duration > 0 ? Fmt.duration(Int(player.duration * player.progress)) : (media.durationMs.map { Fmt.duration($0 / 1000) } ?? "Voice note"))
                    .font(.caption2).foregroundStyle(C.muted).monospacedDigit()
            }
        }
        .frame(width: 220)
    }
}

/// Bars derived from the media id (no waveform data on the server), filled up to the play position.
struct Waveform: View {
    let seed: String
    let progress: Double
    var body: some View {
        GeometryReader { g in
            let n = 28
            let w = g.size.width / CGFloat(n)
            HStack(alignment: .center, spacing: w * 0.35) {
                ForEach(0..<n, id: \.self) { i in
                    let h = 0.25 + 0.75 * Double(Fmt.colorIndex(seed + "\(i)", count: 100)) / 100
                    Capsule().fill(Double(i) / Double(n) < progress ? C.accent : C.muted.opacity(0.55))
                        .frame(width: w * 0.65, height: g.size.height * h)
                }
            }
            .frame(maxHeight: .infinity)
        }
    }
}

// MARK: - Actions

struct MessageActions: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(\.dismiss) private var dismiss
    let message: Message
    let chat: Chat?
    let onReply: () -> Void
    let onEdit: () -> Void
    let onForward: () -> Void
    @State private var more = false
    @State private var confirmDelete = false

    static let quick = ["👍", "❤️", "😂", "😮", "😢", "🙏"]
    static let all = ["👍", "❤️", "😂", "😮", "😢", "🙏", "🔥", "🎉", "👏", "😍", "🤔", "😅", "👀", "💯", "✅", "❌", "😎", "🥳", "😴", "🤝", "💪", "🙌", "😬", "🤯", "☕", "🍕", "🚀", "⭐", "💡", "📌"]

    private var mine: Bool { message.senderId == store.myId }

    var body: some View {
        NavigationStack {
            List {
                if !message.deletedForAll && !message.pending {
                    Section {
                        LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: more ? 6 : 7), spacing: 10) {
                            ForEach(more ? Self.all : Self.quick, id: \.self) { e in
                                Button { Task { await store.react(message, e) }; dismiss() } label: {
                                    Text(e).font(.system(size: 28)).frame(maxWidth: .infinity, minHeight: 40)
                                        .background(message.reactions.first { $0.emoji == e }?.userIds.contains(store.myId) == true ? C.accentSoft : .clear, in: Circle())
                                }.buttonStyle(.plain)
                            }
                            if !more {
                                Button { withAnimation { more = true } } label: {
                                    Image(systemName: "plus").font(.title3).foregroundStyle(C.muted).frame(maxWidth: .infinity, minHeight: 40)
                                        .background(look.p.elevated, in: Circle())
                                }.buttonStyle(.plain)
                            }
                        }
                        .padding(.vertical, 4)
                    }
                    .rowBackground(look)
                }
                Section {
                    if !message.deletedForAll && !message.pending {
                        action("Reply", "arrowshape.turn.up.left") { onReply() }
                        if !message.body.isEmpty && message.kind == "text" {
                            action("Copy", "doc.on.doc") { UIPasteboard.general.string = message.body; store.show("Copied") }
                        }
                        if mine && message.kind == "text" { action("Edit", "pencil") { onEdit() } }
                        action("Forward", "arrowshape.turn.up.right") { onForward() }
                        action(message.pinned ? "Unpin" : "Pin", "pin") { Task { await store.pin(message, !message.pinned) } }
                        action(message.starred ? "Unstar" : "Star", "star") { Task { await store.star(message, !message.starred) } }
                    }
                    Button(role: .destructive) { confirmDelete = true } label: { Label("Delete", systemImage: "trash").foregroundStyle(C.danger) }
                }
                .rowBackground(look)
                Section {
                    LabeledContent("Sent", value: Fmt.date(message.createdAt)?.formatted(date: .abbreviated, time: .shortened) ?? "")
                    if let e = message.editedAt, let d = Fmt.date(e) { LabeledContent("Edited", value: d.formatted(date: .abbreviated, time: .shortened)) }
                    if mine { LabeledContent("Status", value: message.status.capitalized) }
                }
                .font(.footnote).foregroundStyle(C.muted).rowBackground(look)
            }
            .themedList(look)
            .navigationTitle(Fmt.preview(message)).navigationBarTitleDisplayMode(.inline)
            .confirmationDialog("Delete message?", isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("Delete for me", role: .destructive) { Task { await store.delete(message, everyone: false) }; dismiss() }
                if mine && !message.deletedForAll { Button("Delete for everyone", role: .destructive) { Task { await store.delete(message, everyone: true) }; dismiss() } }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    private func action(_ title: String, _ icon: String, _ run: @escaping () -> Void) -> some View {
        Button { dismiss(); run() } label: { Label(title, systemImage: icon).foregroundStyle(C.text) }
    }
}

struct ForwardSheet: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(\.dismiss) private var dismiss
    let message: Message
    @State private var picked: Set<String> = []

    var body: some View {
        NavigationStack {
            List(store.chats) { c in
                Button { if picked.contains(c.id) { picked.remove(c.id) } else { picked.insert(c.id) } } label: {
                    HStack(spacing: 12) {
                        let o = c.other(store.myId)
                        Avatar(id: o?.userId ?? c.id, name: store.title(c), url: c.avatarUrl ?? o?.avatarUrl, size: 38, group: c.isGroup)
                        Text(store.title(c)).foregroundStyle(C.text)
                        Spacer()
                        Image(systemName: picked.contains(c.id) ? "checkmark.circle.fill" : "circle").foregroundStyle(picked.contains(c.id) ? C.accent : C.muted)
                    }
                }
                .rowBackground(look)
            }
            .themedList(look)
            .navigationTitle("Forward to").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Send") { let ids = Array(picked); Task { await store.forward(message, to: ids) }; dismiss() }.disabled(picked.isEmpty)
                }
            }
        }
    }
}

// MARK: - Viewer

struct MediaViewer: View {
    @Environment(Store.self) private var store
    @Environment(\.dismiss) private var dismiss
    let message: Message
    @State private var scale: CGFloat = 1
    @State private var last: CGFloat = 1
    @State private var player: AVPlayer?
    @State private var shareURL: URL?

    var body: some View {
        ZStack(alignment: .top) {
            Color.black.ignoresSafeArea()
            if let media = message.media {
                if message.kind == "video" {
                    if let player { VideoPlayer(player: player).ignoresSafeArea() }
                } else {
                    RemoteImage(path: media.url, key: "img:\(media.id)", mode: .fit)
                        .scaleEffect(scale)
                        .gesture(MagnifyGesture().onChanged { scale = max(1, last * $0.magnification) }.onEnded { _ in last = scale })
                        .onTapGesture(count: 2) { withAnimation { scale = scale > 1 ? 1 : 2.5; last = scale } }
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
            HStack {
                Button { dismiss() } label: { Image(systemName: "xmark").font(.title3.weight(.semibold)).padding(12).background(.black.opacity(0.5), in: Circle()) }
                VStack(alignment: .leading) {
                    Text(message.senderName).font(.headline)
                    Text(Fmt.date(message.createdAt)?.formatted(date: .abbreviated, time: .shortened) ?? "").font(.caption).foregroundStyle(.white.opacity(0.7))
                }
                Spacer()
                if let shareURL {
                    ShareLink(item: shareURL) { Image(systemName: "square.and.arrow.up").font(.title3).padding(12).background(.black.opacity(0.5), in: Circle()) }
                }
            }
            .foregroundStyle(.white)
            .padding()
        }
        .task {
            guard let media = message.media, let url = Fmt.resolve(media.url, base: store.server) else { return }
            if message.kind == "video" { player = AVPlayer(url: url); player?.play() }
            if let d = Fmt.resolve(media.downloadUrl, base: store.server) { shareURL = try? await store.api.download(d, filename: media.filename) }
        }
        .onDisappear { player?.pause() }
    }
}
