import Foundation

public final class ConfigStore {
    public static let shared = ConfigStore()

    private let fileURL: URL

    public init(fileURL: URL? = nil) {
        if let custom = fileURL {
            self.fileURL = custom
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            let dir = appSupport.appendingPathComponent("FreeSlot", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            self.fileURL = dir.appendingPathComponent("config.json")
        }
    }

    public func load() -> AppConfig {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? JSONDecoder().decode(AppConfig.self, from: data) else {
            return AppConfig()
        }
        return decoded
    }

    public func save(_ config: AppConfig) {
        let dir = fileURL.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        guard let data = try? encoder.encode(config) else { return }
        let tmp = dir.appendingPathComponent(".config.\(UUID().uuidString).tmp")
        do {
            try data.write(to: tmp, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: tmp.path)
            _ = try FileManager.default.replaceItemAt(fileURL, withItemAt: tmp)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fileURL.path)
        } catch {
            try? data.write(to: fileURL, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fileURL.path)
            try? FileManager.default.removeItem(at: tmp)
        }
    }
}

public struct PersistedHistory: Codable, Equatable {
    public var records: [CaptureRecord] = []
    public var rawEvents: [RawNotificationEvent] = []
    public var lastSeenUsernotedRowId: Int64 = 0

    public init(
        records: [CaptureRecord] = [],
        rawEvents: [RawNotificationEvent] = [],
        lastSeenUsernotedRowId: Int64 = 0
    ) {
        self.records = records
        self.rawEvents = rawEvents
        self.lastSeenUsernotedRowId = lastSeenUsernotedRowId
    }
}

public final class HistoryStore {
    public static let shared = HistoryStore()

    private let fileURL: URL

    public init(fileURL: URL? = nil) {
        if let custom = fileURL {
            self.fileURL = custom
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            let dir = appSupport.appendingPathComponent("FreeSlot", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            self.fileURL = dir.appendingPathComponent("history.json")
        }
    }

    public func load() -> PersistedHistory {
        guard let data = try? Data(contentsOf: fileURL) else {
            return PersistedHistory()
        }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return (try? decoder.decode(PersistedHistory.self, from: data)) ?? PersistedHistory()
    }

    public func save(_ history: PersistedHistory) {
        let dir = fileURL.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted]
        encoder.dateEncodingStrategy = .iso8601
        guard let data = try? encoder.encode(history) else { return }
        let tmp = dir.appendingPathComponent(".history.\(UUID().uuidString).tmp")
        do {
            try data.write(to: tmp, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: tmp.path)
            _ = try FileManager.default.replaceItemAt(fileURL, withItemAt: tmp)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fileURL.path)
        } catch {
            try? data.write(to: fileURL, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fileURL.path)
            try? FileManager.default.removeItem(at: tmp)
        }
    }
}

public struct PersistedChatArchive: Codable, Equatable {
    public var messages: [ArchivedChatMessage] = []
    public var summaries: [GroupSummaryRecord] = []

    public init(messages: [ArchivedChatMessage] = [], summaries: [GroupSummaryRecord] = []) {
        self.messages = messages
        self.summaries = summaries
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.messages = try c.decodeIfPresent([ArchivedChatMessage].self, forKey: .messages) ?? []
        self.summaries = try c.decodeIfPresent([GroupSummaryRecord].self, forKey: .summaries) ?? []
    }
}

/// Rolling 14-day local archive (0600 permissions) of captured WeChat notifications & AI group summaries.
public final class ChatArchiveStore {
    public static let shared = ChatArchiveStore()

    private let fileURL: URL
    private let maxMessages = 3000
    private let retentionDays = 14

    public init(fileURL: URL? = nil) {
        if let custom = fileURL {
            self.fileURL = custom
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
            let dir = appSupport.appendingPathComponent("FreeSlot", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            self.fileURL = dir.appendingPathComponent("chat_archive.json")
        }
    }

    public func load() -> PersistedChatArchive {
        guard let data = try? Data(contentsOf: fileURL) else {
            return PersistedChatArchive()
        }
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let loaded = (try? decoder.decode(PersistedChatArchive.self, from: data)) ?? PersistedChatArchive()
        return pruned(loaded)
    }

    public func save(_ archive: PersistedChatArchive) {
        let cleaned = pruned(archive)
        let dir = fileURL.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted]
        encoder.dateEncodingStrategy = .iso8601
        guard let data = try? encoder.encode(cleaned) else { return }
        let tmp = dir.appendingPathComponent(".chat_archive.\(UUID().uuidString).tmp")
        do {
            try data.write(to: tmp, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: tmp.path)
            _ = try FileManager.default.replaceItemAt(fileURL, withItemAt: tmp)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fileURL.path)
        } catch {
            try? data.write(to: fileURL, options: .atomic)
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: fileURL.path)
            try? FileManager.default.removeItem(at: tmp)
        }
    }

    private func pruned(_ archive: PersistedChatArchive) -> PersistedChatArchive {
        let cutoff = Date().addingTimeInterval(-Double(retentionDays) * 86400.0)
        var msgs = archive.messages.filter { $0.timestamp >= cutoff }
        if msgs.count > maxMessages {
            msgs = Array(msgs.suffix(maxMessages))
        }
        let sums = Array(archive.summaries.prefix(40))
        return PersistedChatArchive(messages: msgs, summaries: sums)
    }
}
