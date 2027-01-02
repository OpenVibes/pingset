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

/// Pingset Agents (CONTRACT §10): cards, notes, agent users, status events and the profile shape.
@MainActor
final class AgentTests: XCTestCase {
    func decode<T: Decodable>(_ t: T.Type, _ json: String) throws -> T {
        try JSONDecoder.pingset.decode(T.self, from: Data(json.utf8))
    }

    func testCardAndNoteDecode() throws {
        let m = try decode(Message.self, #"""
        {"id": "m1", "kind": "text", "body": "Deploy?\n[Allow] [Don't]", "note": false,
         "card": {"title": "Deploy", "text": "Ship 0.2 now?", "buttons": [{"id": "ok", "label": "Allow", "style": "primary"},
           {"id": "no", "label": "Don't", "style": "danger"}], "single_use": true,
           "pressed": {"button_id": "ok", "user_id": "usr_me", "at": "2026-12-18T10:00:00Z"}}}
        """#)
        XCTAssertEqual(m.card?.buttons.map(\.id), ["ok", "no"])
        XCTAssertEqual(m.card?.buttons.first?.style, "primary")
        XCTAssertTrue(m.card!.singleUse)
        XCTAssertTrue(m.card!.locked)
        XCTAssertEqual(m.card?.pressed?.buttonId, "ok")
        XCTAssertEqual(Fmt.preview(m), "Deploy")

        let note = try decode(Message.self, #"{"id": "m2", "kind": "text", "body": "Memory updated", "note": true, "card": null}"#)
        XCTAssertTrue(note.note)
        XCTAssertNil(note.card)
        let old = try decode(Message.self, #"{"id": "m3", "kind": "text", "body": "hi"}"#)
        XCTAssertFalse(old.note)
        XCTAssertNil(old.card)
    }

    func testAgentUserDecodes() throws {
        let u = try decode(User.self, #"{"id": "usr_a", "display_name": "Trader", "email": "", "kind": "agent", "agent": {"owner_id": "usr_me", "state": "working", "line": "Reading charts", "chat_id": null, "updated_at": "2026-12-18T10:00:00Z", "disabled": false}}"#)
        XCTAssertTrue(u.isAgent)
        XCTAssertEqual(u.agent?.state, "working")
        XCTAssertEqual(AgentStatus.text(u.agent), "Working · Reading charts")
        XCTAssertEqual(AgentStatus.text(nil), "Agent")
        let person = try decode(User.self, #"{"id": "usr_p"}"#)
        XCTAssertFalse(person.isAgent)
    }

    func makeStore() throws -> Store {
        let s = Store()
        s.me = try decode(User.self, #"{"id": "usr_me", "display_name": "Me"}"#)
        s.chats = [try decode(Chat.self, #"{"id": "cht_a", "type": "direct", "members": [{"user_id": "usr_me"}, {"user_id": "usr_a", "display_name": "Trader", "kind": "agent"}]}"#)]
        s.messages["cht_a"] = []
        s.notifyMessages = false
        return s
    }

    func testStatusEventsDriveStripAndSubtitle() throws {
        let s = try makeStore()
        let chat = s.chats[0]
        XCTAssertNotNil(s.peerAgent(chat))
        XCTAssertFalse(s.online(chat))
        XCTAssertEqual(s.subtitle(chat), "Agent")
        s.apply(["type": "agent.status", "user_id": "usr_a", "state": "working", "line": "Checking the soil", "chat_id": NSNull(), "at": "2026-12-18T10:00:00Z"])
        XCTAssertEqual(s.working(in: chat).first?.status.line, "Checking the soil")
        XCTAssertEqual(s.subtitle(chat), "Working")
        // Working in another chat doesn't show here.
        s.apply(["type": "agent.status", "user_id": "usr_a", "state": "working", "line": "x", "chat_id": "cht_other"])
        XCTAssertTrue(s.working(in: chat).isEmpty)
        s.apply(["type": "agent.status", "user_id": "usr_a", "state": "needs_you", "line": "Buy plant food?", "chat_id": "cht_a"])
        XCTAssertEqual(s.subtitle(chat), "Needs you · Buy plant food?")
        XCTAssertEqual(s.directChat(with: "usr_a")?.id, "cht_a")
    }

    func testPressedCardUpdateReplacesMessage() throws {
        let s = try makeStore()
        s.apply(["type": "message.new", "message": ["id": "m1", "chat_id": "cht_a", "sender_id": "usr_a", "kind": "text", "body": "x",
                                                    "card": ["text": "Go?", "buttons": [["id": "y", "label": "Yes"]], "single_use": true]]])
        XCTAssertNil(s.messages["cht_a"]?.first?.card?.pressed)
        s.apply(["type": "message.update", "message": ["id": "m1", "chat_id": "cht_a", "sender_id": "usr_a", "kind": "text", "body": "x",
                                                       "card": ["text": "Go?", "buttons": [["id": "y", "label": "Yes"]], "single_use": true,
                                                                "pressed": ["button_id": "y", "user_id": "usr_me"]]]])
        XCTAssertEqual(s.messages["cht_a"]?.first?.card?.locked, true)
    }

    func testPingBuddyProfile() {
        let p = AgentProfile.parse([
            "profile": [
                "name": "Trader", "role": "Garden helper", "instructions": "Water the **tomatoes** daily.\nAsk before buying.",
                "memory": "# Memory\n- Water at 7:00\n- Basil is on the left\n\nnot a fact",
                "skills": ["garden/watering", "notes/style"],
                "runs_on": ["agent": "claude", "model": "claude-sonnet-5-5", "effort": "high", "folder": NSNull()],
                "schedules": [["title": "Morning scan", "schedule_text": "Weekdays 9:00", "next_run_at": "2026-12-19T03:30:00Z"]],
                "history": [["commit": "6db41700abc", "subject": "Remember the hose", "at": "2026-12-18T10:00:00Z", "files": ["MEMORY.md"]]],
                "updated_at": "2026-12-18T10:00:00Z",
            ],
            "status": ["state": "idle", "line": "", "chat_id": NSNull(), "updated_at": NSNull()],
        ])
        XCTAssertTrue(p.isPingBuddy)
        XCTAssertEqual(p.role, "Garden helper")
        XCTAssertEqual(p.facts, ["Water at 7:00", "Basil is on the left"])
        XCTAssertEqual(p.skills.count, 2)
        XCTAssertEqual(p.runsOn.map(\.0), ["Agent", "Model", "Effort"])
        XCTAssertEqual(p.schedules.first?.text, "Weekdays 9:00")
        XCTAssertEqual(p.history.first?.files, ["MEMORY.md"])
        XCTAssertEqual(p.status?.state, "idle")
        XCTAssertFalse(p.isEmpty)
    }

    func testOtherProfileShapesArePlain() {
        let p = AgentProfile.parse(["profile": ["mood": "calm", "limits": ["daily": 3], "on": true]])
        XCTAssertFalse(p.isPingBuddy)
        XCTAssertEqual(p.plain.map(\.0), ["limits", "mood", "on"])
        XCTAssertEqual(p.plain[1].1, "calm")
        XCTAssertEqual(p.plain[2].1, "true")
        XCTAssertTrue(p.plain[0].1.contains("\"daily\" : 3"))
        XCTAssertTrue(AgentProfile.parse(["profile": [:]]).isEmpty)
        // memory as a string alone is enough for the PingBuddy layout
        let m = AgentProfile.parse(["profile": ["memory": ""]])
        XCTAssertTrue(m.isPingBuddy)
        XCTAssertEqual(m.facts, [])
    }
}

final class RightsTests: XCTestCase {
    private func user(_ json: String) throws -> User { try JSONDecoder.pingset.decode(User.self, from: Data(json.utf8)) }

    func testOlderServersHideNothing() throws {
        let u = try user(#"{"id":"u1","email":"maya@example.com","display_name":"Maya","role":"member","status":"waiting"}"#)
        XCTAssertTrue(u.may("chat"))
        XCTAssertFalse(u.waiting)
    }

    func testOnlyWhatIsSwitchedOn() throws {
        let u = try user(#"{"id":"u1","role":"member","admin":false,"features":["chat"],"status":""}"#)
        XCTAssertTrue(u.may("chat"))
        XCTAssertFalse(u.may("groups"))
        let none = try user(#"{"id":"u1","role":"member","admin":false,"features":[],"status":"waiting"}"#)
        XCTAssertFalse(none.may("chat"))
        XCTAssertTrue(none.waiting)
        XCTAssertTrue(try user(#"{"id":"u1","role":"admin","admin":true,"features":[]}"#).may("groups"))
    }
}
