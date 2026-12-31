import Foundation
import FreeSlotCore

func expect(_ condition: Bool, _ msg: String) {
    if !condition {
        fputs("FAIL: \(msg)\n", stderr)
        exit(1)
    }
}

// 1. BindUriParser tests
let bind = BindUriParser.parse("freeslot://bind?endpoint=https%3A%2F%2Fexample.org%2Fapi%2Fschedule%2Fsync&token=fs_test123&page=https%3A%2F%2Fexample.org%2Fschedule%2F")
expect(bind != nil, "BindUriParser should parse valid URI")
expect(bind?.endpoint == "https://example.org/api/schedule/sync", "Endpoint mismatch")
expect(bind?.token == "fs_test123", "Token mismatch")
expect(BindUriParser.derivePingEndpoint(from: bind!.endpoint) == "https://example.org/api/schedule/ping", "Ping endpoint mismatch")
expect(BindUriParser.deriveInboxEndpoint(from: bind!.endpoint) == "https://example.org/api/schedule/inbox", "Inbox endpoint mismatch")

// 2. Local zero-token pre-filter & long-text truncation detection
var cfg = AppConfig()
let dChatter = MessagePreFilter.evaluate(sender: "同学群", previewText: "张三: 收到", config: cfg)
expect(!dChatter.shouldProcess, "Trivial chatter should be skipped with 0 tokens")

let dShortMeeting = MessagePreFilter.evaluate(sender: "班群", previewText: "班长: 明天下午14:30在201开班会", config: cfg)
expect(dShortMeeting.shouldProcess, "Short meeting notice should be processed")
expect(!dShortMeeting.shouldFetchFullText, "Short complete notice should NOT trigger WeChat window switch")

let dLongNotice = MessagePreFilter.evaluate(
    sender: "项目通知群",
    previewText: "负责人: 【重要通知】各位成员好，关于本阶段综合评审与全体会议安排，请大家仔细阅读以下要求...",
    config: cfg
)
expect(dLongNotice.shouldProcess, "Truncated long notice should be processed")
expect(dLongNotice.shouldFetchFullText, "Truncated long notice should trigger WeChat full-text fetch")

let anchor = MessagePreFilter.extractBubbleAnchor(from: "负责人: 【重要通知】各位成员好，关于本阶段综合评审...")
expect(anchor.hasPrefix("【重要通知】"), "Anchor should strip group sender prefix")

// Blacklist & Whitelist tests
cfg.blacklistSenders = ["闲聊"]
let dBlocked = MessagePreFilter.evaluate(sender: "周末闲聊群", previewText: "明天下午3点开会", config: cfg)
expect(!dBlocked.shouldProcess, "Blacklisted group must be ignored")

cfg.filterMode = .whitelistOnly
cfg.whitelistSenders = ["通知群"]
let dNotWhitelisted = MessagePreFilter.evaluate(sender: "普通朋友", previewText: "明天下午3点开会", config: cfg)
expect(!dNotWhitelisted.shouldProcess, "Non-whitelisted sender must be ignored in whitelist mode")
let dWhitelisted = MessagePreFilter.evaluate(sender: "年级通知群", previewText: "明天下午3点开班会", config: cfg)
expect(dWhitelisted.shouldProcess, "Whitelisted sender should pass")

// 3. AI JSON parsing (including <think> strip, code fence strip, multi-item auto_confirmed + pending)
let sampleAIOutput = """
<think>
Analyzing meeting and optional salon...
</think>
```json
{
  "isSchedule": true,
  "needsFullText": false,
  "summary": "提炼出 1 条必参加班会和 1 条可选沙龙",
  "items": [
    {
      "title": "期末总结班会",
      "date": "2027-01-05",
      "start": "14:30",
      "end": "15:30",
      "slotStatus": "busy",
      "location": "B座201",
      "notes": "全员必须参加",
      "confidence": 0.96,
      "action": "auto_confirmed",
      "decisionReason": "明确要求全员参加的班会"
    },
    {
      "title": "开源技术分享沙龙",
      "date": "2027-01-09",
      "start": "19:00",
      "end": "20:30",
      "slotStatus": "tentative",
      "location": "活动中心",
      "notes": "自愿报名",
      "confidence": 0.72,
      "action": "pending",
      "decisionReason": "可选活动，需本人决定是否参加"
    }
  ]
}
```
"""

