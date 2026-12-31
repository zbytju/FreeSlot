import Foundation

public enum AIProviderPreset: String, Codable, CaseIterable, Identifiable {
    case deepseek
    case gemini
    case openai
    case ollama
    case custom

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .deepseek: return "DeepSeek"
        case .gemini: return "Gemini (OpenAI 兼容)"
        case .openai: return "OpenAI"
        case .ollama: return "本地 Ollama"
        case .custom: return "自定义兼容接口"
        }
    }

    public var defaultBaseURL: String {
        switch self {
        case .deepseek: return "https://api.deepseek.com/v1"
        case .gemini: return "https://generativelanguage.googleapis.com/v1beta/openai"
        case .openai: return "https://api.openai.com/v1"
        case .ollama: return "http://127.0.0.1:11434/v1"
        case .custom: return ""
        }
    }

    public var defaultModel: String {
        switch self {
        case .deepseek: return "deepseek-chat"
        case .gemini: return "gemini-2.5-flash"
        case .openai: return "gpt-4o-mini"
        case .ollama: return "qwen2.5:7b"
        case .custom: return ""
        }
    }
}

public enum FilterMode: String, Codable, CaseIterable, Identifiable {
    case allWithBlacklist
    case whitelistOnly

    public var id: String { rawValue }

    public var label: String {
        switch self {
        case .allWithBlacklist: return "全量监听（黑名单屏蔽）"
        case .whitelistOnly: return "仅白名单群 / 联系人"
        }
    }
}

public struct AppConfig: Codable, Equatable {
    public var syncEndpoint: String = ""
    public var syncToken: String = ""
    public var previewPageUrl: String = ""

    public var monitoringEnabled: Bool = true
    public var autoSwitchWeChatForLongText: Bool = true
    public var reSleepDisplayAfterFetch: Bool = true
    public var idleWaitSeconds: Double = 3.0
    public var enableUsernotedFallback: Bool = true
    public var enableContextWindow: Bool = true
    public var followUpWaitSeconds: Double = 8.0

    public var filterMode: FilterMode = .allWithBlacklist
    public var blacklistSenders: [String] = []
    public var whitelistSenders: [String] = []
    public var enableLocalPreFilter: Bool = true

    public var aiProvider: AIProviderPreset = .deepseek
    public var aiBaseURL: String = AIProviderPreset.deepseek.defaultBaseURL
    public var aiApiKey: String = ""
    public var aiModel: String = AIProviderPreset.deepseek.defaultModel
    public var customClassificationRules: String =
        "明确必须参加的重要安排（如考试、班会、答辩、面试、点名会议、强制讲座、导师约谈）设为 auto_confirmed；不确定是否参加的活动（如可选讲座、志愿活动、聚餐、社团活动、兴趣分享、时间待定）设为 pending；无具体日期时间的纯闲聊、广告或已过期内容忽略。"

    public var launchAtLogin: Bool = false

