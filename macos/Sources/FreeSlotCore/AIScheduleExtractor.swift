import Foundation

public enum AIExtractorError: LocalizedError {
    case notConfigured
    case invalidEndpoint
    case httpError(Int, String)
    case emptyResponse
    case invalidJSON(String)

    public var errorDescription: String? {
        switch self {
        case .notConfigured: return "请先在「AI 引擎」页配置接口地址、模型名与 API Key"
        case .invalidEndpoint: return "AI 接口地址格式无效"
        case .httpError(let code, let body): return "AI 接口返回 HTTP \(code)：\(body.prefix(160))"
        case .emptyResponse: return "AI 未返回有效内容"
        case .invalidJSON(let detail): return "AI 返回格式解析失败：\(detail)"
        }
    }
}

public final class AIScheduleExtractor {

    private let session: URLSession

    public init(session: URLSession? = nil) {
        if let s = session {
            self.session = s
        } else {
            let cfg = URLSessionConfiguration.default
            cfg.timeoutIntervalForRequest = 35
            cfg.timeoutIntervalForResource = 45
            self.session = URLSession(configuration: cfg)
        }
    }

    public static func buildSystemPrompt(now: Date, customRules: String, timeZone: TimeZone = .current) -> String {
        let df = DateFormatter()
        df.timeZone = timeZone
        df.locale = Locale(identifier: "zh_CN")
        df.dateFormat = "yyyy-MM-dd (EEEE) HH:mm"
        let nowStr = df.string(from: now)

        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        let dayFmt = DateFormatter()
        dayFmt.timeZone = timeZone
        dayFmt.locale = Locale(identifier: "zh_CN")
        dayFmt.dateFormat = "yyyy-MM-dd (EEEE)"

        let labels = ["今天", "明天", "后天"]
        let calendarTable = (0..<14).compactMap { offset -> String? in
            guard let d = cal.date(byAdding: .day, value: offset, to: now) else { return nil }
            let prefix = offset < labels.count ? "\(labels[offset])：" : ""
            return "- \(prefix)\(dayFmt.string(from: d))"
        }.joined(separator: "\n")

        return """
        你是一个严谨的个人日程提炼助手。你会收到一条来自聊天软件的通知或消息全文，需要判断其中是否包含明确的日程/活动安排，并严格输出单个 JSON 对象（不要输出任何 Markdown 代码块或多余解释）。

        当前参考时间：\(nowStr)
        未来 14 天精准日期对照表（跨年/跨月请严格对照此表，严禁写错年份或星期）：
        \(calendarTable)

        分类规则：
        \(customRules)

        输出 JSON Schema（字段名必须完全一致）：
        {
          "isSchedule": true/false,
          "needsFullText": true/false,
          "summary": "一句中文简述判断结论",
          "items": [
            {
              "title": "简洁日程标题（≤24字）",
              "date": "YYYY-MM-DD",
              "start": "HH:MM",
              "end": "HH:MM",
              "slotStatus": "busy" 或 "tentative",
              "location": "地点（没有则空字符串）",
              "notes": "关键补充说明（如携带物品、线上链接要点等，≤120字）",
              "confidence": 0.0 到 1.0 的数字,
              "action": "auto_confirmed" 或 "pending" 或 "ignore",
              "decisionReason": "一句话说明为什么归为自动确认或待确认"
            }
          ]
        }

        严格约束：
        1. 如果消息看起来明显被截断（例如只看到开头“【通知】...”但缺少具体日期或起止时间），把 "needsFullText" 设为 true，不要胡乱编造时间。
        2. 如果只给出了开始时间未给结束时间，根据事件类型合理推算时长（例如班会/组会默认 1 小时，考试默认 2 小时，讲座默认 1.5 小时，面试/短会默认 1 小时），并保证 end 严格晚于 start（不得超过 24:00）。
        3. 若日期早于当前参考日期，或完全没有可确定的日期/时间，令 isSchedule = false, items = []。
        4. 【多日程必须拆分】：如果一条消息（或结合前后文）包含多个独立日程、多个日期、同一天多个分开的时间段（如上午一场+下午一场、多门考试、或“必参加班会 + 自愿参加讲座”），必须拆分为多条独立的 item 放入 items 数组！严禁把多个不连续的活动合并成一个跨整天的超长时段；每条 item 各自独立填写准确的标题、日期、起止时间、地点，并独立判断自己的 action（auto_confirmed 或 pending）与 slotStatus。
        5. 若提供了【前文参考】或【后文补充】（同一会话前后各最多 2 条消息），请做前后文联想：若前后文补充或修正了同一件事的日期、起止时间、地点、时长或“全员必到/自愿参加”等要求，请以综合后的最终信息合并输出；若是另一件独立安排则单独拆分；若前后文无关则忽略。
        6. 【slotStatus 严禁与 action 混淆】：slotStatus 表示“一旦参加，该时段对外的忙碌程度”，与是否确定参加（action）完全无关！绝大多数正经日程——包括竞赛/比赛、考试/测验/笔试/机考、面试/答辩、上课/实验、开会/班会/例会/组会、正式讲座/培训、聚餐/出行——即使 action 是 "pending"（待用户决定是否参加），slotStatus 也必须填 "busy"（忙碌，期间不可打扰）。仅当活动本身明确属于轻松、中途随时可回消息或可沟通的弹性时段（如自习、值班、线上挂机旁听、非正式茶歇）时，才填 "tentative"（轻忙）。
        """
    }