do {
    let parsed = try AIScheduleExtractor.parseResponseJSON(sampleAIOutput)
    expect(parsed.isSchedule, "Should recognize schedule")
    expect(!parsed.needsFullText, "Should not need full text")
    expect(parsed.items.count == 2, "Expected 2 items")
    expect(parsed.items[0].action == .autoConfirmed, "First item should be auto_confirmed")
    expect(parsed.items[1].action == .pending, "Second item should be pending")
    expect(parsed.items[1].slotStatus == "tentative", "Second item should be tentative")
} catch {
    expect(false, "AI JSON parse threw: \(error)")
}

// 4. English pre-filter & midnight end-time normalization
cfg = AppConfig()
let dEnglish = MessagePreFilter.evaluate(sender: "Project Team", previewText: "Alice: Meeting tomorrow at 3pm in Room 302", config: cfg)
expect(dEnglish.shouldProcess, "English meeting notice should pass pre-filter")

let midnightJSON = """
{"isSchedule":true,"needsFullText":false,"summary":"晚间活动","items":[{"title":"晚间线上研讨","date":"2027-01-10","start":"22:30","end":"00:00","slotStatus":"busy","location":"","notes":"","confidence":0.9,"action":"auto_confirmed","decisionReason":"明确时间"}]}
"""
do {
    let parsedMid = try AIScheduleExtractor.parseResponseJSON(midnightJSON)
    expect(parsedMid.items.count == 1 && parsedMid.items[0].end == "24:00", "Midnight 00:00 end should normalize to 24:00")
} catch {
    expect(false, "Midnight JSON parse threw: \(error)")
}

// 5. Cross-year date hallucination auto-correction (2026-12-31 + "1月4日" -> 2027-01-04)
var gCal = Calendar(identifier: .gregorian)
gCal.timeZone = TimeZone(identifier: "Asia/Shanghai")!
let dec31 = gCal.date(from: DateComponents(year: 2026, month: 12, day: 31, hour: 10, minute: 52))!
let crossYearJSON = """
{"isSchedule":true,"needsFullText":false,"summary":"全体班会","items":[{"title":"全体班会","date":"2026-01-04","start":"09:00","end":"10:00","slotStatus":"busy","location":"待定","notes":"","confidence":0.95,"action":"auto_confirmed","decisionReason":"必须参加"}]}
"""
do {
    let fixed = try AIScheduleExtractor.parseResponseJSON(
        crossYearJSON,
        referenceDate: dec31,
        sourceText: "定于下周一（1月4日）上午9:00召开全体班会",
        timeZone: gCal.timeZone
    )
    expect(fixed.items.count == 1 && fixed.items[0].date == "2027-01-04", "Cross-year 2026-01-04 on 2026-12-31 should auto-fix to 2027-01-04")
} catch {
    expect(false, "Cross-year parse threw: \(error)")
}

// 6. HistoryStore disk roundtrip persistence
let tmpHist = FileManager.default.temporaryDirectory.appendingPathComponent("freeslot-test-history-\(UUID().uuidString).json")
let histStore = HistoryStore(fileURL: tmpHist)
let sampleHistory = PersistedHistory(
    records: [CaptureRecord(sender: "班群", previewText: "明天下午开会", fullText: "明天下午开会", state: .uploadedAutoConfirmed, statusDetail: "已同步")],
    rawEvents: [RawNotificationEvent(sender: "班群", previewText: "明天下午开会", sourceChannel: "usernoted", passedPreFilter: true, reason: "命中关键词")],
    lastSeenUsernotedRowId: 42
)
histStore.save(sampleHistory)
let loadedHistory = histStore.load()
try? FileManager.default.removeItem(at: tmpHist)
expect(loadedHistory.records.count == 1 && loadedHistory.rawEvents.count == 1 && loadedHistory.lastSeenUsernotedRowId == 42, "HistoryStore should persist and reload records, rawEvents, and rowId")

// 7. Legacy config/history forward-compatibility & before/after context prompt formatting
let legacyCfgJSON = """
{"aiApiKey":"sk-keep-me","aiBaseURL":"https://api.deepseek.com/v1","aiModel":"deepseek-chat","aiProvider":"deepseek","syncEndpoint":"https://example.org/api/schedule/sync","syncToken":"fs_keep"}
""".data(using: .utf8)!
do {
    let decodedLegacy = try JSONDecoder().decode(AppConfig.self, from: legacyCfgJSON)
    expect(decodedLegacy.aiApiKey == "sk-keep-me" && decodedLegacy.syncToken == "fs_keep", "Legacy AppConfig must keep existing keys")
    expect(decodedLegacy.enableContextWindow == true && decodedLegacy.followUpWaitSeconds == 8.0, "Legacy AppConfig should default new context settings")
} catch {
    expect(false, "Legacy AppConfig decode failed: \(error)")
}