    public init() {}

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = AppConfig()
        self.syncEndpoint = try c.decodeIfPresent(String.self, forKey: .syncEndpoint) ?? d.syncEndpoint
        self.syncToken = try c.decodeIfPresent(String.self, forKey: .syncToken) ?? d.syncToken
        self.previewPageUrl = try c.decodeIfPresent(String.self, forKey: .previewPageUrl) ?? d.previewPageUrl
        self.monitoringEnabled = try c.decodeIfPresent(Bool.self, forKey: .monitoringEnabled) ?? d.monitoringEnabled
        self.autoSwitchWeChatForLongText = try c.decodeIfPresent(Bool.self, forKey: .autoSwitchWeChatForLongText) ?? d.autoSwitchWeChatForLongText
        self.reSleepDisplayAfterFetch = try c.decodeIfPresent(Bool.self, forKey: .reSleepDisplayAfterFetch) ?? d.reSleepDisplayAfterFetch
        self.idleWaitSeconds = try c.decodeIfPresent(Double.self, forKey: .idleWaitSeconds) ?? d.idleWaitSeconds
        self.enableUsernotedFallback = try c.decodeIfPresent(Bool.self, forKey: .enableUsernotedFallback) ?? d.enableUsernotedFallback
        self.enableContextWindow = try c.decodeIfPresent(Bool.self, forKey: .enableContextWindow) ?? d.enableContextWindow
        self.followUpWaitSeconds = try c.decodeIfPresent(Double.self, forKey: .followUpWaitSeconds) ?? d.followUpWaitSeconds
        self.filterMode = try c.decodeIfPresent(FilterMode.self, forKey: .filterMode) ?? d.filterMode
        self.blacklistSenders = try c.decodeIfPresent([String].self, forKey: .blacklistSenders) ?? d.blacklistSenders
        self.whitelistSenders = try c.decodeIfPresent([String].self, forKey: .whitelistSenders) ?? d.whitelistSenders
        self.enableLocalPreFilter = try c.decodeIfPresent(Bool.self, forKey: .enableLocalPreFilter) ?? d.enableLocalPreFilter
        self.aiProvider = try c.decodeIfPresent(AIProviderPreset.self, forKey: .aiProvider) ?? d.aiProvider
        self.aiBaseURL = try c.decodeIfPresent(String.self, forKey: .aiBaseURL) ?? d.aiBaseURL
        self.aiApiKey = try c.decodeIfPresent(String.self, forKey: .aiApiKey) ?? d.aiApiKey
        self.aiModel = try c.decodeIfPresent(String.self, forKey: .aiModel) ?? d.aiModel
        self.customClassificationRules = try c.decodeIfPresent(String.self, forKey: .customClassificationRules) ?? d.customClassificationRules
        self.launchAtLogin = try c.decodeIfPresent(Bool.self, forKey: .launchAtLogin) ?? d.launchAtLogin
    }

    public var isCloudBound: Bool {
        !syncEndpoint.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        !syncToken.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    public var isAIConfigured: Bool {
        let base = aiBaseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        let model = aiModel.trimmingCharacters(in: .whitespacesAndNewlines)
        if base.isEmpty || model.isEmpty { return false }
        if aiProvider == .ollama { return true }
        return !aiApiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
}

public struct BindConfig: Equatable {
    public let endpoint: String
    public let token: String
    public let pageUrl: String

    public init(endpoint: String, token: String, pageUrl: String) {
        self.endpoint = endpoint
        self.token = token
        self.pageUrl = pageUrl
    }
}

public enum BindUriParser {
    public static func parse(_ raw: String) -> BindConfig? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
              let components = URLComponents(string: trimmed),
              components.scheme?.lowercased() == "freeslot",
              components.host?.lowercased() == "bind" else {
            return nil
        }
        let items = components.queryItems ?? []
        let endpoint = items.first(where: { $0.name == "endpoint" })?.value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let token = items.first(where: { $0.name == "token" })?.value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let page = items.first(where: { $0.name == "page" })?.value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard isValidHttpURL(endpoint), !token.isEmpty else { return nil }
        return BindConfig(endpoint: endpoint, token: token, pageUrl: page)
    }

    public static func isValidHttpURL(_ raw: String) -> Bool {
        guard let url = URL(string: raw.trimmingCharacters(in: .whitespacesAndNewlines)),
              let scheme = url.scheme?.lowercased(),
              (scheme == "http" || scheme == "https"),
              let host = url.host, !host.isEmpty else {
            return false
        }
        return true
    }

    public static func derivePingEndpoint(from syncEndpoint: String) -> String {
        deriveSiblingEndpoint(from: syncEndpoint, leaf: "ping")
    }

    public static func deriveInboxEndpoint(from syncEndpoint: String) -> String {
        deriveSiblingEndpoint(from: syncEndpoint, leaf: "inbox")
    }

    private static func deriveSiblingEndpoint(from syncEndpoint: String, leaf: String) -> String {
        let trimmed = syncEndpoint.trimmingCharacters(in: .whitespacesAndNewlines)
        let stripped = trimmed.hasSuffix("/") ? String(trimmed.dropLast()) : trimmed
        if stripped.hasSuffix("/sync") {
            return String(stripped.dropLast(5)) + "/\(leaf)"
        }
        return stripped + "/\(leaf)"
    }
}

public struct IncomingWeChatMessage: Equatable, Identifiable {
    public let id: String
    public let sender: String
    public let previewText: String
    public let fullText: String?
    public let receivedAt: Date
    public let sourceChannel: String // "ax_banner" | "usernoted" | "manual_input" | "image_ocr"
    public let isImageNotice: Bool
    public let usernotedRowId: Int64?

