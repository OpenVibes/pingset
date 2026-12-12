import XCTest
@testable import Pingset

final class FormatTests: XCTestCase {
    func testNormalizeServer() {
        XCTAssertEqual(Fmt.normalizeServer("100.64.0.1:8850")?.absoluteString, "http://100.64.0.1:8850")
        XCTAssertEqual(Fmt.normalizeServer("  http://my-server:8850/app/  ")?.absoluteString, "http://my-server:8850")
        XCTAssertEqual(Fmt.normalizeServer("HTTPS://my-server/")?.absoluteString, "https://my-server")
        XCTAssertNil(Fmt.normalizeServer(""))
        XCTAssertNil(Fmt.normalizeServer("http://"))
    }

    func testSocketURL() {
        let u = Fmt.socketURL(base: URL(string: "http://100.64.0.1:8850")!, token: "pss_abc")
        XCTAssertEqual(u?.absoluteString, "ws://100.64.0.1:8850/api/v1/ws?token=pss_abc")
        XCTAssertEqual(Fmt.socketURL(base: URL(string: "https://my-server")!, token: "t")?.scheme, "wss")
    }

    func testResolve() {
        let base = URL(string: "http://100.64.0.1:8850")!
        XCTAssertEqual(Fmt.resolve("/api/v1/media/med_1?exp=1&sig=a", base: base)?.absoluteString, "http://100.64.0.1:8850/api/v1/media/med_1?exp=1&sig=a")
        XCTAssertEqual(Fmt.resolve("https://cdn.example.com/a.png", base: base)?.absoluteString, "https://cdn.example.com/a.png")
        XCTAssertNil(Fmt.resolve(nil, base: base))
    }

    func testServerDatesWithMicroseconds() {
        let d = Fmt.date("2026-12-12T20:10:15.881537Z")
        XCTAssertNotNil(d)
        XCTAssertEqual(d!.timeIntervalSince(Fmt.date("2026-12-12T20:10:15Z")!), 0.881, accuracy: 0.002)
        XCTAssertNotNil(Fmt.date("2026-12-12T20:10:15Z"))
        XCTAssertNotNil(Fmt.date("2026-12-12T20:10:15.88+00:00"))
        XCTAssertNil(Fmt.date("not a date"))
    }

    func testListTime() {
        var cal = Calendar(identifier: .gregorian); cal.timeZone = TimeZone(identifier: "UTC")!
        let now = Fmt.date("2026-12-12T20:00:00Z")!
        XCTAssertEqual(Fmt.listTime("2026-12-11T09:00:00Z", now: now, cal: cal), "Yesterday")
        XCTAssertFalse(Fmt.listTime("2026-12-12T08:00:00Z", now: now, cal: cal).isEmpty)
        XCTAssertEqual(Fmt.dayLabel(now, now: now, cal: cal), "Today")
    }

    func testPreview() throws {
        let m = try decodeMessage(["id": "m1", "kind": "audio", "sender_id": "u2", "sender_name": "Leo Park", "body": ""])
        XCTAssertEqual(Fmt.preview(m), "🎤 Voice note")
        XCTAssertEqual(Fmt.preview(m, me: "u1", group: true), "Leo: 🎤 Voice note")
        let mine = try decodeMessage(["id": "m2", "kind": "text", "sender_id": "u1", "body": "hi"])
        XCTAssertEqual(Fmt.preview(mine, me: "u1"), "You: hi")
        let gone = try decodeMessage(["id": "m3", "kind": "text", "deleted_for_all": true, "body": ""])
        XCTAssertEqual(Fmt.preview(gone), "This message was deleted")
        let pdf = try decodeMessage(["id": "m4", "kind": "pdf", "media": ["id": "med", "filename": "trip.pdf"]])
        XCTAssertEqual(Fmt.preview(pdf), "📄 trip.pdf")
    }

