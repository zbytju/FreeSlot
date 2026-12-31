import Foundation

public struct CloudPingResponse: Codable {
    public let ok: Bool?
    public let updatedAt: String?
    public let blockCount: Int?
    public let pendingInboxCount: Int?
    public let autoConfirmedPendingPhoneCount: Int?
}

public struct CloudInboxListResponse: Codable {
    public let ok: Bool?
    public let pendingCount: Int?
    public let autoConfirmedPendingPhoneCount: Int?
    public let items: [CloudInboxItem]?
}

public struct CloudInboxMutationResponse: Codable {
    public let ok: Bool?
    public let duplicated: Bool?
    public let item: CloudInboxItem?
    public let pendingCount: Int?
    public let autoConfirmedPendingPhoneCount: Int?
}

public enum CloudClientError: LocalizedError {
    case notBound
    case invalidURL
    case httpError(Int, String)

    public var errorDescription: String? {
        switch self {
        case .notBound: return "尚未绑定同步服务端，请先粘贴 freeslot://bind 口令"
        case .invalidURL: return "同步地址格式无效"
        case .httpError(let code, let msg): return "服务端返回 HTTP \(code)：\(msg.prefix(120))"
        }
    }
}

public final class CloudInboxClient {
    private let session: URLSession

    public init(session: URLSession? = nil) {
        if let s = session {
            self.session = s
        } else {
            let cfg = URLSessionConfiguration.default
            cfg.timeoutIntervalForRequest = 15
            cfg.timeoutIntervalForResource = 20
            self.session = URLSession(configuration: cfg)
        }
    }

    public func ping(endpoint: String, token: String) async throws -> CloudPingResponse {
        let pingStr = BindUriParser.derivePingEndpoint(from: endpoint)
        guard let url = URL(string: pingStr) else { throw CloudClientError.invalidURL }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("Bearer \(token.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
        return try JSONDecoder().decode(CloudPingResponse.self, from: data)
    }

    public func listInbox(config: AppConfig) async throws -> CloudInboxListResponse {
        guard config.isCloudBound else { throw CloudClientError.notBound }
        let urlStr = BindUriParser.deriveInboxEndpoint(from: config.syncEndpoint)
        guard let url = URL(string: urlStr) else { throw CloudClientError.invalidURL }
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        req.setValue("Bearer \(config.syncToken.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: "Authorization")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
        return try JSONDecoder().decode(CloudInboxListResponse.self, from: data)
    }

    public func postInboxItem(
        item: ExtractedScheduleItem,
        sourceSender: String,
        sourceExcerpt: String,
        config: AppConfig
    ) async throws -> CloudInboxMutationResponse {
        guard config.isCloudBound else { throw CloudClientError.notBound }
        let urlStr = BindUriParser.deriveInboxEndpoint(from: config.syncEndpoint)
        guard let url = URL(string: urlStr) else { throw CloudClientError.invalidURL }

        let body: [String: Any] = [
            "title": item.title,
            "date": item.date,
            "start": item.start,
            "end": item.end,
            "slotStatus": item.slotStatus,
            "location": item.location,
            "notes": item.notes,
            "sourceSender": String(sourceSender.prefix(80)),
            "sourceExcerpt": String(sourceExcerpt.prefix(500)),
            "confidence": item.confidence,
            "decisionReason": item.decisionReason,
            "state": item.action == .autoConfirmed ? "auto_confirmed" : "pending"
        ]

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.httpBody = try JSONSerialization.data(withJSONObject: body)
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("Bearer \(config.syncToken.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: "Authorization")

        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
        return try JSONDecoder().decode(CloudInboxMutationResponse.self, from: data)
    }

    public func performAction(
        itemId: String,
        action: String,
        config: AppConfig
    ) async throws -> CloudInboxMutationResponse {
        guard config.isCloudBound else { throw CloudClientError.notBound }
        let base = BindUriParser.deriveInboxEndpoint(from: config.syncEndpoint)
        guard let url = URL(string: "\(base)/\(itemId)/action") else { throw CloudClientError.invalidURL }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.httpBody = try JSONSerialization.data(withJSONObject: ["action": action])
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        req.setValue("Bearer \(config.syncToken.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: "Authorization")

        let (data, resp) = try await session.data(for: req)
        try ensureOK(resp, data: data)
        return try JSONDecoder().decode(CloudInboxMutationResponse.self, from: data)
    }

    private func ensureOK(_ resp: URLResponse, data: Data) throws {
        guard let http = resp as? HTTPURLResponse else {
            throw CloudClientError.httpError(0, "无响应")
        }
        if !(200...299).contains(http.statusCode) {
            let txt = String(data: data, encoding: .utf8) ?? ""
            throw CloudClientError.httpError(http.statusCode, txt)
        }
    }
}
