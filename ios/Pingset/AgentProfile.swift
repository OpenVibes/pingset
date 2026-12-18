import Foundation

/// An agent's profile (`GET /agents/{id}/profile`). The bot decides its shape; the PingBuddy shape
/// (CONTRACT §10, "Agent actions") is shown section by section, anything else as a key/value list.
/// Parsed from plain JSON (no key conversion), so the bot's own keys stay as they are.
struct AgentProfile: Equatable {
    struct Schedule: Equatable, Hashable { var title: String; var text: String; var nextRunAt: String? }
    struct Change: Equatable, Hashable { var commit: String; var subject: String; var at: String?; var files: [String] }

    var isPingBuddy = false
    var name = ""
    var role = ""
    var instructions = ""
    var memory: String?
    var skills: [String] = []
    var runsOn: [(String, String)] = []
    var schedules: [Schedule] = []
    var history: [Change] = []
    var updatedAt: String?
    /// Other shapes: key and a readable value (strings as they are, anything else as JSON).
    var plain: [(String, String)] = []
    var status: AgentStatus?

    var isEmpty: Bool {
        isPingBuddy ? instructions.isEmpty && memory == nil && skills.isEmpty && runsOn.isEmpty && schedules.isEmpty && history.isEmpty : plain.isEmpty
    }

    /// The "- " lines of the memory, one fact each.
    var facts: [String] {
        guard let memory else { return [] }
        return memory.split(separator: "\n", omittingEmptySubsequences: true).compactMap { raw in
            let line = raw.trimmingCharacters(in: .whitespaces)
            guard line.hasPrefix("- ") || line.hasPrefix("* ") else { return nil }
            let fact = line.dropFirst(2).trimmingCharacters(in: .whitespaces)
            return fact.isEmpty ? nil : fact
        }
    }

    static func == (a: AgentProfile, b: AgentProfile) -> Bool {
        a.isPingBuddy == b.isPingBuddy && a.name == b.name && a.role == b.role && a.instructions == b.instructions && a.memory == b.memory
            && a.skills == b.skills && a.runsOn.map { "\($0.0)=\($0.1)" } == b.runsOn.map { "\($0.0)=\($0.1)" } && a.schedules == b.schedules
            && a.history == b.history && a.updatedAt == b.updatedAt && a.plain.map { "\($0.0)=\($0.1)" } == b.plain.map { "\($0.0)=\($0.1)" }
            && a.status == b.status
    }

    /// `envelope` is the whole reply: `{ profile, status }`.
    static func parse(_ envelope: [String: Any]) -> AgentProfile {
        var out = AgentProfile()
        if let s = envelope["status"] as? [String: Any], let d = try? JSONSerialization.data(withJSONObject: s) {
            out.status = try? JSONDecoder.pingset.decode(AgentStatus.self, from: d)
        }
        let p = envelope["profile"] as? [String: Any] ?? [:]
        out.isPingBuddy = p["instructions"] is String || p["memory"] is String
        guard out.isPingBuddy else {
            out.plain = p.keys.sorted().map { k in (k, readable(p[k])) }
            return out
        }
        out.name = p["name"] as? String ?? ""
        out.role = p["role"] as? String ?? ""
        out.instructions = (p["instructions"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        out.memory = p["memory"] as? String
        out.skills = (p["skills"] as? [Any] ?? []).compactMap { $0 as? String }
        if let r = p["runs_on"] as? [String: Any] {
            for k in ["agent", "model", "effort", "folder"] {
                if let v = r[k], !(v is NSNull) {
                    let s = readable(v)
                    if !s.isEmpty { out.runsOn.append((k.prefix(1).uppercased() + k.dropFirst(), s)) }
                }
            }
        }
        out.schedules = (p["schedules"] as? [Any] ?? []).compactMap { $0 as? [String: Any] }.map {
            Schedule(title: $0["title"] as? String ?? "Schedule", text: $0["schedule_text"] as? String ?? "", nextRunAt: $0["next_run_at"] as? String)
        }
        out.history = (p["history"] as? [Any] ?? []).compactMap { $0 as? [String: Any] }.map {
            Change(commit: $0["commit"] as? String ?? "", subject: $0["subject"] as? String ?? "", at: $0["at"] as? String,
                   files: ($0["files"] as? [Any] ?? []).compactMap { $0 as? String })
        }
        out.updatedAt = p["updated_at"] as? String
        return out
    }

    static func readable(_ v: Any?) -> String {
        switch v {
        case nil, is NSNull: return ""
        case let s as String: return s
        case let n as NSNumber: return CFGetTypeID(n) == CFBooleanGetTypeID() ? (n.boolValue ? "true" : "false") : n.stringValue
        default:
            guard let v, JSONSerialization.isValidJSONObject(v),
                  let d = try? JSONSerialization.data(withJSONObject: v, options: [.prettyPrinted, .sortedKeys]) else { return String(describing: v!) }
            return String(decoding: d, as: UTF8.self)
        }
    }
}