let ctxPrompt = AIScheduleExtractor.buildUserPrompt(
    sender: "项目通知群",
    messageText: "明天上午9点全体会议",
    contextBefore: ["各位成员注意一下", "主讲人想跟大家提前同步进度"],
    contextAfter: ["地点在B座201", "大概开1小时，全员必须参加"]
)
expect(ctxPrompt.contains("【前文参考") && ctxPrompt.contains("1. 各位成员注意一下") && ctxPrompt.contains("2. 主讲人想跟大家提前同步进度"), "Prompt should include 2 before-context messages")
expect(ctxPrompt.contains("【后文补充") && ctxPrompt.contains("1. 地点在B座201") && ctxPrompt.contains("2. 大概开1小时，全员必须参加"), "Prompt should include 2 after-context messages")

// 8. Multi-schedule separation & near-duplicate merge within a single message
let multiJSON = """
{"isSchedule":true,"needsFullText":false,"summary":"拆分为 3 条独立日程","items":[
  {"title":"高等数学期末考试","date":"2027-01-06","start":"09:00","end":"11:00","slotStatus":"busy","location":"待定","notes":"","confidence":0.95,"action":"auto_confirmed","decisionReason":"必考"},
  {"title":"高等数学期末考试（A卷）","date":"2027-01-06","start":"09:00","end":"11:00","slotStatus":"busy","location":"A座101","notes":"带计算器","confidence":0.98,"action":"auto_confirmed","decisionReason":"近重复带更全地点"},
  {"title":"大学物理期末考试","date":"2027-01-06","start":"14:30","end":"16:30","slotStatus":"busy","location":"A座205","notes":"","confidence":0.97,"action":"auto_confirmed","decisionReason":"必考"},
  {"title":"迎新晚会自愿报名","date":"2027-01-08","start":"19:00","end":"21:00","slotStatus":"tentative","location":"大礼堂","notes":"自愿","confidence":0.7,"action":"pending","decisionReason":"可选活动"}
]}
"""
do {
    let parsedMulti = try AIScheduleExtractor.parseResponseJSON(multiJSON, referenceDate: dec31, timeZone: gCal.timeZone)
    expect(parsedMulti.items.count == 3, "Should separate 3 distinct schedules and merge near-duplicate")
    expect(parsedMulti.items[0].location == "A座101" && parsedMulti.items[0].title == "高等数学期末考试（A卷）", "Near-duplicate merge should keep richer title and location")
    expect(parsedMulti.items[0].action == .autoConfirmed && parsedMulti.items[1].action == .autoConfirmed && parsedMulti.items[2].action == .pending, "Each separated item should keep its independent action")
} catch {
    expect(false, "Multi-schedule parse threw: \(error)")
}

// 9. Context-linked image notification (ZH + EN [Image])
cfg = AppConfig()
let dRandomImg = MessagePreFilter.evaluate(sender: "朋友", previewText: "[Image]", config: cfg, contextBefore: ["哈哈哈哈哈"])
expect(!dRandomImg.shouldProcess, "Random [Image] with no notice context should be skipped in all-mode")
let dNoticeImg = MessagePreFilter.evaluate(sender: "班群", previewText: "班长: [Image]", config: cfg, contextBefore: ["明天班会安排见下图"])
expect(dNoticeImg.shouldProcess && dNoticeImg.shouldFetchFullText, "Context-linked [Image] after notice message should trigger OCR fetch")