    func testInitialsAndColour() {
        XCTAssertEqual(Fmt.initials("Maya Chen"), "MC")
        XCTAssertEqual(Fmt.initials("ivy"), "I")
        XCTAssertEqual(Fmt.initials(""), "?")
        XCTAssertEqual(Fmt.colorIndex("usr_1", count: 8), Fmt.colorIndex("usr_1", count: 8))
    }

    func testOfferTieBreakMatchesWebClient() {
        XCTAssertTrue(Fmt.shouldOffer(me: "usr_a", them: "usr_b"))
        XCTAssertFalse(Fmt.shouldOffer(me: "usr_b", them: "usr_a"))
    }

    func testDuration() {
        XCTAssertEqual(Fmt.duration(65), "1:05")
        XCTAssertEqual(Fmt.duration(3725), "1:02:05")
    }

    func decodeMessage(_ o: [String: Any]) throws -> Message {
        try JSONDecoder.pingset.decode(Message.self, from: JSONSerialization.data(withJSONObject: o))
    }
}

/// Decoding real replies captured from a demo server (scripts/demo-server.sh).
final class ContractTests: XCTestCase {
    func testChatListDecodes() throws {
        let json = """
        {"chats": [{"id": "cht_1", "type": "group", "name": "Weekend trip", "description": "Cabin", "avatar_url": null, "pinned": true,
          "muted": false, "archived": false, "disappearing_seconds": 0, "unread_count": 4,
          "last_message": {"id": "msg_1", "chat_id": "cht_1", "sender_id": "usr_s", "sender_name": "Sara Okafor", "sender_avatar_url": null,
            "kind": "image", "body": "The cabin", "media": {"id": "med_1", "filename": "cabin.png", "mime_type": "image/png", "category": "image",
            "size_bytes": 5565, "width": 640, "height": 420, "duration_ms": null, "url": "/api/v1/media/med_1?exp=1&sig=x",
            "download_url": "/api/v1/media/med_1?exp=1&sig=x&download=1", "created_at": "2026-12-12T20:10:15.877335Z"},
            "sticker": null, "reply_to": null, "forwarded": false, "reactions": [{"emoji": "👍", "user_ids": ["usr_m"]}], "pinned": false, "starred": false,
            "edited_at": null, "deleted_for_all": false, "status": "sent", "expires_at": null, "created_at": "2026-12-12T20:10:15.881537Z"},
          "members": [{"user_id": "usr_m", "display_name": "Maya Chen", "email": "maya@example.com", "avatar_url": null, "role": "admin",
            "online": true, "last_seen": "2026-12-12T20:10:14Z"}], "updated_at": "2026-12-12T20:10:15Z", "future_field": 1}]}
        """
        let r = try JSONDecoder.pingset.decode(ChatsEnv.self, from: Data(json.utf8))
        let c = r.chats[0]
        XCTAssertTrue(c.isGroup)
        XCTAssertEqual(c.unreadCount, 4)
        XCTAssertEqual(c.lastMessage?.media?.width, 640)
        XCTAssertEqual(c.lastMessage?.reactions.first?.userIds, ["usr_m"])
        XCTAssertEqual(c.members.first?.role, "admin")
        XCTAssertFalse(c.lastMessage!.pending)
    }

