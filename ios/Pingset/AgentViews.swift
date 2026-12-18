import SwiftUI

// Agents tab, agent profile, the working strip and cards (CONTRACT §10, Pingset Agents step 3).

struct AgentDot: View {
    let state: String
    var size: CGFloat = 8
    var body: some View {
        switch state {
        case "working":
            Circle().fill(C.accent).frame(width: size, height: size)
                .overlay(Circle().stroke(C.accent.opacity(0.25), lineWidth: 3).padding(-2))
        case "needs_you": Circle().fill(C.warning).frame(width: size, height: size)
        case "idle": Circle().fill(Color(hex: 0x525B66)).frame(width: size, height: size)
        default: Circle().stroke(Color(hex: 0x525B66), lineWidth: 1.5).frame(width: size, height: size)
        }
    }
}

struct AgentBadge: View {
    var body: some View {
        Text("AGENT").font(.system(size: 9, weight: .bold)).tracking(0.5)
            .foregroundStyle(C.accent)
            .padding(.horizontal, 5).padding(.vertical, 2)
            .background(C.accentSoft, in: Capsule())
    }
}

struct AgentsView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Bindable private var nav = Nav.shared

    var body: some View {
        List {
            ForEach(store.agents) { a in
                AgentRow(agent: a)
                    .listRowBackground(look.p.bg)
            }
            if store.agents.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "cpu").font(.system(size: 30)).foregroundStyle(C.muted)
                        .frame(width: 64, height: 64).background(look.p.surface, in: Circle())
                    Text("No agents yet").font(.headline).foregroundStyle(C.text)
                    Text("Agents are made in Pingset on the web (Settings → Agents) and run by a program such as PingBuddy.")
                        .font(.subheadline).foregroundStyle(C.muted).multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 48).padding(.horizontal, 24)
                .listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
        }
        .listStyle(.plain)
        .themedList(look)
        .navigationTitle("Agents")
        .refreshable { await store.loadAgents() }
        .task { await store.loadAgents() }
    }
}

struct AgentRow: View {
    @Environment(Store.self) private var store
    let agent: User