    public func testConnection(config: AppConfig) async -> Result<String, Error> {
        guard config.isAIConfigured else { return .failure(AIExtractorError.notConfigured) }
        do {
            let content = try await callChatCompletion(
                config: config,
                systemPrompt: "You are a connectivity probe. Reply with exact JSON: {\"ok\":true}",
                userPrompt: "ping",
                maxTokens: 128
            )
            return .success("连接正常，模型已响应（\(content.prefix(40))）")
        } catch {
            return .failure(error)
        }
    }

    public static func buildUserPrompt(
        sender: String,
        messageText: String,
        contextBefore: [String] = [],
        contextAfter: [String] = []
    ) -> String {
        var sections: [String] = [
            "消息来源会话：\(sender.isEmpty ? "未知会话" : sender)"
        ]
        let cleanBefore = contextBefore.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        if !cleanBefore.isEmpty {
            let lines = cleanBefore.enumerated().map { "\($0.offset + 1). \($0.element)" }.joined(separator: "\n")
            sections.append("【前文参考（同一会话此前最多 2 条消息，仅用于联想补全背景/时间/地点）】\n\(lines)")
        }
        sections.append("【核心触发消息（本次重点提炼对象）】\n\(messageText)")
        let cleanAfter = contextAfter.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        if !cleanAfter.isEmpty {
            let lines = cleanAfter.enumerated().map { "\($0.offset + 1). \($0.element)" }.joined(separator: "\n")
            sections.append("【后文补充（同一会话紧随其后最多 2 条消息，用于联想补全地点/时长/变更/要求）】\n\(lines)")
        }
        return sections.joined(separator: "\n\n")
    }

    public func extractSchedule(
        sender: String,
        messageText: String,
        contextBefore: [String] = [],
        contextAfter: [String] = [],
        config: AppConfig,
        now: Date = Date()
    ) async throws -> AIExtractionResult {
        guard config.isAIConfigured else { throw AIExtractorError.notConfigured }

        let sysPrompt = Self.buildSystemPrompt(now: now, customRules: config.customClassificationRules)
        let userPrompt = Self.buildUserPrompt(
            sender: sender,
            messageText: messageText,
            contextBefore: contextBefore,
            contextAfter: contextAfter
        )

        let rawContent = try await callChatCompletion(
            config: config,
            systemPrompt: sysPrompt,
            userPrompt: userPrompt,
            maxTokens: 2600
        )
        let combinedSource = ([messageText] + contextBefore + contextAfter).joined(separator: "\n")
        return try Self.parseResponseJSON(rawContent, referenceDate: now, sourceText: combinedSource)
    }

