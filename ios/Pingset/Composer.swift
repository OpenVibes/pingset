import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

struct Composer: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    let chatId: String
    @Binding var draft: String
    @Binding var replyTo: Message?
    @Binding var editing: Message?

    @State private var photos: [PhotosPickerItem] = []
    @State private var pickPhotos = false
    @State private var pickFile = false
    @State private var camera = false
    @State private var stickers = false
    @State private var recorder = VoiceRecorder()
    @State private var typingSent: Date?
    @State private var typingStop: Task<Void, Never>?
    @FocusState private var focused: Bool

    private var blocked: Bool {
        guard let c = store.chat(chatId), let o = c.other(store.myId) else { return false }
        return store.user(o.userId)?.isBlocked == true
    }

    var body: some View {
        VStack(spacing: 0) {
            Rectangle().fill(look.p.border).frame(height: 1)
            if let m = replyTo ?? editing {
                HStack(spacing: 10) {
                    Image(systemName: editing != nil ? "pencil" : "arrowshape.turn.up.left").foregroundStyle(C.accent)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(editing != nil ? "Edit message" : "Replying to \(m.senderId == store.myId ? "yourself" : m.senderName)")
                            .font(.caption.weight(.semibold)).foregroundStyle(C.accent)
                        Text(Fmt.preview(m)).font(.caption).foregroundStyle(C.muted).lineLimit(1)
                    }
                    Spacer()
                    Button { if editing != nil { draft = "" }; replyTo = nil; editing = nil } label: {
                        Image(systemName: "xmark.circle.fill").foregroundStyle(C.muted)
                    }
                }
                .padding(.horizontal, 14).padding(.top, 8)
            }
            if blocked {
                Text("You blocked this contact. Unblock them in chat info to send messages.")
                    .font(.footnote).foregroundStyle(C.muted).padding(14)
            } else if recorder.recording {
                recordingBar
            } else {
                inputBar
            }
        }
        .background(look.p.surface)
        .photosPicker(isPresented: $pickPhotos, selection: $photos, maxSelectionCount: 10, matching: .any(of: [.images, .videos]))
        .fileImporter(isPresented: $pickFile, allowedContentTypes: [.item], allowsMultipleSelection: true) { r in
            guard case .success(let urls) = r else { return }
            for u in urls { sendFileURL(u) }
        }
        .fullScreenCover(isPresented: $camera) {
            CameraPicker { data, name, mime in store.sendFile(chatId, data: data, filename: name, mime: mime, reply: replyTo); replyTo = nil }
                .ignoresSafeArea()
        }
        .sheet(isPresented: $stickers) {
            StickerPicker { s in store.sendSticker(chatId, s, reply: replyTo); replyTo = nil; stickers = false }
                .presentationDetents([.medium, .large])
        }
        .onChange(of: photos) { _, items in
            guard !items.isEmpty else { return }
            let reply = replyTo
            replyTo = nil
            photos = []
            Task {
                for item in items {
                    guard let data = try? await item.loadTransferable(type: Data.self) else { continue }
                    let type = item.supportedContentTypes.first ?? .jpeg
                    let isVideo = type.conforms(to: .movie)
                    let ext = type.preferredFilenameExtension ?? (isVideo ? "mov" : "jpg")
                    let mime = type.preferredMIMEType ?? (isVideo ? "video/quicktime" : "image/jpeg")
                    var payload = data, name = "\(isVideo ? "video" : "photo")-\(Int(Date().timeIntervalSince1970)).\(ext)", m = mime
                    // HEIC isn't shown by every browser; send photos as JPEG.
                    if !isVideo, type.conforms(to: .heic) || type.conforms(to: .heif), let img = UIImage(data: data), let jpg = img.jpegData(compressionQuality: 0.85) {
                        payload = jpg; name = name.replacingOccurrences(of: ".\(ext)", with: ".jpg"); m = "image/jpeg"
                    }
                    store.sendFile(chatId, data: payload, filename: name, mime: m, reply: reply)
                }
            }
        }
        .onChange(of: draft) { _, v in typing(!v.isEmpty) }
        .onDisappear { if typingSent != nil { store.sendTyping(chatId, false) } }
    }

    private var inputBar: some View {
        HStack(alignment: .bottom, spacing: 8) {
            Menu {
                Button { pickPhotos = true } label: { Label("Photos & videos", systemImage: "photo.on.rectangle") }
                if UIImagePickerController.isSourceTypeAvailable(.camera) {
                    Button { camera = true } label: { Label("Camera", systemImage: "camera") }
                }
                Button { pickFile = true } label: { Label("File or PDF", systemImage: "doc") }
            } label: {
                Image(systemName: "plus").font(.system(size: 19, weight: .semibold)).foregroundStyle(C.muted).frame(width: 36, height: 38)
            }
            .disabled(editing != nil)
            HStack(alignment: .bottom, spacing: 6) {
                TextField("Message", text: $draft, axis: .vertical)
                    .lineLimit(1...6)
                    .font(look.bodyFont)
                    .focused($focused)
                    .padding(.vertical, 9)
                Button { stickers = true } label: { Image(systemName: "face.smiling").font(.system(size: 19)).foregroundStyle(C.muted).padding(.bottom, 8) }
                    .disabled(editing != nil)
            }
            .padding(.horizontal, 12)
            .background(look.p.elevated, in: RoundedRectangle(cornerRadius: 20))
            .overlay(RoundedRectangle(cornerRadius: 20).stroke(look.p.border))
            if draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && editing == nil {
                Button { Task { _ = await recorder.start() } } label: {
                    Image(systemName: "mic.fill").font(.system(size: 17)).foregroundStyle(C.accentInk).frame(width: 38, height: 38).background(C.accent, in: Circle())
                }
            } else {
                Button(action: send) {
                    Image(systemName: editing != nil ? "checkmark" : "arrow.up").font(.system(size: 17, weight: .bold)).foregroundStyle(C.accentInk)
                        .frame(width: 38, height: 38).background(C.accent, in: Circle())
                }
            }
        }
        .padding(.horizontal, 10).padding(.vertical, 8)
    }

    private var recordingBar: some View {
        HStack(spacing: 14) {
            Button { _ = recorder.stop(keep: false) } label: { Image(systemName: "trash").font(.title3).foregroundStyle(C.danger) }
            Circle().fill(C.danger).frame(width: 10, height: 10).opacity(Int(recorder.elapsed * 2) % 2 == 0 ? 1 : 0.3)
            Text(Fmt.duration(Int(recorder.elapsed))).monospacedDigit().foregroundStyle(C.text)
            Text("Recording voice note").font(.subheadline).foregroundStyle(C.muted)
            Spacer()
            Button {
                if let url = recorder.stop(keep: true), let data = try? Data(contentsOf: url) {
                    store.sendFile(chatId, data: data, filename: "voice-note.m4a", mime: "audio/mp4", reply: replyTo, category: "audio")
                    replyTo = nil
                }
            } label: {
                Image(systemName: "arrow.up").font(.system(size: 17, weight: .bold)).foregroundStyle(C.accentInk).frame(width: 38, height: 38).background(C.accent, in: Circle())
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 8)
    }

    private func send() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        if let e = editing {
            if text != e.body { Task { await store.edit(e, text) } }
            editing = nil
        } else {
            store.sendText(chatId, text, reply: replyTo)
            replyTo = nil
        }
        draft = ""
        typing(false)
    }

    private func typing(_ on: Bool) {
        typingStop?.cancel()
        if on {
            if typingSent == nil || Date().timeIntervalSince(typingSent!) > 3 { store.sendTyping(chatId, true); typingSent = .now }
            typingStop = Task { try? await Task.sleep(for: .seconds(3)); if !Task.isCancelled { store.sendTyping(chatId, false); typingSent = nil } }
        } else if typingSent != nil {
            store.sendTyping(chatId, false); typingSent = nil
        }
    }

    private func sendFileURL(_ u: URL) {
        let ok = u.startAccessingSecurityScopedResource()
        defer { if ok { u.stopAccessingSecurityScopedResource() } }
        guard let data = try? Data(contentsOf: u) else { store.show("Couldn't read \(u.lastPathComponent)"); return }
        let type = UTType(filenameExtension: u.pathExtension) ?? .data
        store.sendFile(chatId, data: data, filename: u.lastPathComponent, mime: type.preferredMIMEType ?? "application/octet-stream", reply: replyTo)
        replyTo = nil
    }
}