    var body: some View {
        let status = store.status(of: agent.id)
        let last = store.directChat(with: agent.id)?.lastMessage
        HStack(alignment: .top, spacing: 12) {
            Button { Task { await store.openAgentChat(agent.id) } } label: {
                HStack(alignment: .top, spacing: 12) {
                    Avatar(id: agent.id, name: agent.displayName, url: agent.avatarUrl, size: 46)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(agent.displayName).font(.body.weight(.semibold)).foregroundStyle(C.text).lineLimit(1)
                        if !agent.about.isEmpty {
                            Text(agent.about).font(.subheadline).foregroundStyle(C.muted).lineLimit(1)
                        }
                        HStack(spacing: 6) {
                            AgentDot(state: status?.state ?? "off")
                            Text(AgentStatus.text(status)).font(.caption)
                                .foregroundStyle(status?.state == "needs_you" ? C.warning : (status?.state == "working" ? C.accent : C.muted))
                                .lineLimit(1)
                        }
                        if let last {
                            HStack(spacing: 6) {
                                Text(Fmt.preview(last, me: store.myId)).lineLimit(1)
                                Spacer(minLength: 4)
                                Text(Fmt.listTime(last.createdAt))
                            }
                            .font(.caption).foregroundStyle(C.muted)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            Button { Nav.shared.agentProfile = agent.id } label: {
                Image(systemName: "info.circle").font(.title3).foregroundStyle(C.accent).frame(width: 36, height: 36)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Agent profile")
        }
        .padding(.vertical, 4)
    }
}

// MARK: - Profile

struct ProfileTarget: Identifiable, Hashable { var id: String }

struct AgentProfileView: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    @Environment(\.dismiss) private var dismiss
    let agentId: String
    @State private var error: String?
    @State private var asked: Set<String> = []
    @State private var undoing: AgentProfile.Change?
    @State private var confirmNew = false

    private var agent: User? { store.agentUser(agentId) }
    private var profile: AgentProfile? { store.profiles[agentId] }

    var body: some View {
        NavigationStack {
            List {
                header.listRowBackground(Color.clear)
                if let p = profile {
                    if p.isPingBuddy { pingBuddy(p) } else { plain(p) }
                    if p.isPingBuddy, let u = p.updatedAt, let d = Fmt.date(u) {
                        Text("Updated \(d.formatted(date: .abbreviated, time: .shortened))")
                            .font(.caption).foregroundStyle(C.muted).frame(maxWidth: .infinity).listRowBackground(Color.clear)
                    }
                } else if let error {
                    Text(error).font(.subheadline).foregroundStyle(C.danger).listRowBackground(Color.clear)
                } else {
                    ProgressView().tint(C.muted).frame(maxWidth: .infinity).listRowBackground(Color.clear)
                }
            }
            .themedList(look)
            .navigationTitle("Agent").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .safeAreaInset(edge: .bottom, spacing: 0) { footer }
            .confirmationDialog(undoing.map { "Undo \"\($0.subject.isEmpty ? String($0.commit.prefix(7)) : $0.subject)\"?" } ?? "",
                                isPresented: Binding(get: { undoing != nil }, set: { if !$0 { undoing = nil } }), titleVisibility: .visible) {
                Button("Undo") {
                    if let c = undoing { Task { await store.agentAction(agentId, "undo", value: c.commit, done: "Asked the agent to undo it") } }
                }
                Button("Cancel", role: .cancel) {}
            }
            .confirmationDialog("Start a new conversation?", isPresented: $confirmNew, titleVisibility: .visible) {
                Button("New conversation") { Task { await store.agentAction(agentId, "new_conversation", done: "Asked for a new conversation") } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("The agent will stop using what was said so far.")
            }
        }
        .task {
            do { try await store.loadProfile(agentId) } catch { self.error = error.localizedDescription }
        }
        .onDisappear { store.profiles[agentId] = nil }
    }

    private var header: some View {
        let p = profile
        let status = p?.status ?? store.status(of: agentId)
        let name = (p?.isPingBuddy == true && !(p?.name.isEmpty ?? true)) ? p!.name : (agent?.displayName ?? "Agent")
        let sub = [p?.isPingBuddy == true ? (p?.role ?? "") : "", AgentStatus.text(status)].filter { !$0.isEmpty }.joined(separator: " · ")
        return VStack(spacing: 8) {
            Avatar(id: agentId, name: agent?.displayName ?? name, url: agent?.avatarUrl, size: 76)
            HStack(spacing: 6) {
                Text(name).font(.title3.weight(.bold)).foregroundStyle(C.text)
                AgentBadge()
            }
            HStack(spacing: 6) {
                AgentDot(state: status?.state ?? "off")
                Text(sub).font(.subheadline).foregroundStyle(C.muted).multilineTextAlignment(.center)
            }
        }
        .frame(maxWidth: .infinity).padding(.vertical, 6)
    }

    @ViewBuilder private func pingBuddy(_ p: AgentProfile) -> some View {
        if !p.instructions.isEmpty {
            Section("Instructions") {
                Text(p.instructions).font(.subheadline).foregroundStyle(C.text).textSelection(.enabled)
            }.rowBackground(look)
        }
        if let memory = p.memory {
            Section("Memory") {
                let facts = p.facts
                if !facts.isEmpty {
                    ForEach(facts, id: \.self) { f in
                        HStack(alignment: .firstTextBaseline, spacing: 10) {
                            Text(f).font(.subheadline).foregroundStyle(C.text).frame(maxWidth: .infinity, alignment: .leading)
                            Button(asked.contains(f) ? "Asked" : "Forget") {
                                asked.insert(f)
                                Task { if !(await store.forget(agentId, f)) { asked.remove(f) } }
                            }
                            .font(.caption.weight(.semibold)).buttonStyle(.bordered).tint(C.muted).disabled(asked.contains(f))
                        }
                    }
                } else if !memory.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    Text(memory).font(.subheadline).foregroundStyle(C.text)
                } else {
                    Text("Nothing remembered yet.").font(.subheadline).foregroundStyle(C.muted)
                }
            }.rowBackground(look)
        }
        if !p.skills.isEmpty {
            Section("Skills") {
                FlowChips(items: p.skills)
            }.rowBackground(look)
        }
        if !p.runsOn.isEmpty {
            Section("Runs on") {
                ForEach(p.runsOn, id: \.0) { k, v in
                    LabeledContent(k) { Text(v).foregroundStyle(C.text).multilineTextAlignment(.trailing) }
                        .font(.subheadline)
                }
            }.rowBackground(look)
        }
        if !p.schedules.isEmpty {
            Section("Schedules") {
                ForEach(p.schedules, id: \.self) { s in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(s.title).font(.subheadline).foregroundStyle(C.text)
                        let next = s.nextRunAt.flatMap(Fmt.date).map { " · Next: \($0.formatted(date: .abbreviated, time: .shortened))" } ?? ""
                        Text(s.text + next).font(.caption).foregroundStyle(C.muted)
                    }
                }
            }.rowBackground(look)
        }
        if !p.history.isEmpty {
            Section("History") {
                ForEach(p.history, id: \.self) { h in
                    HStack(alignment: .firstTextBaseline, spacing: 10) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(h.subject.isEmpty ? h.commit : h.subject).font(.subheadline).foregroundStyle(C.text)
                            Text(historyLine(h)).font(.caption).foregroundStyle(C.muted).lineLimit(2)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        if !h.commit.isEmpty {
                            Button("Undo") { undoing = h }
                                .font(.caption.weight(.semibold)).buttonStyle(.bordered).tint(C.muted)
                        }
                    }
                }
            }.rowBackground(look)
        }
        if p.isEmpty {
            Text("This agent hasn't shared a profile yet.").font(.subheadline).foregroundStyle(C.muted).listRowBackground(Color.clear)
        }
    }

    private func historyLine(_ h: AgentProfile.Change) -> String {
        var parts = [String(h.commit.prefix(7))]
        if let at = h.at, let d = Fmt.date(at) { parts.append(d.formatted(date: .abbreviated, time: .shortened)) }
        if !h.files.isEmpty { parts.append(h.files.joined(separator: ", ")) }
        return parts.joined(separator: " · ")
    }

    @ViewBuilder private func plain(_ p: AgentProfile) -> some View {
        if p.plain.isEmpty {
            Text("This agent hasn't shared a profile yet.").font(.subheadline).foregroundStyle(C.muted).listRowBackground(Color.clear)
        } else {
            Section("Profile") {
                ForEach(p.plain, id: \.0) { k, v in
                    VStack(alignment: .leading, spacing: 3) {
                        Text(k).font(.caption.weight(.semibold)).foregroundStyle(C.muted)
                        Text(v).font(v.hasPrefix("{") || v.hasPrefix("[") ? .caption.monospaced() : .subheadline).foregroundStyle(C.text)
                    }
                }
            }.rowBackground(look)
        }
    }

    private var footer: some View {
        HStack(spacing: 10) {
            Button { confirmNew = true } label: { Text("New conversation").lineLimit(1).minimumScaleFactor(0.75).frame(maxWidth: .infinity) }
                .buttonStyle(.bordered).tint(C.text)
            if profile?.isPingBuddy == true {
                Button {
                    dismiss()
                    Task { await store.openAgentChat(agentId, draft: "Change your instructions: ") }
                } label: { Text("Change instructions").lineLimit(1).minimumScaleFactor(0.75).frame(maxWidth: .infinity) }
                    .buttonStyle(.borderedProminent).tint(C.accent).foregroundStyle(C.accentInk)
            }
        }
        .font(.subheadline.weight(.semibold))
        .controlSize(.large)
        .padding(.horizontal, 16).padding(.vertical, 10)
        .background(look.p.surface)
        .overlay(alignment: .top) { Rectangle().fill(look.p.border).frame(height: 1) }
    }
}

/// Skill chips that wrap onto new lines.
struct FlowChips: View {
    let items: [String]
    var body: some View {
        FlowLayout(spacing: 6) {
            ForEach(items, id: \.self) { s in
                Text(s).font(.caption.weight(.medium)).foregroundStyle(C.accent)
                    .padding(.horizontal, 9).padding(.vertical, 4)
                    .background(C.accentSoft, in: Capsule())
            }
        }
    }
}

struct FlowLayout: Layout {
    var spacing: CGFloat = 6
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, row: CGFloat = 0, widest: CGFloat = 0
        for v in subviews {
            let s = v.sizeThatFits(.unspecified)
            if x > 0 && x + s.width > width { y += row + spacing; x = 0; row = 0 }
            x += s.width + spacing; row = max(row, s.height); widest = max(widest, x - spacing)
        }
        return CGSize(width: min(widest, width), height: y + row)
    }
    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, row: CGFloat = 0
        for v in subviews {
            let s = v.sizeThatFits(.unspecified)
            if x > bounds.minX && x + s.width > bounds.maxX { y += row + spacing; x = bounds.minX; row = 0 }
            v.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(s))
            x += s.width + spacing; row = max(row, s.height)
        }
    }
}