    public static func buildGroupSummaryPrompts(
        groupName: String,
        startTime: Date,
        endTime: Date,
        messages: [ArchivedChatMessage],
        extraPastedText: String = "",
        customFocus: String = "",
        timeZone: TimeZone = .current
    ) -> (system: String, user: String, transcript: String) {
        let rangeFmt = DateFormatter()
        rangeFmt.timeZone = timeZone
        rangeFmt.locale = Locale(identifier: "zh_CN")
        rangeFmt.dateFormat = "yyyy-MM-dd HH:mm"

        let msgFmt = DateFormatter()
        msgFmt.timeZone = timeZone
        msgFmt.locale = Locale(identifier: "zh_CN")
        msgFmt.dateFormat = "MM-dd HH:mm"

        let system = """
        你是一个高效、客观的中文群聊总结助手。你会收到某个微信群/会话在指定时间段内的消息记录，请帮用户快速梳理这段时间群里到底聊了什么，避免用户爬楼。

        请严格按以下简洁清晰的 Markdown 结构输出（不要输出 <think> 思考过程，不要编造聊天里没出现的信息）：
        ### 一句话总览
        用 1–2 句话概括这段时间的核心动态。

        ### 主要话题梳理
        - **话题名**：简明概括讨论过程、关键观点与最终结论（如有具体发言人可简短标出）。

        ### 重要通知 / 待办 / 时间节点
        - 逐条列出明确的日程、截止时间（DDL）、考试、会议、材料提交、@所有人 或需要本人关注的要求；若本时段纯闲聊无重要待办，明确写「无明确通知或待办」。

        ### 关键信息备忘（如有）
        - 地点、链接、文件/资料名称、待确认的悬而未决问题（没有则可省略此节）。
        """

        var transcriptLines: [String] = []
        for m in messages.sorted(by: { $0.timestamp < $1.timestamp }) {
            let t = msgFmt.string(from: m.timestamp)
            let body = m.text.trimmingCharacters(in: .whitespacesAndNewlines)
            if !body.isEmpty {
                transcriptLines.append("[\(t)] \(body)")
            }
        }
        let extra = extraPastedText.trimmingCharacters(in: .whitespacesAndNewlines)
        if !extra.isEmpty {
            transcriptLines.append("\n【用户补充粘贴的聊天记录】\n\(extra)")
        }
        let transcript = transcriptLines.joined(separator: "\n")
        // Generous single-request bound (~80,000 chars) suitable for long full-day chats across modern LLMs
        let boundedTranscript = transcript.count > 80000
            ? String(transcript.prefix(80000)) + "\n...(单次请求过长，后文已截断；可缩小时间段分段总结)"
            : transcript

        var userParts: [String] = [
            "会话名称：\(groupName.isEmpty ? "指定群聊" : groupName)",
            "统计时间段：\(rangeFmt.string(from: startTime)) ～ \(rangeFmt.string(from: endTime))",
            "记录条数：\(messages.count) 条\(extra.isEmpty ? "" : "（另含手动补充文本）")"
        ]
        let focus = customFocus.trimmingCharacters(in: .whitespacesAndNewlines)
        if !focus.isEmpty {
            userParts.append("用户重点关注问题：\(focus)")
        }
        userParts.append("消息记录：\n\(boundedTranscript)")

        return (system, userParts.joined(separator: "\n\n"), boundedTranscript)
    }

    public func summarizeGroupMessages(
        groupName: String,
        startTime: Date,
        endTime: Date,
        messages: [ArchivedChatMessage],
        extraPastedText: String = "",
        customFocus: String = "",
        config: AppConfig
    ) async throws -> (markdown: String, transcript: String) {
        guard config.isAIConfigured else { throw AIExtractorError.notConfigured }
        let built = Self.buildGroupSummaryPrompts(
            groupName: groupName,
            startTime: startTime,
            endTime: endTime,
            messages: messages,
            extraPastedText: extraPastedText,
            customFocus: customFocus
        )
        let raw = try await callChatCompletion(
            config: config,
            systemPrompt: built.system,
            userPrompt: built.user,
            maxTokens: 2400,
            requireJSON: false
        )
        let cleaned = Self.stripThinkBlocks(raw)
        return (cleaned, built.transcript)
    }

