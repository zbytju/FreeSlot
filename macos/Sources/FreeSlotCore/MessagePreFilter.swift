import Foundation

public struct PreFilterDecision: Equatable {
    public let shouldProcess: Bool
    public let shouldFetchFullText: Bool
    public let reason: String
}

/// Zero-token local pre-filter and truncation detector for WeChat notifications.
public enum MessagePreFilter {

    private static let noticeKeywords: [String] = [
        "通知", "公告", "班会", "考试", "测验", "答辩", "面试", "会议", "例会", "组会",
        "讲座", "报告会", "宣讲", "培训", "活动", "报名", "集合", "签到", "值班",
        "截止", "ddl", "提交", "安排", "日程", "改期", "调课", "补课", "停课", "上课",
        "聚餐", "约饭", "出发", "彩排", "比赛", "志愿", "实践", "体检", "拍照", "合照",
        "@所有人", "@all", "【", "全体",
        "notice", "announcement", "meeting", "exam", "quiz", "deadline", "lecture",
        "seminar", "interview", "presentation", "schedule", "event", "reminder"
    ]

    private static let timeRegexPatterns: [String] = [
        "\\d{1,2}\\s*[:：]\\s*\\d{2}",
        "\\d{1,2}\\s*月\\s*\\d{1,2}\\s*[日号]",
        "\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}",
        "(今天|明天|后天|大后天|今晚|明晚|明早|本周|下周|周[一二三四五六日天]|星期[一二三四五六日天])",
        "(上午|中午|下午|晚上|晚间|傍晚|凌晨)\\s*[0-9一二三四五六七八九十两]{1,2}\\s*点",
        "[0-9一二三四五六七八九十两]{1,2}\\s*点\\s*(半|[0-9]{1,2}分)?",
        "\\b\\d{1,2}(:\\d{2})?\\s*(am|pm)\\b",
        "\\b(today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b"
    ]

    private static let compiledTimeRegexes: [NSRegularExpression] = timeRegexPatterns.compactMap {
        try? NSRegularExpression(pattern: $0, options: [.caseInsensitive])
    }

    private static let trivialChatterSet: Set<String> = [
        "收到", "好的", "好", "ok", "okay", "谢谢", "感谢", "哈哈", "哈哈哈", "嗯", "嗯嗯",
        "行", "可以", "没问题", "已阅", "点赞", "👍", "[动画表情]", "[语音]", "[语音通话]",
        "[视频通话]", "[红包]", "[转账]", "撤回了一条消息"
    ]

    private static let blessingOrCasualKeywords: [String] = [
        "新年快乐", "元旦快乐", "春节快乐", "中秋快乐", "端午快乐", "国庆快乐", "圣诞快乐",
        "生日快乐", "节日快乐", "除夕快乐", "跨年快乐", "祝大家", "祝各位", "祝福",
        "万事如意", "身体健康", "心想事成", "阖家幸福", "步步高升", "顺顺利利",
        "happy new year", "merry christmas", "happy birthday"
    ]

    /// Evaluate whether a sender is permitted under the user's blacklist/whitelist settings.
    public static func isSenderAllowed(_ sender: String, config: AppConfig) -> Bool {
        let normalized = sender.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        switch config.filterMode {
        case .allWithBlacklist:
            let blocked = config.blacklistSenders
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
                .filter { !$0.isEmpty }
            return !blocked.contains { normalized.contains($0) }
        case .whitelistOnly:
            let allowed = config.whitelistSenders
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
                .filter { !$0.isEmpty }
            if allowed.isEmpty { return false }
            return allowed.contains { normalized.contains($0) }
        }
    }

    private static let imageLeadKeywords: [String] = [
        "见图", "看图", "如图", "下图", "上图", "海报", "长图", "截图", "附件", "详情见",
        "通知", "公告", "班会", "考试", "测验", "答辩", "面试", "会议", "讲座", "活动",
        "报名", "安排", "日程", "课表", "时间表", "schedule", "poster", "notice", "exam", "meeting"
    ]

    public static func isImagePlaceholder(_ raw: String) -> Bool {
        let lower = stripGroupSenderPrefix(raw).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return lower == "[图片]" || lower.hasPrefix("[图片]") || lower.contains("[图片]") ||
               lower == "[image]" || lower.hasPrefix("[image]") || lower.contains("[image]") ||
               lower == "[photo]" || lower.hasPrefix("[photo]") || lower.contains("[photo]") ||
               lower == "[picture]" || lower.contains("[picture]")
    }

    public static func hasImageLeadSignal(in messages: [String]) -> Bool {
        for raw in messages {
            let body = stripGroupSenderPrefix(raw).lowercased()
            if imageLeadKeywords.contains(where: { body.contains($0.lowercased()) }) || hasTimeSignal(body) {
                return true
            }
        }
        return false
    }

    /// Inspect a WeChat notification preview before spending any LLM tokens or switching windows.
    public static func evaluate(
        sender: String,
        previewText: String,
        config: AppConfig,
        contextBefore: [String] = []
    ) -> PreFilterDecision {
        guard isSenderAllowed(sender, config: config) else {
            return PreFilterDecision(shouldProcess: false, shouldFetchFullText: false, reason: "会话已按过滤名单跳过")
        }

        let trimmed = previewText.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            return PreFilterDecision(shouldProcess: false, shouldFetchFullText: false, reason: "空消息")
        }

        // Strip leading "发送人: " prefix commonly added in group chat notifications
        let bodyOnly = stripGroupSenderPrefix(trimmed)
        let lowerBody = bodyOnly.lowercased()

