import AVFoundation
import SwiftUI
import UIKit
import WebKit

/// Loads and caches images by a stable key (media id), so signed URLs that change don't refetch.
/// SVG (built-in stickers) is rasterised once through an off-screen WKWebView.
@MainActor
final class Images {
    static let shared = Images()
    private let cache = NSCache<NSString, UIImage>()
    private var inflight: [String: Task<UIImage?, Never>] = [:]
    private lazy var svg = SVGRaster()

    func cached(_ key: String) -> UIImage? { cache.object(forKey: key as NSString) }

    func load(_ url: URL, key: String) async -> UIImage? {
        if let i = cache.object(forKey: key as NSString) { return i }
        if let t = inflight[key] { return await t.value }
        let t = Task<UIImage?, Never> {
            guard let (data, resp) = try? await URLSession.shared.data(from: url),
                  let h = resp as? HTTPURLResponse, h.statusCode < 400 else { return nil }
            let mime = h.value(forHTTPHeaderField: "Content-Type") ?? ""
            if mime.contains("svg") || url.path.hasSuffix(".svg") || url.path.hasSuffix("/asset") && data.starts(with: Data("<svg".utf8)) {
                return await svg.render(data)
            }
            return await Task.detached { UIImage(data: data)?.preparingForDisplay() }.value
        }
        inflight[key] = t
        let img = await t.value
        inflight[key] = nil
        if let img { cache.setObject(img, forKey: key as NSString) }
        return img
    }
}

/// Renders SVG documents to bitmaps one at a time with a hidden web view (scripts off).
@MainActor
final class SVGRaster {
    private let web: WKWebView
    private var queue: [(Data, CheckedContinuation<UIImage?, Never>)] = []
    private var busy = false
    private let size: CGFloat = 256

    init() {
        let c = WKWebViewConfiguration()
        c.defaultWebpagePreferences.allowsContentJavaScript = false
        web = WKWebView(frame: CGRect(x: 0, y: 0, width: size, height: size), configuration: c)
        web.isOpaque = false
        web.backgroundColor = .clear
        web.scrollView.backgroundColor = .clear
    }

    func render(_ data: Data) async -> UIImage? {
        await withCheckedContinuation { cont in
            queue.append((data, cont))
            if !busy { next() }
        }
    }

    private func next() {
        guard !queue.isEmpty else { busy = false; return }
        busy = true
        let (data, cont) = queue.removeFirst()
        let svg = String(decoding: data, as: UTF8.self)
        let html = "<html><head><meta name=viewport content='width=\(Int(size))'><style>html,body{margin:0;background:transparent}svg{width:\(Int(size))px;height:\(Int(size))px;display:block}</style></head><body>\(svg)</body></html>"
        web.loadHTMLString(html, baseURL: nil)
        Task {
            for _ in 0..<40 where web.isLoading { try? await Task.sleep(for: .milliseconds(25)) }
            try? await Task.sleep(for: .milliseconds(30))
            let conf = WKSnapshotConfiguration()
            conf.rect = CGRect(x: 0, y: 0, width: size, height: size)
            conf.afterScreenUpdates = true
            let img = try? await web.takeSnapshot(configuration: conf)
            cont.resume(returning: img)
            next()
        }
    }
}

/// An image from a server URL, cached by key, with a placeholder while loading.
struct RemoteImage: View {
    @Environment(Store.self) private var store
    let path: String?
    let key: String
    var mode: ContentMode = .fill
    @State private var image: UIImage?

    var body: some View {
        Group {
            if let image = image ?? Images.shared.cached(key) {
                Image(uiImage: image).resizable().aspectRatio(contentMode: mode)
            } else {
                Rectangle().fill(Color.white.opacity(0.04)).overlay(ProgressView().tint(C.muted))
            }
        }
        .task(id: key) {
            guard image == nil, let url = Fmt.resolve(path, base: store.server) else { return }
            image = await Images.shared.load(url, key: key)
        }
    }
}

struct Avatar: View {
    @Environment(Store.self) private var store
    let id: String
    let name: String
    var url: String?
    var size: CGFloat = 44
    var online = false
    var group = false

    var body: some View {
        ZStack(alignment: .bottomTrailing) {
            Group {
                if let url, !url.isEmpty {
                    RemoteImage(path: url, key: "avatar:\(id):\(url.split(separator: "?").first ?? "")")
                } else {
                    ZStack {
                        C.avatars[Fmt.colorIndex(id, count: C.avatars.count)]
                        if group {
                            Image(systemName: "person.2.fill").font(.system(size: size * 0.36)).foregroundStyle(.white.opacity(0.9))
                        } else {
                            Text(Fmt.initials(name)).font(.system(size: size * 0.38, weight: .semibold)).foregroundStyle(.white)
                        }
                    }
                }
            }
            .frame(width: size, height: size)
            .clipShape(Circle())
            if online {
                Circle().fill(C.success).frame(width: size * 0.28, height: size * 0.28)
                    .overlay(Circle().stroke(Color(hex: 0x0E1114), lineWidth: 2))
            }
        }
    }
}

/// Plays one voice note at a time.
@Observable @MainActor
final class AudioPlayback {
    static let shared = AudioPlayback()
    var playing: String?
    var progress: Double = 0
    var duration: Double = 0
    private var player: AVPlayer?
    private var observer: Any?

    func toggle(id: String, url: URL) {
        if playing == id { stop(); return }
        stop()
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
        try? AVAudioSession.sharedInstance().setActive(true)
        let p = AVPlayer(url: url)
        player = p
        playing = id
        progress = 0
        observer = p.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.1, preferredTimescale: 600), queue: .main) { [weak self] t in
            Task { @MainActor in
                guard let self, let item = self.player?.currentItem else { return }
                let d = item.duration.seconds
                if d.isFinite, d > 0 { self.duration = d; self.progress = t.seconds / d }
                if self.progress >= 0.999 { self.stop() }
            }
        }
        p.play()
    }

    func stop() {
        if let observer { player?.removeTimeObserver(observer) }
        observer = nil
        player?.pause()
        player = nil
        playing = nil
        progress = 0
    }
}

/// Records a voice note to an .m4a file.
@Observable @MainActor
final class VoiceRecorder {
    var recording = false
    var elapsed: TimeInterval = 0
    private var recorder: AVAudioRecorder?
    private var timer: Task<Void, Never>?
    private var file: URL?

    func start() async -> Bool {
        guard await AVAudioApplication.requestRecordPermission() else { return false }
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetooth])
        try? s.setActive(true)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("voice-\(Int(Date().timeIntervalSince1970)).m4a")
        let settings: [String: Any] = [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: 44100, AVNumberOfChannelsKey: 1,
                                       AVEncoderAudioQualityKey: AVAudioQuality.high.rawValue]
        guard let r = try? AVAudioRecorder(url: url, settings: settings), r.record() else { return false }
        recorder = r; file = url; recording = true; elapsed = 0
        timer = Task { while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(200)); elapsed = recorder?.currentTime ?? elapsed } }
        return true
    }

    /// Stops and returns the file (nil when cancelled or too short).
    func stop(keep: Bool) -> URL? {
        timer?.cancel()
        let length = recorder?.currentTime ?? 0
        recorder?.stop()
        recorder = nil
        recording = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        guard keep, length >= 0.6 else { if let file { try? FileManager.default.removeItem(at: file) }; return nil }
        return file
    }
}
