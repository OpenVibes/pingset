package com.openvibes.pingset.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewTest {
    private fun m(kind: String, body: String = "", media: MediaRef? = null, sticker: StickerRef? = null, deleted: Boolean = false) =
        Message(id = "m", kind = kind, body = body, media = media, sticker = sticker, deletedForAll = deleted)

    @Test fun text() {
        assertEquals("hello there", previewText(m("text", "hello there")))
        assertEquals("line one line two", previewText(m("text", "line one\nline two")))
        assertEquals("trimmed", previewText(m("text", "  trimmed  ")))
    }

    @Test fun mediaKinds() {
        assertEquals("📷 Photo", previewText(m("image")))
        assertEquals("📷 The cabin", previewText(m("image", "The cabin")))
        assertEquals("🎬 Video", previewText(m("video")))
        assertEquals("🎤 Voice note", previewText(m("audio")))
        assertEquals("📄 trip-plan.pdf", previewText(m("pdf", media = MediaRef(filename = "trip-plan.pdf"))))
        assertEquals("📄 PDF", previewText(m("pdf")))
        assertEquals("📎 notes.zip", previewText(m("file", media = MediaRef(filename = "notes.zip"))))
    }

    @Test fun stickersCallsAndDeleted() {
        assertEquals("☕", previewText(m("sticker", sticker = StickerRef(emoji = "☕"))))
        assertEquals("Sticker", previewText(m("sticker")))
        assertEquals("📞 Call", previewText(m("call")))
        assertEquals("🚫 This message was deleted", previewText(m("text", "secret", deleted = true)))
    }

    @Test fun capturedMessagesAllGetAPreview() {
        val msgs = Fixtures.parse<MessagesPage>("messages_rich").messages
        msgs.forEach { assert(previewText(it).isNotBlank()) { "blank preview for ${it.kind}" } }
        assertEquals("🎤 Voice note", previewText(msgs.first { it.kind == "audio" }))
    }

    @Test fun chatRowPrefixes() {
        val chats = Fixtures.parse<ChatsEnvelope>("chats").chats
        val group = chats.first { it.isGroup }
        val sara = group.lastMessage!!.senderId
        assertEquals("Sara: 📷 The cabin 🌲", chatRowPreview(group, myId = "someone-else"))
        assertEquals("You: 📷 The cabin 🌲", chatRowPreview(group, myId = sara))
        assertEquals("No messages yet", chatRowPreview(group.copy(lastMessage = null), "x"))
        val direct = chats.first { !it.isGroup }
        val last = direct.lastMessage!!
        assertEquals(previewText(last), chatRowPreview(direct, myId = "someone-else"))
    }

    @Test fun replyQuote() {
        assertEquals("what time?", replyPreview(ReplyRef("r", "Leo", "text", "what time?")))
        assertEquals("📷 Photo", replyPreview(ReplyRef("r", "Leo", "image", "")))
        assertEquals("Sticker", replyPreview(ReplyRef("r", "Leo", "sticker", "")))
    }
}