        if bodyOnly == "你收到了一条消息" || bodyOnly.contains("发来了一条消息") {
            return PreFilterDecision(
                shouldProcess: false,
                shouldFetchFullText: false,
                reason: "微信未开启「通知显示消息详情」"
            )
        }

        if trivialChatterSet.contains(lowerBody) || lowerBody.hasSuffix("撤回了一条消息") {
            return PreFilterDecision(shouldProcess: false, shouldFetchFullText: false, reason: "常规短回复/非日程消息")
        }

        let isImage = isImagePlaceholder(bodyOnly)
        let hasNoticeKeyword = noticeKeywords.contains { lowerBody.contains($0.lowercased()) }
        let hasTimeCue = hasTimeSignal(bodyOnly)
        let isHolidayBlessing = !hasNoticeKeyword && !hasTimeCue &&
            blessingOrCasualKeywords.contains { lowerBody.contains($0.lowercased()) }
        if isHolidayBlessing {
            return PreFilterDecision(
                shouldProcess: false,
                shouldFetchFullText: false,
                reason: "节日祝福/日常寒暄（0 Token 过滤，不唤醒屏幕）"
            )
        }

        let looksTruncated = isLikelyTruncated(bodyOnly)
        let hasExplicitEllipsis = hasExplicitTruncationSuffix(bodyOnly)
        let linkedToPriorNotice = isImage && hasImageLeadSignal(in: contextBefore)

        // Decide whether we need to open WeChat and copy the full message / OCR image
        // Only wake/switch WeChat on a keywordless message if it is genuinely truncated with ellipsis
        let needsFull = config.autoSwitchWeChatForLongText && (
            ((hasNoticeKeyword || hasTimeCue) && looksTruncated) ||
            hasExplicitEllipsis ||
            (isImage && (hasNoticeKeyword || linkedToPriorNotice || config.filterMode == .whitelistOnly)) ||
            (hasNoticeKeyword && !hasTimeCue && bodyOnly.count >= 18) ||
            (bodyOnly.count >= 52 && (hasNoticeKeyword || hasTimeCue))
        )

        if !config.enableLocalPreFilter {
            return PreFilterDecision(shouldProcess: true, shouldFetchFullText: needsFull, reason: "未启用本地预筛，直接交 AI")
        }

        if hasNoticeKeyword || hasTimeCue || hasExplicitEllipsis {
            let reason: String
            if hasExplicitEllipsis || ((hasNoticeKeyword || hasTimeCue) && looksTruncated) {
                reason = "检测到长文/截断通知，准备抓取全文"
            } else if hasNoticeKeyword && hasTimeCue {
                reason = "命中日程关键词与时间线索"
            } else if hasNoticeKeyword {
                reason = "命中重要通知关键词"
            } else {
                reason = "命中日期/时间线索"
            }
            return PreFilterDecision(shouldProcess: true, shouldFetchFullText: needsFull, reason: reason)
        }

        if linkedToPriorNotice {
            return PreFilterDecision(
                shouldProcess: true,
                shouldFetchFullText: config.autoSwitchWeChatForLongText,
                reason: "前文含通知/日程线索，关联图片将自动 OCR 提炼"
            )
        }

        if isImage && config.filterMode == .whitelistOnly {
            return PreFilterDecision(shouldProcess: true, shouldFetchFullText: config.autoSwitchWeChatForLongText, reason: "白名单图片通知")
        }

        return PreFilterDecision(shouldProcess: false, shouldFetchFullText: false, reason: "无时间或日程特征（0 Token 过滤）")
    }

    public static func stripGroupSenderPrefix(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        // Group notification often looks like "张三: 明天下午开班会"
        if let colonRange = trimmed.range(of: ": ") ?? trimmed.range(of: "：") {
            let prefixLen = trimmed.distance(from: trimmed.startIndex, to: colonRange.lowerBound)
            if (1...28).contains(prefixLen) {
                let candidate = String(trimmed[colonRange.upperBound...]).trimmingCharacters(in: .whitespacesAndNewlines)
                if !candidate.isEmpty {
                    return candidate
                }
            }
        }
        return trimmed
    }

    public static func hasTimeSignal(_ text: String) -> Bool {
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        return compiledTimeRegexes.contains { $0.firstMatch(in: text, options: [], range: range) != nil }
    }

    public static func hasExplicitTruncationSuffix(_ text: String) -> Bool {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return t.hasSuffix("...") || t.hasSuffix("…") || t.hasSuffix("……")
    }

    public static func isLikelyTruncated(_ text: String) -> Bool {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if hasExplicitTruncationSuffix(t) {
            return true
        }
        // A complete message ending in terminal punctuation is NOT truncated unless unusually long
        let terminalPunctuation: Set<Character> = ["。", "！", "？", "!", "?", "」", "』", "”", ")"]
        let endsCleanly = t.last.map { terminalPunctuation.contains($0) } ?? false
        if t.count >= 110 && !endsCleanly {
            return true
        }
        if t.contains("\n") && t.count >= 75 && !endsCleanly {
            return true
        }
        return false
    }

    /// Build a short stable anchor prefix used by Vision OCR to locate the exact bubble in WeChat.
    public static func extractBubbleAnchor(from previewText: String) -> String {
        let body = stripGroupSenderPrefix(previewText)
            .replacingOccurrences(of: "\n", with: " ")
            .replacingOccurrences(of: "...", with: "")
            .replacingOccurrences(of: "…", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if body.count <= 24 { return body }
        return String(body.prefix(24))
    }
}