// MARK: - Chat pieces

/// "Reading the logs… [Stop]" under the header while an agent works in this chat.
struct AgentStrip: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    let chat: Chat
    @State private var stopping: Set<String> = []

    var body: some View {
        let working = store.working(in: chat)
        if !working.isEmpty {
            VStack(spacing: 0) {
                ForEach(working, id: \.member.userId) { w in
                    HStack(spacing: 10) {
                        AgentDot(state: "working")
                        Text((chat.isGroup ? "\(w.member.displayName): " : "") + (w.status.line.isEmpty ? "Working…" : w.status.line))
                            .font(.subheadline).foregroundStyle(C.text).lineLimit(1).truncationMode(.tail)
                        Spacer(minLength: 6)
                        Button(stopping.contains(w.member.userId) ? "Stopping…" : "Stop") {
                            let id = w.member.userId
                            stopping.insert(id)
                            Task {
                                await store.agentAction(id, "stop", chatId: chat.id, done: "Asked the agent to stop")
                                stopping.remove(id)
                            }
                        }
                        .font(.caption.weight(.semibold)).buttonStyle(.bordered).tint(C.danger)
                        .disabled(stopping.contains(w.member.userId))
                    }
                    .padding(.horizontal, 14).padding(.vertical, 7)
                }
            }
            .background(look.p.surface)
            .overlay(alignment: .bottom) { Rectangle().fill(look.p.border).frame(height: 1) }
        }
    }
}