    private static func stripThinkBlocks(_ raw: String) -> String {
        var cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if let thinkRegex = try? NSRegularExpression(pattern: "<think>[\\s\\S]*?</think>", options: [.caseInsensitive]) {
            let range = NSRange(cleaned.startIndex..<cleaned.endIndex, in: cleaned)
            cleaned = thinkRegex.stringByReplacingMatches(in: cleaned, options: [], range: range, withTemplate: "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }
        return cleaned
    }

    private func callChatCompletion(
        config: AppConfig,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int,
        requireJSON: Bool = true
    ) async throws -> String {
        let baseTrimmed = config.aiBaseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanBase = baseTrimmed.hasSuffix("/") ? String(baseTrimmed.dropLast()) : baseTrimmed
        let endpointStr = cleanBase.hasSuffix("/chat/completions") ? cleanBase : "\(cleanBase)/chat/completions"
        guard let url = URL(string: endpointStr) else {
            throw AIExtractorError.invalidEndpoint
        }

        let isReasoningModel = config.aiModel.lowercased().contains("reasoner") ||
            config.aiModel.lowercased().contains("r1") ||
            config.aiModel.lowercased().contains("flash")

        var payload: [String: Any] = [
            "model": config.aiModel.trimmingCharacters(in: .whitespacesAndNewlines),
            "messages": [
                ["role": "system", "content": systemPrompt],
                ["role": "user", "content": userPrompt]
            ],
            "max_tokens": isReasoningModel ? max(maxTokens, 4096) : maxTokens
        ]
        if !isReasoningModel {
            payload["temperature"] = requireJSON ? 0.1 : 0.3
            if requireJSON {
                payload["response_format"] = ["type": "json_object"]
            }
        }

        let bodyData = try JSONSerialization.data(withJSONObject: payload)
        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.httpBody = bodyData
        req.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        let key = config.aiApiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        if !key.isEmpty {
            req.setValue("Bearer \(key)", forHTTPHeaderField: "Authorization")
        }

        let (data, resp) = try await session.data(for: req)
        guard let httpResp = resp as? HTTPURLResponse else {
            throw AIExtractorError.emptyResponse
        }

        // Automatic fallback retry without response_format if provider rejects HTTP 400
        if httpResp.statusCode == 400 && payload["response_format"] != nil {
            payload.removeValue(forKey: "response_format")
            req.httpBody = try JSONSerialization.data(withJSONObject: payload)
            let (retryData, retryResp) = try await session.data(for: req)
            guard let retryHttp = retryResp as? HTTPURLResponse else { throw AIExtractorError.emptyResponse }
            if !(200...299).contains(retryHttp.statusCode) {
                throw AIExtractorError.httpError(retryHttp.statusCode, String(data: retryData, encoding: .utf8) ?? "")
            }
            return try Self.extractContentFromOpenAIEnvelope(retryData)
        }

        if !(200...299).contains(httpResp.statusCode) {
            throw AIExtractorError.httpError(httpResp.statusCode, String(data: data, encoding: .utf8) ?? "")
        }
        return try Self.extractContentFromOpenAIEnvelope(data)
    }

    public static func extractContentFromOpenAIEnvelope(_ data: Data) throws -> String {
        guard let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let choices = root["choices"] as? [[String: Any]],
              let first = choices.first,
              let message = first["message"] as? [String: Any] else {
            throw AIExtractorError.emptyResponse
        }
        if let str = message["content"] as? String, !str.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return str
        }
        if let parts = message["content"] as? [[String: Any]] {
            let joined = parts.compactMap { part -> String? in
                if (part["thought"] as? Bool) == true { return nil }
                return part["text"] as? String
            }.joined(separator: "\n")
            if !joined.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                return joined
            }
        }
        throw AIExtractorError.emptyResponse
    }

