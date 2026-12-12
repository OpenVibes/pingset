import Foundation

/// `/api/v1/ws` with reconnect (1, 2, 4 … 30 s) and a ping every 25 s. Events arrive on the main actor
/// as JSON dictionaries; the store decodes what it needs.
@MainActor
final class Socket: NSObject, URLSessionWebSocketDelegate {
    enum Status: String { case closed, connecting, open }

    var onEvent: (([String: Any]) -> Void)?
    var onStatus: ((Status) -> Void)?
    var onUnauthorized: (() -> Void)?

    private var url: URL?
    private var task: URLSessionWebSocketTask?
    private var session: URLSession?
    private var attempts = 0
    private var wanted = false
    private var heartbeat: Task<Void, Never>?
    private var retry: Task<Void, Never>?
    private(set) var status: Status = .closed { didSet { if oldValue != status { onStatus?(status) } } }

    func connect(_ url: URL) {
        self.url = url
        wanted = true
        guard task == nil else { return }
        open()
    }

    func disconnect() {
        wanted = false
        retry?.cancel(); heartbeat?.cancel()
        task?.cancel(with: .normalClosure, reason: nil)
        task = nil
        status = .closed
    }

    /// Reconnects now (after the app comes back to the foreground).
    func kick() {
        guard wanted else { return }
        if task == nil { retry?.cancel(); attempts = 0; open() } else { send(["type": "ping"]) }
    }

    func send(_ obj: [String: Any]) {
        guard let task, let d = try? JSONSerialization.data(withJSONObject: obj), let s = String(data: d, encoding: .utf8) else { return }
        task.send(.string(s)) { _ in }
    }

    private func open() {
        guard let url else { return }
        status = .connecting
        let s = URLSession(configuration: .default, delegate: self, delegateQueue: .main)
        session = s
        let t = s.webSocketTask(with: url)
        t.maximumMessageSize = 8 << 20
        task = t
        t.resume()
        receive(t)
    }

    private func receive(_ t: URLSessionWebSocketTask) {
        t.receive { [weak self] result in
            Task { @MainActor in
                guard let self, self.task === t else { return }
                switch result {
                case .success(let msg):
                    var data: Data?
                    switch msg {
                    case .string(let s): data = Data(s.utf8)
                    case .data(let d): data = d
                    @unknown default: break
                    }
                    if let data, let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any], let type = o["type"] as? String, type != "pong" {
                        self.onEvent?(o)
                    }
                    self.receive(t)
                case .failure:
                    self.dropped(code: t.closeCode.rawValue)
                }
            }
        }
    }

    nonisolated func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        Task { @MainActor in
            guard self.task === webSocketTask else { return }
            self.attempts = 0
            self.status = .open
            self.heartbeat?.cancel()
            self.heartbeat = Task { [weak self] in
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(25))
                    self?.send(["type": "ping"])
                }
            }
        }
    }

    nonisolated func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        Task { @MainActor in
            guard self.task === webSocketTask else { return }
            self.dropped(code: closeCode.rawValue)
        }
    }

    private func dropped(code: Int) {
        heartbeat?.cancel()
        task?.cancel()
        task = nil
        session?.finishTasksAndInvalidate()
        session = nil
        status = .closed
        if [4401, 4001, 4003].contains(code) { wanted = false; onUnauthorized?(); return }
        guard wanted else { return }
        attempts += 1
        let delay = min(30.0, pow(2.0, Double(min(attempts - 1, 5))))
        retry?.cancel()
        retry = Task { [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard let self, !Task.isCancelled, self.wanted, self.task == nil else { return }
            self.open()
        }
    }
}