    public init(
        id: String = UUID().uuidString,
        sender: String,
        previewText: String,
        fullText: String? = nil,
        receivedAt: Date = Date(),
        sourceChannel: String = "ax_banner",
        isImageNotice: Bool = false,
        usernotedRowId: Int64? = nil
    ) {
        self.id = id
        self.sender = sender
        self.previewText = previewText
        self.fullText = fullText
        self.receivedAt = receivedAt
        self.sourceChannel = sourceChannel
        self.isImageNotice = isImageNotice
        self.usernotedRowId = usernotedRowId
    }

    public var effectiveText: String {
        if let f = fullText, !f.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return f
        }
        return previewText
    }
}

public enum ExtractedAction: String, Codable, Equatable {
    case autoConfirmed = "auto_confirmed"
    case pending = "pending"
    case ignore = "ignore"
}

public struct ExtractedScheduleItem: Codable, Equatable {
    public let title: String
    public let date: String       // YYYY-MM-DD
    public let start: String      // HH:MM
    public let end: String        // HH:MM
    public let slotStatus: String // "busy" | "tentative"
    public let location: String
    public let notes: String
    public let confidence: Double
    public let action: ExtractedAction
    public let decisionReason: String

    public init(
        title: String,
        date: String,
        start: String,
        end: String,
        slotStatus: String = "busy",
        location: String = "",
        notes: String = "",
        confidence: Double = 0.8,
        action: ExtractedAction = .pending,
        decisionReason: String = ""
    ) {
        self.title = title
        self.date = date
        self.start = start
        self.end = end
        self.slotStatus = slotStatus
        self.location = location
        self.notes = notes
        self.confidence = confidence
        self.action = action
        self.decisionReason = decisionReason
    }
}

public struct AIExtractionResult: Equatable {
    public let isSchedule: Bool
    public let needsFullText: Bool
    public let summary: String
    public let items: [ExtractedScheduleItem]

    public init(isSchedule: Bool, needsFullText: Bool = false, summary: String = "", items: [ExtractedScheduleItem] = []) {
        self.isSchedule = isSchedule
        self.needsFullText = needsFullText
        self.summary = summary
        self.items = items
    }
}

public struct CloudInboxItem: Codable, Equatable, Identifiable {
    public let id: String
    public let dedupHash: String?
    public let title: String
    public let date: String
    public let start: String
    public let end: String
    public let slotStatus: String
    public let location: String?
    public let notes: String?
    public let sourceSender: String?
    public let sourceExcerpt: String?
    public let confidence: Double?
    public let decisionReason: String?
    public let state: String // auto_confirmed | pending | accepted | dismissed | reverted
    public let phoneSynced: Bool?
    public let createdAt: String?
    public let updatedAt: String?
}

public enum CaptureTaskState: String, Codable {
    case queued
    case waitingIdle
    case fetchingFullText
    case analyzingAI
    case uploadedAutoConfirmed
    case uploadedPending
    case ignored
    case failed
}

public struct CaptureRecord: Identifiable, Codable, Equatable {
    public let id: String
    public let sender: String
    public let previewText: String
    public var fullText: String
    public var contextBefore: [String]
    public var contextAfter: [String]
    public var sourceChannel: String
    public var usedFullTextFetch: Bool
    public var state: CaptureTaskState
    public var statusDetail: String
    public var cloudItemIds: [String]
    public var extractedItems: [ExtractedScheduleItem]
    public let timestamp: Date