    public static func parseResponseJSON(
        _ raw: String,
        referenceDate: Date = Date(),
        sourceText: String = "",
        timeZone: TimeZone = .current
    ) throws -> AIExtractionResult {
        var cleaned = raw.trimmingCharacters(in: .whitespacesAndNewlines)

        // Strip <think>...</think> reasoning blocks if present
        if let thinkRegex = try? NSRegularExpression(pattern: "<think>[\\s\\S]*?</think>", options: [.caseInsensitive]) {
            let range = NSRange(cleaned.startIndex..<cleaned.endIndex, in: cleaned)
            cleaned = thinkRegex.stringByReplacingMatches(in: cleaned, options: [], range: range, withTemplate: "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }

        // Strip ```json ... ``` fences
        if cleaned.hasPrefix("```") {
            if let firstNl = cleaned.firstIndex(of: "\n") {
                cleaned = String(cleaned[cleaned.index(after: firstNl)...])
            }
            if let lastFence = cleaned.range(of: "```", options: .backwards) {
                cleaned = String(cleaned[..<lastFence.lowerBound])
            }
            cleaned = cleaned.trimmingCharacters(in: .whitespacesAndNewlines)
        }

        // Locate outermost JSON object
        if let startIdx = cleaned.firstIndex(of: "{"),
           let endIdx = cleaned.lastIndex(of: "}") {
            cleaned = String(cleaned[startIdx...endIdx])
        }

        guard let data = cleaned.data(using: .utf8),
              let dict = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw AIExtractorError.invalidJSON(String(cleaned.prefix(120)))
        }

        let isSchedule = (dict["isSchedule"] as? Bool) ?? false
        let needsFullText = (dict["needsFullText"] as? Bool) ?? false
        let summary = (dict["summary"] as? String) ?? ""

        let rawItems = (dict["items"] as? [[String: Any]]) ?? []
        var validItems: [ExtractedScheduleItem] = []

        for item in rawItems {
            let title = ((item["title"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let rawDate = ((item["date"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty,
                  let date = normalizeAndFixCrossYearDate(rawDate, referenceDate: referenceDate, sourceText: sourceText, timeZone: timeZone),
                  let s = normalizeHHMM((item["start"] as? String) ?? "") else {
                continue
            }
            let startMins = toMins(s)
            var e = normalizeHHMM((item["end"] as? String) ?? "")
            if e == "00:00" && startMins >= 18 * 60 {
                e = "24:00"
            }
            let finalEnd: String
            if let validEnd = e, toMins(validEnd) > startMins {
                finalEnd = validEnd
            } else {
                let fallbackMins = min(24 * 60, startMins + 60)
                if fallbackMins <= startMins { continue }
                finalEnd = String(format: "%02d:%02d", fallbackMins / 60, fallbackMins % 60)
            }
            let rawSlot = ((item["slotStatus"] as? String) ?? "busy").lowercased()
            let location = ((item["location"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let notes = ((item["notes"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let slotStatus = Self.resolveSlotStatus(rawSlot: rawSlot, title: title, notes: notes)
            let rawConfidence = (item["confidence"] as? Double) ?? Double(item["confidence"] as? Int ?? 0)
            let confidence = rawConfidence.clamped(to: 0.0...1.0)
            let rawAction = ((item["action"] as? String) ?? "pending").lowercased()
            let action = ExtractedAction(rawValue: rawAction) ?? (confidence >= 0.85 ? .autoConfirmed : .pending)
            if action == .ignore { continue }
            let reason = ((item["decisionReason"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)

            let candidate = ExtractedScheduleItem(
                title: String(title.prefix(60)),
                date: date,
                start: s,
                end: finalEnd,
                slotStatus: slotStatus,
                location: String(location.prefix(100)),
                notes: String(notes.prefix(300)),
                confidence: min(1.0, max(0.0, confidence)),
                action: action,
                decisionReason: String(reason.prefix(200))
            )

            // Smart near-duplicate merge within the same AI response (e.g., "全体班会" vs "全体班会（张老师）" at same slot)
            if let dupIdx = validItems.firstIndex(where: { Self.isNearDuplicate($0, candidate) }) {
                validItems[dupIdx] = Self.preferRicherItem(validItems[dupIdx], candidate)
            } else {
                validItems.append(candidate)
            }
        }

        return AIExtractionResult(
            isSchedule: isSchedule && !validItems.isEmpty,
            needsFullText: needsFullText,
            summary: summary,
            items: validItems
        )
    }

    /// Validate YYYY-MM-DD and auto-fix classic LLM cross-year hallucination
    /// (e.g. referenceDate = 2026-12-31, message says "1月4日", LLM outputs "2026-01-04" -> fix to "2027-01-04").
    private static func normalizeAndFixCrossYearDate(
        _ raw: String,
        referenceDate: Date,
        sourceText: String,
        timeZone: TimeZone
    ) -> String? {
        guard isValidDate(raw) else { return nil }
        let parts = raw.split(separator: "-")
        guard let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]) else { return nil }

        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        let todayStart = cal.startOfDay(for: referenceDate)

        var comps = DateComponents()
        comps.calendar = cal
        comps.timeZone = timeZone
        comps.year = y
        comps.month = m
        comps.day = d
        guard let parsedDate = cal.date(from: comps) else { return nil }

        let dayDiff = cal.dateComponents([.day], from: todayStart, to: parsedDate).day ?? 0
        if dayDiff >= -1 {
            return String(format: "%04d-%02d-%02d", y, m, d)
        }

        // If the date is >30 days in the past and the source text did NOT explicitly write that past year,
        // check whether shifting year + 1 lands in the near future (0..210 days ahead).
        let explicitYearMentions = ["\(y)年", "\(y)-", "\(y)/", "\(y)."]
        let explicitlyMentionedPastYear = explicitYearMentions.contains { sourceText.contains($0) }
        if !explicitlyMentionedPastYear {
            var nextComps = comps
            nextComps.year = y + 1
            if let shifted = cal.date(from: nextComps) {
                let shiftedDiff = cal.dateComponents([.day], from: todayStart, to: shifted).day ?? -999
                if (0...210).contains(shiftedDiff) {
                    return String(format: "%04d-%02d-%02d", y + 1, m, d)
                }
            }
        }
        return nil
    }

    private static func isValidDate(_ s: String) -> Bool {
        let parts = s.split(separator: "-")
        guard parts.count == 3,
              parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]),
              (2020...2100).contains(y), (1...12).contains(m), (1...31).contains(d) else {
            return false
        }
        return true
    }

    private static func normalizeHHMM(_ raw: String) -> String? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "：", with: ":")
        let parts = s.split(separator: ":")
        guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]) else { return nil }
        if h == 24 && m == 0 { return "24:00" }
        guard (0...23).contains(h), (0...59).contains(m) else { return nil }
        return String(format: "%02d:%02d", h, m)
    }

    public static func isNearDuplicate(_ a: ExtractedScheduleItem, _ b: ExtractedScheduleItem) -> Bool {
        guard a.date == b.date else { return false }
        let aStart = toMins(a.start), aEnd = toMins(a.end)
        let bStart = toMins(b.start), bEnd = toMins(b.end)
        let overlap = max(0, min(aEnd, bEnd) - max(aStart, bStart))
        let minDur = max(1, min(aEnd - aStart, bEnd - bStart))
        let overlapRatio = Double(overlap) / Double(minDur)
        let startDiff = abs(aStart - bStart)
        let timeClose = (aStart == bStart && aEnd == bEnd) || (overlapRatio >= 0.6 && startDiff <= 30)
        guard timeClose else { return false }
        return isSimilarTitle(a.title, b.title)
    }

    public static func isSimilarTitle(_ a: String, _ b: String) -> Bool {
        let na = normalizeTitle(a)
        let nb = normalizeTitle(b)
        if na.isEmpty || nb.isEmpty { return false }
        if na == nb { return true }
        if min(na.count, nb.count) >= 2 && (na.contains(nb) || nb.contains(na)) {
            return true
        }
        if bigramDice(na, nb) >= 0.40 { return true }
        let sa = Set(na), sb = Set(nb)
        let charInter = sa.intersection(sb).count
        let charOverlap = Double(charInter) / Double(max(1, min(sa.count, sb.count)))
        return charInter >= 3 && charOverlap >= 0.60
    }

    private static func normalizeTitle(_ raw: String) -> String {
        let scalars = raw.lowercased().unicodeScalars.filter { s in
            CharacterSet.alphanumerics.contains(s) || (0x4E00...0x9FFF).contains(s.value)
        }
        return String(String.UnicodeScalarView(scalars))
    }

    private static func bigramDice(_ a: String, _ b: String) -> Double {
        let ac = Array(a), bc = Array(b)
        if ac.count < 2 || bc.count < 2 {
            let aset = Set(ac), bset = Set(bc)
            let inter = aset.intersection(bset).count
            return Double(2 * inter) / Double(max(1, aset.count + bset.count))
        }
        var ab = Set<String>()
        for i in 0..<(ac.count - 1) { ab.insert("\(ac[i])\(ac[i + 1])") }
        var bb = Set<String>()
        for i in 0..<(bc.count - 1) { bb.insert("\(bc[i])\(bc[i + 1])") }
        let inter = ab.intersection(bb).count
        return Double(2 * inter) / Double(max(1, ab.count + bb.count))
    }

    private static func preferRicherItem(_ a: ExtractedScheduleItem, _ b: ExtractedScheduleItem) -> ExtractedScheduleItem {
        let bestAction: ExtractedAction = (a.action == .autoConfirmed || b.action == .autoConfirmed) ? .autoConfirmed : a.action
        let bestTitle = b.title.count > a.title.count ? b.title : a.title
        let bestLoc = (!b.location.isEmpty && b.location != "待定" && (a.location.isEmpty || a.location == "待定")) ? b.location : a.location
        let bestNotes = b.notes.count > a.notes.count ? b.notes : a.notes
        let bestSlot = (a.slotStatus == "busy" || b.slotStatus == "busy") ? "busy" : a.slotStatus
        return ExtractedScheduleItem(
            title: bestTitle,
            date: a.date,
            start: a.start,
            end: a.end,
            slotStatus: bestSlot,
            location: bestLoc,
            notes: bestNotes,
            confidence: max(a.confidence, b.confidence),
            action: bestAction,
            decisionReason: b.decisionReason.count > a.decisionReason.count ? b.decisionReason : a.decisionReason
        )
    }

    public static func resolveSlotStatus(rawSlot: String, title: String, notes: String = "") -> String {
        guard rawSlot.lowercased() == "tentative" else { return "busy" }
        let hay = "\(title) \(notes)".lowercased()
        let highFocusKeywords = [
            "竞赛", "比赛", "大赛", "新生赛", "热身赛", "初赛", "复赛", "决赛", "联赛", "挑战赛",
            "考试", "测验", "期中", "期末", "补考", "笔试", "机考", "模考", "小测",
            "面试", "答辩", "开题", "预答辩", "评审", "考核",
            "班会", "例会", "组会", "开会", "会议", "研讨会",
            "上课", "实验课", "上机", "实训", "体测", "体检",
            "exam", "contest", "competition", "interview", "defense", "meeting"
        ]
        if highFocusKeywords.contains(where: { hay.contains($0) }) {
            return "busy"
        }
        return "tentative"
    }

    private static func toMins(_ hhmm: String) -> Int {
        let parts = hhmm.split(separator: ":")
        guard parts.count == 2, let h = Int(parts[0]), let m = Int(parts[1]) else { return 0 }
        return h * 60 + m
    }
}

private extension Double {
    func clamped(to range: ClosedRange<Double>) -> Double {
        min(range.upperBound, max(range.lowerBound, self))
    }
}