// 10. Unlimited SQLite ChatArchiveDatabase (legacy JSON migration + zero expiration + time-range query + summaries)
let tmpDir = FileManager.default.temporaryDirectory.appendingPathComponent("freeslot-test-db-\(UUID().uuidString)", isDirectory: true)
try? FileManager.default.createDirectory(at: tmpDir, withIntermediateDirectories: true)
let legacyJSON = tmpDir.appendingPathComponent("chat_archive.json")
let dbPath = tmpDir.appendingPathComponent("chat_archive.sqlite")
let nowRef = Date()
let twoYearsAgo = nowRef.addingTimeInterval(-730 * 86400)
let mOld = ArchivedChatMessage(sender: "测试项目群", text: "两年前的历史消息也必须永久保留", timestamp: twoYearsAgo, usernotedRowId: 99)
let m1 = ArchivedChatMessage(sender: "测试项目群", text: "张三: 明天下午 3 点开进度评审", timestamp: nowRef.addingTimeInterval(-1800), usernotedRowId: 101)
let m2 = ArchivedChatMessage(sender: "测试项目群", text: "李四: 地点改到 205 会议室", timestamp: nowRef.addingTimeInterval(-1200), usernotedRowId: 102)
let s1 = GroupSummaryRecord(
    groupName: "测试项目群",
    startTime: nowRef.addingTimeInterval(-3600),
    endTime: nowRef,
    messageCount: 2,
    summaryMarkdown: "### 一句话总览\n确认明天下午 3 点在 205 开进度评审。",
    sourceTranscript: "[10:00] 张三: 明天下午 3 点开进度评审"
)
ChatArchiveStore(fileURL: legacyJSON).save(PersistedChatArchive(messages: [m1], summaries: [s1]))
let sqlArchive = ChatArchiveDatabase(dbURL: dbPath, legacyJSONURL: legacyJSON)
sqlArchive.bulkUpsertMessages([mOld, m1, m2])
// Upgrade m1 text with longer full-text OCR content -> should update in-place without duplicating
sqlArchive.upsertMessage(ArchivedChatMessage(sender: "测试项目群", text: "张三: 明天下午 3 点开进度评审，请全员带电脑参加并汇报进度", timestamp: nowRef.addingTimeInterval(-1800), usernotedRowId: 101))

expect(sqlArchive.totalMessageCount() == 3, "SQLite archive should keep ALL messages including 2-year-old ones with dedup (got \(sqlArchive.totalMessageCount()))")
expect(sqlArchive.listSummaries().count == 1, "SQLite archive should migrate legacy summaries")
let rangeMsgs = sqlArchive.queryMessages(groupQuery: "测试项目群", start: nowRef.addingTimeInterval(-3600), end: nowRef)
expect(rangeMsgs.count == 2 && rangeMsgs[0].text.contains("带电脑参加"), "Range query should return chronological messages with upgraded full text")
try? FileManager.default.removeItem(at: tmpDir)

let builtSum = AIScheduleExtractor.buildGroupSummaryPrompts(
    groupName: "测试项目群",
    startTime: nowRef.addingTimeInterval(-3600),
    endTime: nowRef,
    messages: [m2, m1],
    customFocus: "会议地点在哪？"
)
expect(builtSum.user.contains("测试项目群") && builtSum.user.contains("会议地点在哪？"), "Summary user prompt should contain group name and focus")
expect(builtSum.transcript.range(of: "进度评审")!.lowerBound < builtSum.transcript.range(of: "205 会议室")!.lowerBound, "Transcript should be sorted chronologically")

// 11. High-focus events (competitions, exams, interviews, meetings) must never be downgraded to tentative even when pending
let contestPendingJSON = """
{"isSchedule":true,"needsFullText":false,"summary":"算法程序设计竞赛","items":[
  {"title":"算法程序设计竞赛","date":"2027-01-03","start":"18:30","end":"22:00","slotStatus":"tentative","location":"实验楼302","notes":"自愿报名参加","confidence":0.85,"action":"pending","decisionReason":"自愿参加"}
]}
"""
do {
    let parsedContest = try AIScheduleExtractor.parseResponseJSON(contestPendingJSON, referenceDate: dec31, timeZone: gCal.timeZone)
    expect(parsedContest.items.count == 1, "Expected 1 contest item")
    expect(parsedContest.items[0].action == .pending, "Contest should keep pending action")
    expect(parsedContest.items[0].slotStatus == "busy", "Competition must be promoted to busy, never tentative")
} catch {
    expect(false, "Contest pending parse threw: \(error)")
}

// 12. Long holiday blessing without schedule/time keywords must NOT trigger display wake / full-text fetch
cfg = AppConfig()
let dNewYear = MessagePreFilter.evaluate(
    sender: "社团总群",
    previewText: "张三: 祝大家新年快乐呀！[Party][Party][Party]感谢大家一路并肩，一起记录美好、传递声音。新的一年，愿我们在每一次创作中遇见更好的自己！",
    config: cfg
)
expect(!dNewYear.shouldProcess && !dNewYear.shouldFetchFullText, "Long holiday blessing must be 0-token skipped and never wake display")

print("PASS: All FreeSlotCoreSelfTest assertions passed!")