struct StickerPicker: View {
    @Environment(Store.self) private var store
    @Environment(Look.self) private var look
    let onPick: (Sticker) -> Void
    @State private var pack: String?

    var body: some View {
        VStack(spacing: 0) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(store.packs) { p in
                        Button { pack = p.id } label: {
                            Text(p.name).font(.subheadline.weight(.medium))
                                .foregroundStyle((pack ?? store.packs.first?.id) == p.id ? C.accentInk : C.text)
                                .padding(.horizontal, 12).padding(.vertical, 6)
                                .background((pack ?? store.packs.first?.id) == p.id ? C.accent : look.p.elevated, in: Capsule())
                        }
                    }
                }
                .padding(14)
            }
            ScrollView {
                let current = store.packs.first { $0.id == (pack ?? store.packs.first?.id) }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 12)], spacing: 12) {
                    ForEach(current?.stickers ?? []) { s in
                        Button { onPick(s) } label: {
                            StickerImage(sticker: s).frame(width: 80, height: 80)
                                .accessibilityLabel(s.label)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 14)
                if current?.stickers.isEmpty ?? true {
                    Text("No stickers in this pack yet. Add some in Settings → Stickers.").font(.footnote).foregroundStyle(C.muted).padding()
                }
            }
        }
        .background(look.p.surface)
        .task { if store.packs.isEmpty { await store.loadPacks() } }
    }
}

/// UIImagePickerController for taking a photo or video with the camera.
struct CameraPicker: UIViewControllerRepresentable {
    let onDone: (Data, String, String) -> Void
    @Environment(\.dismiss) private var dismiss

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let p = UIImagePickerController()
        p.sourceType = .camera
        p.mediaTypes = [UTType.image.identifier, UTType.movie.identifier]
        p.videoQuality = .typeHigh
        p.delegate = context.coordinator
        return p
    }
    func updateUIViewController(_ vc: UIImagePickerController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(self) }

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: CameraPicker
        init(_ p: CameraPicker) { parent = p }
        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            let stamp = Int(Date().timeIntervalSince1970)
            if let url = info[.mediaURL] as? URL, let d = try? Data(contentsOf: url) {
                parent.onDone(d, "video-\(stamp).mov", "video/quicktime")
            } else if let img = info[.originalImage] as? UIImage, let d = img.jpegData(compressionQuality: 0.85) {
                parent.onDone(d, "photo-\(stamp).jpg", "image/jpeg")
            }
            parent.dismiss()
        }
        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { parent.dismiss() }
    }
}