    func testMissingFieldsGetDefaults() throws {
        let m = try JSONDecoder.pingset.decode(Message.self, from: Data(#"{"id": "msg_2", "body": null}"#.utf8))
        XCTAssertEqual(m.body, "")
        XCTAssertEqual(m.reactions, [])
        XCTAssertFalse(m.forwarded)
        let call = try JSONDecoder.pingset.decode(Call.self, from: Data(#"{"id": "cal_1", "call_type": "video", "status": "missed"}"#.utf8))
        XCTAssertTrue(call.isVideo)
        XCTAssertTrue(call.isOver)
    }

    func testIceServers() throws {
        let r = try JSONDecoder.pingset.decode(IceEnv.self, from: Data(#"{"ice_servers": [{"urls": "stun:stun.example.com:3478"}, {"urls": ["turn:t.example.com"], "username": "u", "credential": "c"}]}"#.utf8))
        XCTAssertEqual(r.iceServers?.count, 2)
        XCTAssertEqual(r.iceServers?[1].urls.list, ["turn:t.example.com"])
    }
}

@MainActor
final class ReducerTests: XCTestCase {
    func makeStore() throws -> Store {
        let s = Store()
        s.me = try JSONDecoder.pingset.decode(User.self, from: Data(#"{"id": "usr_me", "display_name": "Me"}"#.utf8))
        s.chats = [try JSONDecoder.pingset.decode(Chat.self, from: Data(#"{"id": "cht_1", "type": "direct", "members": [{"user_id": "usr_me"}, {"user_id": "usr_o", "display_name": "Other"}]}"#.utf8))]
        s.messages["cht_1"] = []
        s.notifyMessages = false
        return s
    }

    func testNewMessageAndReadReceipts() throws {
        let s = try makeStore()
        s.apply(["type": "message.new", "message": ["id": "m1", "chat_id": "cht_1", "sender_id": "usr_o", "kind": "text", "body": "hey", "created_at": "2026-12-12T20:00:00Z"]])
        XCTAssertEqual(s.messages["cht_1"]?.count, 1)
        XCTAssertEqual(s.chats[0].unreadCount, 1)
        XCTAssertEqual(s.chats[0].lastMessage?.id, "m1")
        // Same message again (socket + HTTP) must not duplicate.
        s.apply(["type": "message.new", "message": ["id": "m1", "chat_id": "cht_1", "sender_id": "usr_o", "kind": "text", "body": "hey"]])
        XCTAssertEqual(s.messages["cht_1"]?.count, 1)

        s.apply(["type": "message.new", "message": ["id": "m2", "chat_id": "cht_1", "sender_id": "usr_me", "kind": "text", "body": "yo", "status": "sent"]])
        s.apply(["type": "chat.read", "chat_id": "cht_1", "user_id": "usr_o", "up_to_message_id": "m2"])
        XCTAssertEqual(s.messages["cht_1"]?.last?.status, "read")
    }

    func testReactionDeleteTypingPresence() throws {
        let s = try makeStore()
        s.apply(["type": "message.new", "message": ["id": "m1", "chat_id": "cht_1", "sender_id": "usr_o", "kind": "text", "body": "hey"]])
        s.apply(["type": "message.reaction", "chat_id": "cht_1", "message_id": "m1", "reactions": [["emoji": "🔥", "user_ids": ["usr_me"]]]])
        XCTAssertEqual(s.messages["cht_1"]?.first?.reactions.first?.emoji, "🔥")
        s.apply(["type": "message.delete", "chat_id": "cht_1", "message_id": "m1", "scope": "everyone"])
        XCTAssertEqual(s.messages["cht_1"]?.first?.deletedForAll, true)
        s.apply(["type": "message.delete", "chat_id": "cht_1", "message_id": "m1", "scope": "me"])
        XCTAssertEqual(s.messages["cht_1"]?.count, 0)

        s.apply(["type": "typing", "chat_id": "cht_1", "user_id": "usr_o", "display_name": "Other Person", "is_typing": true])
        XCTAssertEqual(s.typingNames("cht_1"), ["Other"])
        s.apply(["type": "typing", "chat_id": "cht_1", "user_id": "usr_o", "is_typing": false])
        XCTAssertEqual(s.typingNames("cht_1"), [])

        s.apply(["type": "presence", "user_id": "usr_o", "online": true, "last_seen": "2026-12-12T20:00:00Z"])
        XCTAssertTrue(s.chats[0].members[1].online)
    }

    func testChatUpdateRemovesChatIWasRemovedFrom() throws {
        let s = try makeStore()
        s.apply(["type": "chat.update", "chat": ["id": "cht_1", "type": "group", "name": "G", "members": [["user_id": "usr_o"]]]])
        XCTAssertTrue(s.chats.isEmpty)
    }
}