    public init(
        id: String = UUID().uuidString,
        sender: String,
        previewText: String,
        fullText: String = "",
        contextBefore: [String] = [],
        contextAfter: [String] = [],
        sourceChannel: String = "ax_banner",
        usedFullTextFetch: Bool = false,
        state: CaptureTaskState = .queued,
        statusDetail: String = "排队中",
        cloudItemIds: [String] = [],
        extractedItems: [ExtractedScheduleItem] = [],
        timestamp: Date = Date()
    ) {
        self.id = id
        self.sender = sender
        self.previewText = previewText
        self.fullText = fullText
        self.contextBefore = contextBefore
        self.contextAfter = contextAfter
        self.sourceChannel = sourceChannel
        self.usedFullTextFetch = usedFullTextFetch
        self.state = state
        self.statusDetail = statusDetail
        self.cloudItemIds = cloudItemIds
        self.extractedItems = extractedItems
        self.timestamp = timestamp
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString
        self.sender = try c.decodeIfPresent(String.self, forKey: .sender) ?? ""
        self.previewText = try c.decodeIfPresent(String.self, forKey: .previewText) ?? ""
        self.fullText = try c.decodeIfPresent(String.self, forKey: .fullText) ?? ""
        self.contextBefore = try c.decodeIfPresent([String].self, forKey: .contextBefore) ?? []
        self.contextAfter = try c.decodeIfPresent([String].self, forKey: .contextAfter) ?? []
        self.sourceChannel = try c.decodeIfPresent(String.self, forKey: .sourceChannel) ?? "ax_banner"
        self.usedFullTextFetch = try c.decodeIfPresent(Bool.self, forKey: .usedFullTextFetch) ?? false
        self.state = try c.decodeIfPresent(CaptureTaskState.self, forKey: .state) ?? .queued
        self.statusDetail = try c.decodeIfPresent(String.self, forKey: .statusDetail) ?? ""
        self.cloudItemIds = try c.decodeIfPresent([String].self, forKey: .cloudItemIds) ?? []
        self.extractedItems = try c.decodeIfPresent([ExtractedScheduleItem].self, forKey: .extractedItems) ?? []
        self.timestamp = try c.decodeIfPresent(Date.self, forKey: .timestamp) ?? Date()
    }
}

public struct RawNotificationEvent: Identifiable, Codable, Equatable {
    public let id: String
    public let sender: String
    public let previewText: String
    public let sourceChannel: String
    public let passedPreFilter: Bool
    public let reason: String
    public let timestamp: Date
    public let usernotedRowId: Int64?

    public init(
        id: String = UUID().uuidString,
        sender: String,
        previewText: String,
        sourceChannel: String,
        passedPreFilter: Bool,
        reason: String,
        timestamp: Date = Date(),
        usernotedRowId: Int64? = nil
    ) {
        self.id = id
        self.sender = sender
        self.previewText = previewText
        self.sourceChannel = sourceChannel
        self.passedPreFilter = passedPreFilter
        self.reason = reason
        self.timestamp = timestamp
        self.usernotedRowId = usernotedRowId
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decodeIfPresent(String.self, forKey: .id) ?? UUID().uuidString
        self.sender = try c.decodeIfPresent(String.self, forKey: .sender) ?? ""
        self.previewText = try c.decodeIfPresent(String.self, forKey: .previewText) ?? ""
        self.sourceChannel = try c.decodeIfPresent(String.self, forKey: .sourceChannel) ?? "ax_banner"
        self.passedPreFilter = try c.decodeIfPresent(Bool.self, forKey: .passedPreFilter) ?? false
        self.reason = try c.decodeIfPresent(String.self, forKey: .reason) ?? ""
        self.timestamp = try c.decodeIfPresent(Date.self, forKey: .timestamp) ?? Date()
        self.usernotedRowId = try c.decodeIfPresent(Int64.self, forKey: .usernotedRowId)
    }
}

public struct ArchivedChatMessage: Identifiable, Codable, Equatable {
    public let id: String
    public let sender: String
    public var text: String
    public let timestamp: Date
    public let sourceChannel: String
    public let usernotedRowId: Int64?

    public init(
        id: String = UUID().uuidString,
        sender: String,
        text: String,
        timestamp: Date = Date(),
        sourceChannel: String = "usernoted",
        usernotedRowId: Int64? = nil
    ) {
        self.id = id
        self.sender = sender
        self.text = text
        self.timestamp = timestamp
        self.sourceChannel = sourceChannel
        self.usernotedRowId = usernotedRowId
    }
}

public struct GroupSummaryRecord: Identifiable, Codable, Equatable {
    public let id: String
    public let groupName: String
    public let startTime: Date
    public let endTime: Date
    public let messageCount: Int
    public let summaryMarkdown: String
    public let sourceTranscript: String
    public let createdAt: Date

    public init(
        id: String = UUID().uuidString,
        groupName: String,
        startTime: Date,
        endTime: Date,
        messageCount: Int,
        summaryMarkdown: String,
        sourceTranscript: String,
        createdAt: Date = Date()
    ) {
        self.id = id
        self.groupName = groupName
        self.startTime = startTime
        self.endTime = endTime
        self.messageCount = messageCount
        self.summaryMarkdown = summaryMarkdown
        self.sourceTranscript = sourceTranscript
        self.createdAt = createdAt
    }
}
