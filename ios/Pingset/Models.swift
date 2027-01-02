import Foundation

// Types of the frozen Pingset contract (CONTRACT.md). Decoded with `.convertFromSnakeCase`;
// every field the server might leave out or send as null has a default, so a newer server
// that adds fields (or an older one that lacks some) never breaks decoding.

protocol DefaultValue { associatedtype Value: Codable & Hashable; static var value: Value { get } }
enum False: DefaultValue { static var value: Bool { false } }
enum Blank: DefaultValue { static var value: String { "" } }
enum Zero: DefaultValue { static var value: Int { 0 } }
enum Empty<E: Codable & Hashable>: DefaultValue { static var value: [E] { [] } }

@propertyWrapper struct D<T: DefaultValue>: Codable, Hashable {
    var wrappedValue: T.Value
    init(wrappedValue: T.Value = T.value) { self.wrappedValue = wrappedValue }
    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        wrappedValue = c.decodeNil() ? T.value : ((try? c.decode(T.Value.self)) ?? T.value)
    }
    func encode(to encoder: Encoder) throws { var c = encoder.singleValueContainer(); try c.encode(wrappedValue) }
}

extension KeyedDecodingContainer {
    func decode<T>(_ type: D<T>.Type, forKey key: Key) throws -> D<T> { try decodeIfPresent(type, forKey: key) ?? D() }
}

struct User: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var email: String
    @D<Blank> var displayName: String
    @D<Blank> var role: String
    @D<Blank> var about: String
    @D<Blank> var status: String
    var avatarUrl: String?
    @D<False> var online: Bool
    var lastSeen: String?
    var createdAt: String?
    @D<False> var isBlocked: Bool
    /// "person" or "agent" (CONTRACT §10); older servers leave it out.
    @D<Blank> var kind: String
    var agent: AgentStatus?
    /// Only on my own account, and only from servers with rights (0.4.0): what an admin switched on.
    var admin: Bool?
    var features: [String]?

    var isAdmin: Bool { role == "owner" || role == "admin" || admin == true }
    /// Older servers don't name features; nothing is hidden there.
    func may(_ feature: String) -> Bool { isAdmin || features == nil || features!.contains(feature) }
    /// An admin hasn't let this account in yet.
    var waiting: Bool { features != nil && status == "waiting" && !may("chat") }
    var isAgent: Bool { kind == "agent" }
}

/// An agent's live status (`user.agent` and the `agent.status` event); the owner also gets `disabled`.
struct AgentStatus: Codable, Hashable {
    @D<Blank> var state: String
    @D<Blank> var line: String
    var chatId: String?
    var updatedAt: String?
    var ownerId: String?
    @D<False> var disabled: Bool

    init(state: String, line: String, chatId: String?, updatedAt: String?) {
        _state = D(wrappedValue: state); _line = D(wrappedValue: line)
        self.chatId = chatId; self.updatedAt = updatedAt; ownerId = nil; _disabled = D(wrappedValue: false)
    }

    static let labels = ["idle": "Idle", "working": "Working", "needs_you": "Needs you", "off": "Off"]
    /// "Working · Reading the logs", like the web's agentStatusText.
    static func text(_ s: AgentStatus?) -> String {
        guard let s else { return "Agent" }
        let label = labels[s.state] ?? "Agent"
        return s.line.isEmpty ? label : "\(label) · \(s.line)"
    }
}

struct Member: Codable, Hashable, Identifiable {
    var userId: String
    @D<Blank> var displayName: String
    @D<Blank> var email: String
    var avatarUrl: String?
    @D<Blank> var role: String
    @D<False> var online: Bool
    var lastSeen: String?
    @D<Blank> var kind: String
    var id: String { userId }
    var isAgent: Bool { kind == "agent" }
}

struct MediaRef: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var filename: String
    @D<Blank> var mimeType: String
    @D<Blank> var category: String
    @D<Zero> var sizeBytes: Int
    var width: Int?
    var height: Int?
    var durationMs: Int?
    @D<Blank> var url: String
    @D<Blank> var downloadUrl: String
    var createdAt: String?
}

struct Sticker: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var packId: String
    @D<Blank> var label: String
    @D<Blank> var emoji: String
    @D<Blank> var url: String
}

struct StickerPack: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var name: String
    @D<False> var builtIn: Bool
    @D<Empty<Sticker>> var stickers: [Sticker]
}

struct ReplyRef: Codable, Hashable {
    var id: String
    @D<Blank> var senderName: String
    @D<Blank> var kind: String
    @D<Blank> var body: String
}

struct Reaction: Codable, Hashable {
    var emoji: String
    @D<Empty<String>> var userIds: [String]
}

struct CardButton: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var label: String
    @D<Blank> var style: String
}

struct CardPress: Codable, Hashable {
    @D<Blank> var buttonId: String
    @D<Blank> var userId: String
    var at: String?
}

/// A card from an agent: text plus up to four buttons (CONTRACT §5, `card`).
struct MessageCard: Codable, Hashable {
    @D<Blank> var title: String
    @D<Blank> var text: String
    @D<Empty<CardButton>> var buttons: [CardButton]
    @D<False> var singleUse: Bool
    var pressed: CardPress?

    var locked: Bool { singleUse && pressed != nil }
}