/// A card's title, text and buttons inside a message bubble.
struct CardView: View {
    @Environment(Store.self) private var store
    let message: Message
    let card: MessageCard
    let chat: Chat?
    @State private var busy = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if !card.title.isEmpty { Text(card.title).font(.subheadline.weight(.semibold)).foregroundStyle(C.text) }
            if !card.text.isEmpty { Text(card.text).font(.subheadline).foregroundStyle(C.text).textSelection(.enabled) }
            FlowLayout(spacing: 6) {
                ForEach(card.buttons) { b in
                    let chosen = card.pressed?.buttonId == b.id
                    Button {
                        busy = true
                        Task { await store.press(message, b.id); busy = false }
                    } label: {
                        HStack(spacing: 4) {
                            if chosen { Image(systemName: "checkmark").font(.caption2.weight(.bold)) }
                            Text(b.label)
                        }
                        .font(.caption.weight(.semibold))
                        .padding(.horizontal, 11).padding(.vertical, 6)
                        .foregroundStyle(b.style == "primary" ? C.accentInk : (b.style == "danger" ? C.danger : C.text))
                        .background(b.style == "primary" ? C.accent : Color.white.opacity(0.07), in: RoundedRectangle(cornerRadius: 7))
                        .overlay(RoundedRectangle(cornerRadius: 7).stroke(chosen ? C.accent : (b.style == "danger" ? C.danger.opacity(0.5) : Color.white.opacity(0.12)), lineWidth: chosen ? 1.5 : 1))
                    }
                    .buttonStyle(.plain)
                    .allowsHitTesting(!(card.locked || busy || message.pending))
                    .opacity(card.locked && !chosen ? 0.45 : 1)
                }
            }
            .padding(.top, 2)
            if let p = card.pressed {
                let who = p.userId == store.myId ? "You" : (chat?.members.first { $0.userId == p.userId }?.displayName ?? "Someone")
                let label = card.buttons.first { $0.id == p.buttonId }?.label ?? p.buttonId
                Text("\(who) chose \(label)").font(.caption).foregroundStyle(C.muted)
            }
        }
        .frame(minWidth: 200, alignment: .leading)
    }
}

/// A small grey centred info line from an agent.
struct NoteRow: View {
    let message: Message
    var body: some View {
        Text(message.body).font(.caption).foregroundStyle(C.muted).multilineTextAlignment(.center)
            .frame(maxWidth: .infinity).padding(.horizontal, 40).padding(.vertical, 3)
    }
}
