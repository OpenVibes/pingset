import Foundation
import SwiftUI

/// Pure helpers (unit tested in PingsetTests).
enum Fmt {
    /// What the user typed → the server's base URL: `http://` added when no scheme, path and trailing slashes dropped.
    static func normalizeServer(_ raw: String) -> URL? {
        var s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return nil }
        if !s.lowercased().hasPrefix("http://") && !s.lowercased().hasPrefix("https://") { s = "http://" + s }
        guard var c = URLComponents(string: s), let host = c.host, !host.isEmpty else { return nil }
        c.path = ""; c.query = nil; c.fragment = nil
        c.scheme = c.scheme?.lowercased()
        return c.url
    }

    /// `ws://host:port/api/v1/ws?token=…` for an http(s) base URL.
    static func socketURL(base: URL, token: String) -> URL? {
        guard var c = URLComponents(url: base, resolvingAgainstBaseURL: false) else { return nil }
        c.scheme = c.scheme == "https" ? "wss" : "ws"
        c.path = "/api/v1/ws"
        c.queryItems = [URLQueryItem(name: "token", value: token)]
        return c.url
    }

    /// A media or avatar URL from the server (relative path or absolute) resolved against the base.
    static func resolve(_ path: String?, base: URL?) -> URL? {
        guard let path, !path.isEmpty else { return nil }
        if path.hasPrefix("http://") || path.hasPrefix("https://") { return URL(string: path) }
        guard let base else { return nil }
        return URL(string: path, relativeTo: base)?.absoluteURL
    }

    // MARK: Dates

    private static let isoFrac: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return f
    }()
    private static let iso: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter(); f.formatOptions = [.withInternetDateTime]; return f
    }()

    /// Server timestamps look like `2026-12-12T20:10:15.881537Z` (microseconds).
    static func date(_ s: String?) -> Date? {
        guard var s, !s.isEmpty else { return nil }
        if let dot = s.firstIndex(of: ".") {
            // Keep at most 3 fractional digits so ISO8601DateFormatter accepts it.
            let afterDot = s.index(after: dot)
            let tzStart = s[afterDot...].firstIndex(where: { !$0.isNumber }) ?? s.endIndex
            let digits = s[afterDot..<tzStart]
            s = String(s[..<afterDot]) + String(digits.prefix(3)) + String(s[tzStart...])
        }
        if !s.hasSuffix("Z") && !s.contains("+") && s.count <= 23 { s += "Z" }
        return isoFrac.date(from: s) ?? iso.date(from: s)
    }

    static func time(_ d: Date) -> String { d.formatted(date: .omitted, time: .shortened) }

    /// Chat-list time: "14:05" today, "Yesterday", weekday within a week, else a short date.
    static func listTime(_ s: String?, now: Date = .now, cal: Calendar = .current) -> String {
        guard let d = date(s) else { return "" }
        if cal.isDate(d, inSameDayAs: now) { return time(d) }
        if let y = cal.date(byAdding: .day, value: -1, to: now), cal.isDate(d, inSameDayAs: y) { return "Yesterday" }
        if let days = cal.dateComponents([.day], from: cal.startOfDay(for: d), to: cal.startOfDay(for: now)).day, days < 7, days > 0 {
            return d.formatted(.dateTime.weekday(.wide))
        }
        return d.formatted(.dateTime.day().month(.abbreviated).year(.twoDigits))
    }

    /// Day separator in a chat: "Today", "Yesterday", weekday, or a full date.
    static func dayLabel(_ d: Date, now: Date = .now, cal: Calendar = .current) -> String {
        if cal.isDate(d, inSameDayAs: now) { return "Today" }
        if let y = cal.date(byAdding: .day, value: -1, to: now), cal.isDate(d, inSameDayAs: y) { return "Yesterday" }
        if let days = cal.dateComponents([.day], from: cal.startOfDay(for: d), to: cal.startOfDay(for: now)).day, days < 7, days > 0 {
            return d.formatted(.dateTime.weekday(.wide))
        }
        return d.formatted(.dateTime.day().month(.wide).year())
    }

    static func lastSeen(_ s: String?, now: Date = .now) -> String {
        guard let d = date(s) else { return "offline" }
        let mins = Int(now.timeIntervalSince(d) / 60)
        if mins < 1 { return "last seen just now" }
        if mins < 60 { return "last seen \(mins) min ago" }
        if Calendar.current.isDate(d, inSameDayAs: now) { return "last seen today at \(time(d))" }
        let day = listTime(s, now: now)
        return day == "Yesterday" ? "last seen yesterday at \(time(d))" : "last seen \(day)"
    }

    static func duration(_ seconds: Int) -> String {
        let h = seconds / 3600, m = (seconds % 3600) / 60, s = seconds % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s) : String(format: "%d:%02d", m, s)
    }

    static func bytes(_ n: Int) -> String {
        ByteCountFormatter.string(fromByteCount: Int64(n), countStyle: .file)
    }

    // MARK: Text

    /// One-line preview of a message for the chat list and notifications.
    static func preview(_ m: Message?, me: String? = nil, group: Bool = false) -> String {
        guard let m else { return "" }
        if m.deletedForAll { return "This message was deleted" }
        var text: String
        switch m.kind {
        case "image": text = "📷 " + (m.body.isEmpty ? "Photo" : m.body)
        case "video": text = "🎬 " + (m.body.isEmpty ? "Video" : m.body)
        case "audio": text = "🎤 Voice note"
        case "pdf": text = "📄 " + (m.media?.filename ?? "PDF")
        case "file": text = "📎 " + (m.media?.filename ?? "File")
        case "sticker": text = (m.sticker?.emoji.isEmpty == false ? m.sticker!.emoji : "🏷️") + " Sticker"
        case "call": text = "📞 " + (m.body.isEmpty ? "Call" : m.body)
        default: text = m.body
        }
        if let card = m.card { text = card.title.isEmpty ? (card.text.isEmpty ? "Card" : card.text) : card.title }
        if m.kind == "system" { return text }
        if let me, m.senderId == me { return "You: " + text }
        if group, !m.senderName.isEmpty { return m.senderName.split(separator: " ").first.map(String.init)! + ": " + text }
        return text
    }

    static func initials(_ name: String) -> String {
        let parts = name.split(whereSeparator: { $0 == " " || $0 == "." || $0 == "_" }).prefix(2)
        let s = parts.compactMap { $0.first }.map { String($0) }.joined().uppercased()
        return s.isEmpty ? "?" : s
    }

    /// Stable index into the avatar palette for an id.
    static func colorIndex(_ id: String, count: Int) -> Int {
        var h: UInt32 = 2166136261
        for b in id.utf8 { h = (h ^ UInt32(b)) &* 16777619 }
        return Int(h % UInt32(max(count, 1)))
    }

    /// Who sends the WebRTC offer when a new participant joins: the lower user id (same rule as webrtc.js).
    static func shouldOffer(me: String, them: String) -> Bool { me < them }

    static let disappearingOptions: [(Int, String)] = [(0, "Off"), (3600, "1 hour"), (86400, "24 hours"), (604800, "7 days"), (7776000, "90 days")]
    static func disappearingLabel(_ s: Int) -> String { disappearingOptions.first { $0.0 == s }?.1 ?? "\(s / 3600) h" }
}