struct Message: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var chatId: String
    @D<Blank> var senderId: String
    @D<Blank> var senderName: String
    var senderAvatarUrl: String?
    @D<Blank> var kind: String
    @D<Blank> var body: String
    var media: MediaRef?
    var sticker: Sticker?
    var replyTo: ReplyRef?
    @D<False> var forwarded: Bool
    @D<Empty<Reaction>> var reactions: [Reaction]
    @D<False> var pinned: Bool
    @D<False> var starred: Bool
    var editedAt: String?
    @D<False> var deletedForAll: Bool
    @D<Blank> var status: String
    var expiresAt: String?
    @D<Blank> var createdAt: String
    var card: MessageCard?
    /// A small grey info line from an agent.
    @D<False> var note: Bool
    /// Local only: sent by this device and not confirmed by the server yet.
    @D<False> var pending: Bool
    /// Local only: the send failed.
    @D<False> var failed: Bool
}

struct Chat: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var type: String
    @D<Blank> var name: String
    @D<Blank> var description: String
    var avatarUrl: String?
    @D<False> var pinned: Bool
    @D<False> var muted: Bool
    @D<False> var archived: Bool
    @D<Zero> var disappearingSeconds: Int
    @D<Zero> var unreadCount: Int
    var lastMessage: Message?
    @D<Empty<Member>> var members: [Member]
    var updatedAt: String?

    var isGroup: Bool { type == "group" }
    func other(_ me: String?) -> Member? { isGroup ? nil : members.first { $0.userId != me } }
    func role(of user: String?) -> String { members.first { $0.userId == user }?.role ?? "" }
}

struct Call: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var chatId: String
    @D<Blank> var chatName: String
    @D<Blank> var callerId: String
    @D<Blank> var callerName: String
    @D<Blank> var callType: String
    @D<Blank> var status: String
    @D<Empty<String>> var participants: [String]
    var startedAt: String?
    var answeredAt: String?
    var endedAt: String?
    @D<Zero> var durationSeconds: Int

    var isVideo: Bool { callType == "video" }
    var isOver: Bool { ["ended", "declined", "missed"].contains(status) }
}

struct ApiKey: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var name: String
    @D<Blank> var prefix: String
    @D<Blank> var scope: String
    var createdAt: String?
    var lastUsedAt: String?
}

struct NewKey: Codable { var id: String; var key: String; var prefix: String?; var scope: String? }

struct Activity: Codable, Hashable, Identifiable {
    var id: String
    @D<Blank> var actor: String
    @D<Blank> var via: String
    @D<Blank> var action: String
    @D<Blank> var targetType: String
    @D<Blank> var targetId: String
    @D<Blank> var summary: String
    @D<False> var undoable: Bool
    @D<False> var undone: Bool
    var createdAt: String?
}

struct Invite: Codable, Hashable, Identifiable {
    var code: String
    var maxUses: Int?
    var uses: Int?
    var expiresAt: String?
    var createdAt: String?
    var id: String { code }
}

struct ChatUsage: Codable, Hashable, Identifiable {
    var chatId: String
    @D<Blank> var chatName: String
    @D<Zero> var totalBytes: Int
    @D<Zero> var fileCount: Int
    var id: String { chatId }
}

struct Storage: Codable, Hashable {
    @D<Zero> var totalBytes: Int
    var byCategory: [String: Int]?
    @D<Empty<ChatUsage>> var byChat: [ChatUsage]
    @D<Empty<MediaRef>> var largestFiles: [MediaRef]
}

struct Health: Codable { var status: String?; var app: String?; var version: String?; var registrationOpen: Bool? }
struct AuthStatus: Codable { var hasUsers: Bool; var registrationOpen: Bool; var inviteRequired: Bool }
struct AuthResult: Codable { var token: String; var user: User }
/// `GET /auth/state`, from 0.4.0 on.
struct AuthState: Codable { var sso: SsoButton? }
struct SsoButton: Codable { var name: String? }

// Response envelopes.
struct UserEnv: Codable { var user: User }
struct UsersEnv: Codable { var users: [User] }
struct AgentsEnv: Codable { var agents: [User] }
struct ChatEnv: Codable { var chat: Chat }
struct ChatsEnv: Codable { var chats: [Chat] }
struct MessageEnv: Codable { var message: Message }
struct MessagesEnv: Codable { var messages: [Message]; var hasMore: Bool? }
struct MediaEnv: Codable { var media: MediaRef }
struct PacksEnv: Codable { var packs: [StickerPack] }
struct PackEnv: Codable { var pack: StickerPack }
struct StickerEnv: Codable { var sticker: Sticker }
struct CallEnv: Codable { var call: Call }
struct CallsEnv: Codable { var calls: [Call] }
struct KeysEnv: Codable { var keys: [ApiKey] }
struct ActivityEnv: Codable { var items: [Activity] }
struct InvitesEnv: Codable { var invites: [Invite] }
struct ReactionsEnv: Codable { var reactions: [Reaction] }
struct SearchEnv: Codable { var messages: [Message]?; var chats: [Chat]?; var files: [MediaRef]? }
struct SummaryEnv: Codable { var summary: String?; var model: String?; var available: Bool? }
struct PasswordEnv: Codable { var ok: Bool?; var token: String? }
struct IceEnv: Codable { var iceServers: [IceServer]? }
struct IceServer: Codable { var urls: IceUrls; var username: String?; var credential: String? }
struct AdminSettingsEnv: Codable { var openRegistration: Bool? }
struct Ok: Codable { var ok: Bool? }

/// `urls` is a string or a list of strings in RTCIceServer JSON.
enum IceUrls: Codable {
    case one(String), many([String])
    init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if let s = try? c.decode(String.self) { self = .one(s) } else { self = .many(try c.decode([String].self)) }
    }
    func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self { case .one(let s): try c.encode(s); case .many(let a): try c.encode(a) }
    }
    var list: [String] { switch self { case .one(let s): [s]; case .many(let a): a } }
}
