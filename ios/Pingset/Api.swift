import Foundation
import Security

/// The session token lives in the Keychain; the server address in UserDefaults.
enum Keychain {
    private static let service = "com.openvibes.pingset"
    static func get(_ account: String) -> String? {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: account, kSecReturnData as String: true]
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let d = out as? Data else { return nil }
        return String(data: d, encoding: .utf8)
    }
    static func set(_ account: String, _ value: String?) {
        let q: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
                                kSecAttrAccount as String: account]
        SecItemDelete(q as CFDictionary)
        guard let value else { return }
        var add = q
        add[kSecValueData as String] = Data(value.utf8)
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(add as CFDictionary, nil)
    }
}

struct ApiError: LocalizedError {
    var status: Int
    var detail: String
    var errorDescription: String? { detail }
}

extension JSONDecoder {
    static let pingset: JSONDecoder = { let d = JSONDecoder(); d.keyDecodingStrategy = .convertFromSnakeCase; return d }()
}

/// REST client for `/api/v1`. Bodies are plain dictionaries (snake_case keys, as in CONTRACT.md).
final class Api: @unchecked Sendable {
    var base: URL?
    var token: String?
    /// Called on any 401 so the app can go back to sign-in.
    var onUnauthorized: (() -> Void)?

    private let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 25
        c.waitsForConnectivity = false
        return URLSession(configuration: c)
    }()

    func url(_ path: String, _ query: [String: String?] = [:]) throws -> URL {
        guard let base else { throw ApiError(status: 0, detail: "No server set") }
        var c = URLComponents(url: base.appendingPathComponent("api/v1" + path), resolvingAgainstBaseURL: false)!
        let items = query.compactMap { k, v in v.map { URLQueryItem(name: k, value: $0) } }
        if !items.isEmpty { c.queryItems = items.sorted { $0.name < $1.name } }
        return c.url!
    }

    func call<T: Decodable>(_ method: String, _ path: String, query: [String: String?] = [:], body: [String: Any]? = nil,
                            as: T.Type = T.self) async throws -> T {
        var r = URLRequest(url: try url(path, query))
        r.httpMethod = method
        if let token { r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let body {
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
            r.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        return try await send(r)
    }

    /// A reply as plain JSON, keys untouched (agent profiles keep the bot's own shape).
    func json(_ method: String, _ path: String) async throws -> [String: Any] {
        var r = URLRequest(url: try url(path))
        r.httpMethod = method
        if let token { r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        let (d, resp) = try await session.data(for: r)
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            if status == 401 { DispatchQueue.main.async { self.onUnauthorized?() } }
            throw ApiError(status: status, detail: Self.detail(d) ?? "Server error (\(status))")
        }
        guard let o = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else {
            throw ApiError(status: status, detail: "Unexpected reply from the server")
        }
        return o
    }

    @discardableResult
    func ok(_ method: String, _ path: String, query: [String: String?] = [:], body: [String: Any]? = nil) async throws -> Ok {
        try await call(method, path, query: query, body: body)
    }

    /// Multipart upload to `/media` (or a sticker pack). `fields` go in as plain form fields.
    func upload<T: Decodable>(_ path: String, data: Data, filename: String, mime: String, fields: [String: String],
                              as: T.Type = T.self) async throws -> T {
        var r = URLRequest(url: try url(path))
        r.httpMethod = "POST"
        r.timeoutInterval = 600
        if let token { r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        let boundary = "pingset-\(UUID().uuidString)"
        r.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
        var body = Data()
        func add(_ s: String) { body.append(Data(s.utf8)) }
        for (k, v) in fields.sorted(by: { $0.key < $1.key }) {
            add("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(k)\"\r\n\r\n\(v)\r\n")
        }
        let safe = filename.replacingOccurrences(of: "\"", with: "")
        add("--\(boundary)\r\nContent-Disposition: form-data; name=\"file\"; filename=\"\(safe)\"\r\nContent-Type: \(mime)\r\n\r\n")
        body.append(data)
        add("\r\n--\(boundary)--\r\n")
        let (d, resp) = try await session.upload(for: r, from: body)
        return try decode(d, resp)
    }

    /// Downloads a signed media URL to a temporary file named after the original file.
    func download(_ url: URL, filename: String) async throws -> URL {
        let (tmp, resp) = try await session.download(from: url)
        if let h = resp as? HTTPURLResponse, h.statusCode >= 400 { throw ApiError(status: h.statusCode, detail: "Download failed (\(h.statusCode))") }
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("files", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let name = filename.isEmpty ? url.lastPathComponent : filename.replacingOccurrences(of: "/", with: "_")
        let dest = dir.appendingPathComponent(name)
        try? FileManager.default.removeItem(at: dest)
        try FileManager.default.moveItem(at: tmp, to: dest)
        return dest
    }

    private func send<T: Decodable>(_ r: URLRequest) async throws -> T {
        let (d, resp) = try await session.data(for: r)
        return try decode(d, resp)
    }

    private func decode<T: Decodable>(_ d: Data, _ resp: URLResponse) throws -> T {
        let status = (resp as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            if status == 401 { DispatchQueue.main.async { self.onUnauthorized?() } }
            throw ApiError(status: status, detail: Self.detail(d) ?? "Server error (\(status))")
        }
        do { return try JSONDecoder.pingset.decode(T.self, from: d) } catch {
            throw ApiError(status: status, detail: "Unexpected reply from the server")
        }
    }

    /// FastAPI errors: `{"detail": "…"}` or `{"detail": [{"msg": "…"}]}`.
    static func detail(_ d: Data) -> String? {
        guard let o = try? JSONSerialization.jsonObject(with: d) as? [String: Any] else { return nil }
        if let s = o["detail"] as? String { return s }
        if let a = o["detail"] as? [[String: Any]], let m = a.first?["msg"] as? String { return m }
        return nil
    }
}
