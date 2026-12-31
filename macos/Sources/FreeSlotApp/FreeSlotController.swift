import AppKit
import Foundation
import FreeSlotCore
import UserNotifications

@MainActor
final class FreeSlotController: ObservableObject {

    @Published var config: AppConfig
    @Published var permissions: PermissionDiagnostics = NotificationWatcher.inspectPermissions()
    @Published var channelProbe: WatcherChannelProbe?
    @Published var rawEvents: [RawNotificationEvent] = []
    @Published var records: [CaptureRecord] = []
    @Published var cloudInboxItems: [CloudInboxItem] = []
    @Published var totalArchivedMessageCount: Int = 0
    @Published var knownGroups: [GroupChatSummaryInfo] = []
    @Published var groupSummaries: [GroupSummaryRecord] = []
    @Published var isSummarizingGroup: Bool = false
    @Published var queuedCount: Int = 0
    @Published var isProcessingQueue: Bool = false
    @Published var statusBanner: String = "就绪"
    @Published var isTestingAI: Bool = false
    @Published var isTestingCloud: Bool = false

    private let watcher = NotificationWatcher()
    private let fetcher = WeChatFullTextFetcher()
    private let extractor = AIScheduleExtractor()
    private let cloud = CloudInboxClient()

    private struct QueuedJob {
        let recordId: String
        let message: IncomingWeChatMessage
        let shouldFetchFullText: Bool
        var contextBefore: [String]
        var contextAfter: [String]
    }

    private final class FollowUpCollector {
        let recordId: String
        let message: IncomingWeChatMessage
        var shouldFetchFullText: Bool
        var hasFollowUpImage: Bool = false
        let contextBefore: [String]
        var afterMessages: [String] = []
        var flushTask: Task<Void, Never>?

        init(recordId: String, message: IncomingWeChatMessage, shouldFetchFullText: Bool, contextBefore: [String]) {
            self.recordId = recordId
            self.message = message
            self.shouldFetchFullText = shouldFetchFullText
            self.contextBefore = contextBefore
        }
    }

    private var jobQueue: [QueuedJob] = []
    private var queueLoopTask: Task<Void, Never>?
    private var lastSeenUsernotedRowId: Int64 = 0
    private var inboxRefreshTimer: Timer?
    private var recentBySender: [String: [(text: String, at: Date)]] = [:]
    private var activeFollowUpCollectors: [String: FollowUpCollector] = [:]

    init() {
        self.config = ConfigStore.shared.load()
        let saved = HistoryStore.shared.load()
        self.rawEvents = saved.rawEvents
        self.lastSeenUsernotedRowId = saved.lastSeenUsernotedRowId
        self.groupSummaries = ChatArchiveDatabase.shared.listSummaries()
        self.totalArchivedMessageCount = ChatArchiveDatabase.shared.totalMessageCount()
        self.knownGroups = ChatArchiveDatabase.shared.knownGroups()
        self.records = saved.records.map { rec in
            var copy = rec
            switch copy.state {
            case .queued, .waitingIdle, .fetchingFullText, .analyzingAI:
                copy.state = .failed
                copy.statusDetail = "上次应用退出时任务中断，可点击重试"
            default:
                break
            }
            return copy
        }

        watcher.onWeChatNotification = { [weak self] msg in
            Task { @MainActor in
                self?.handleIncomingMessage(msg)
            }
        }
        watcher.onUsernotedRowIdChanged = { [weak self] rowId in
            Task { @MainActor in
                guard let self, rowId > self.lastSeenUsernotedRowId else { return }
                self.lastSeenUsernotedRowId = rowId
                self.persistHistory()
            }
        }
        requestLocalNotificationPermission()
        applyMonitoringState()
        runChannelProbe()
        syncChatArchiveFromUsernoted()
        startInboxRefreshTimer()
        if config.isCloudBound {
            Task { await refreshCloudInbox() }
        }
    }

    private func startInboxRefreshTimer() {
        inboxRefreshTimer?.invalidate()
        inboxRefreshTimer = Timer.scheduledTimer(withTimeInterval: 300, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.config.isCloudBound else { return }
                await self.refreshCloudInbox()
            }
        }
    }

    private func persistHistory() {
        let snapshot = PersistedHistory(
            records: records,
            rawEvents: rawEvents,
            lastSeenUsernotedRowId: lastSeenUsernotedRowId
        )
        HistoryStore.shared.save(snapshot)
    }

    private func refreshArchiveMetadata() {
        totalArchivedMessageCount = ChatArchiveDatabase.shared.totalMessageCount()
        knownGroups = ChatArchiveDatabase.shared.knownGroups()
    }

    /// Permanently archive EVERY captured WeChat message into local SQLite (no count cap, no expiration).
    private func archiveMessage(
        sender: String,
        text: String,
        timestamp: Date,
        sourceChannel: String,
        usernotedRowId: Int64? = nil
    ) {
        let cleanSender = sender.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanText = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanSender.isEmpty, !cleanText.isEmpty,
              cleanSender != "手动输入", cleanSender != "剪贴板快捷提炼" else { return }

        ChatArchiveDatabase.shared.upsertMessage(ArchivedChatMessage(
            sender: cleanSender,
            text: cleanText,
            timestamp: timestamp,
            sourceChannel: sourceChannel,
            usernotedRowId: usernotedRowId
        ))
        refreshArchiveMetadata()
    }

    func syncChatArchiveFromUsernoted() {
        let fromDB = watcher.fetchWeChatMessagesFromUsernoted()
        if !fromDB.isEmpty {
            ChatArchiveDatabase.shared.bulkUpsertMessages(fromDB)
        }
        refreshArchiveMetadata()
    }

    /// Filter permanently archived SQLite messages for a selected group within [start, end].
    func messagesForGroupSummary(groupQuery: String, start: Date, end: Date) -> [ArchivedChatMessage] {
        ChatArchiveDatabase.shared.queryMessages(groupQuery: groupQuery, start: start, end: end)
    }

    func generateGroupSummary(
        groupQuery: String,
        start: Date,
        end: Date,
        extraPastedText: String,
        customFocus: String
    ) async {
        guard config.isAIConfigured else {
            statusBanner = "请先在「AI 引擎」页配置接口与 API Key"
            return
        }
        syncChatArchiveFromUsernoted()
        let matched = messagesForGroupSummary(groupQuery: groupQuery, start: start, end: end)
        let extra = extraPastedText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !matched.isEmpty || !extra.isEmpty else {
            statusBanner = "该群在所选时间段内暂无已捕获通知（若为免打扰群，可在下方粘贴聊天记录后总结）"
            return
        }

        let displayGroup = groupQuery.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "全部已捕获群聊"
            : groupQuery.trimmingCharacters(in: .whitespacesAndNewlines)

        isSummarizingGroup = true
        statusBanner = "正在调用 \(config.aiModel) 总结「\(displayGroup)」（\(matched.count) 条消息）…"
        defer { isSummarizingGroup = false }

        do {
            let res = try await extractor.summarizeGroupMessages(
                groupName: displayGroup,
                startTime: min(start, end),
                endTime: max(start, end),
                messages: matched,
                extraPastedText: extra,
                customFocus: customFocus,
                config: config
            )
            let record = GroupSummaryRecord(
                groupName: displayGroup,
                startTime: min(start, end),
                endTime: max(start, end),
                messageCount: matched.count,
                summaryMarkdown: res.markdown,
                sourceTranscript: res.transcript
            )
            ChatArchiveDatabase.shared.saveSummary(record)
            groupSummaries = ChatArchiveDatabase.shared.listSummaries()
            statusBanner = "已完成「\(displayGroup)」总结（共梳理 \(matched.count) 条消息）"
        } catch {
            statusBanner = "群聊总结失败：\(error.localizedDescription)"
        }
    }

    func deleteGroupSummary(_ id: String) {
        ChatArchiveDatabase.shared.deleteSummary(id: id)
        groupSummaries = ChatArchiveDatabase.shared.listSummaries()
    }

    func extractSchedulesFromSummary(_ summary: GroupSummaryRecord) {
        submitManualText(sender: summary.groupName, text: summary.sourceTranscript)
        statusBanner = "已将「\(summary.groupName)」该时段聊天记录送入日程提炼队列"
    }

    func clearHistory() {
        records.removeAll()
        rawEvents.removeAll()
        persistHistory()
        statusBanner = "已清空本地捕获与探针历史"
    }

    func pullRecentWeChatHistory(limit: Int = 5) {
        let recent = watcher.fetchRecentWeChatNotifications(limit: limit)
        guard !recent.isEmpty else {
            statusBanner = "通知库中暂未读到微信历史记录（请确认完全磁盘访问权限已生效）"
            return
        }
        var added = 0
        for msg in recent.reversed() {
            let exists = rawEvents.contains { $0.sender == msg.sender && $0.previewText == msg.previewText }
            if exists { continue }
            let decision = MessagePreFilter.evaluate(sender: msg.sender, previewText: msg.previewText, config: config)
            let ev = RawNotificationEvent(
                id: msg.id,
                sender: msg.sender,
                previewText: msg.previewText,
                sourceChannel: "usernoted",
                passedPreFilter: decision.shouldProcess,
                reason: "历史回溯 · \(decision.reason)",
                timestamp: msg.receivedAt,
                usernotedRowId: msg.usernotedRowId
            )
            rawEvents.insert(ev, at: 0)
            added += 1
        }
        persistHistory()
        statusBanner = added > 0 ? "已从系统通知库回溯 \(added) 条最近微信通知（可点「强制交 AI」手动提炼）" : "最近 \(recent.count) 条微信通知已在探针列表中"
    }

    func refreshPermissions() {
        permissions = NotificationWatcher.inspectPermissions()
        runChannelProbe()
    }

    func runChannelProbe() {
        let probe = watcher.probeWeChatChannel()
        channelProbe = probe
    }

    func saveConfig(_ newConfig: AppConfig, applyServices: Bool = true) {
        let prevLaunch = config.launchAtLogin
        config = newConfig
        ConfigStore.shared.save(newConfig)
        if applyServices {
            applyMonitoringState()
        }
        if prevLaunch != newConfig.launchAtLogin {
            updateLaunchAgent(enabled: newConfig.launchAtLogin)
        }
    }

    func applyMonitoringState() {
        if config.monitoringEnabled {
            watcher.start(
                enableUsernotedFallback: config.enableUsernotedFallback,
                initialUsernotedRowId: lastSeenUsernotedRowId
            )
            statusBanner = "监听运行中"
        } else {
            watcher.stop()
            statusBanner = "监听已暂停"
        }
    }

    func applyPreset(_ preset: AIProviderPreset) {
        var next = config
        next.aiProvider = preset
        if preset != .custom {
            next.aiBaseURL = preset.defaultBaseURL
            next.aiModel = preset.defaultModel
        }
        saveConfig(next, applyServices: false)
    }

    func importBindURI(_ raw: String) -> Bool {
        guard let parsed = BindUriParser.parse(raw) else {
            statusBanner = "未识别到有效的 freeslot://bind?... 口令"
            return false
        }
        var next = config
        next.syncEndpoint = parsed.endpoint
        next.syncToken = parsed.token
        next.previewPageUrl = parsed.pageUrl
        saveConfig(next, applyServices: false)
        statusBanner = "已导入绑定配置，正在校验云端连接…"
        Task {
            await testCloudConnection()
            await refreshCloudInbox()
        }
        return true
    }

    func testCloudConnection() async {
        guard config.isCloudBound else {
            statusBanner = "请先填写同步地址与 Token，或粘贴 freeslot://bind 口令"
            return
        }
        isTestingCloud = true
        defer { isTestingCloud = false }
        do {
            let res = try await cloud.ping(endpoint: config.syncEndpoint, token: config.syncToken)
            let pCnt = res.pendingInboxCount ?? 0
            statusBanner = "云端连通正常（当前日程 \(res.blockCount ?? 0) 段 · 待确认 \(pCnt) 条）"
        } catch {
            statusBanner = "云端连接失败：\(error.localizedDescription)"
        }
    }

    func testAIConnection() async {
        isTestingAI = true
        defer { isTestingAI = false }
        let res = await extractor.testConnection(config: config)
        switch res {
        case .success(let msg): statusBanner = msg
        case .failure(let err): statusBanner = "AI 连接失败：\(err.localizedDescription)"
        }
    }

    func refreshCloudInbox() async {
        guard config.isCloudBound else { return }
        do {
            let res = try await cloud.listInbox(config: config)
            cloudInboxItems = res.items ?? []
        } catch {
            statusBanner = "拉取云端收件箱失败：\(error.localizedDescription)"
        }
    }

    func performCloudItemAction(itemId: String, action: String) async {
        do {
            _ = try await cloud.performAction(itemId: itemId, action: action, config: config)
            await refreshCloudInbox()
            statusBanner = action == "revert" ? "已撤销该条云端日程" : "已更新云端收件箱状态"
        } catch {
            statusBanner = "操作失败：\(error.localizedDescription)"
        }
    }

    // MARK: - Message Ingestion & Serial Task Queue

    private func normalizedSenderKey(_ sender: String) -> String {
        sender.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    private func recordRecentSenderMessage(sender: String, text: String, at: Date) {
        let key = normalizedSenderKey(sender)
        guard !key.isEmpty, key != "微信消息", key != "微信通知", key != "手动输入" else { return }
        let cutoff = at.addingTimeInterval(-3600)
        var list = (recentBySender[key] ?? []).filter { $0.at >= cutoff }
        if list.last?.text != text {
            list.append((text: text, at: at))
        }
        if list.count > 12 { list = Array(list.suffix(12)) }
        recentBySender[key] = list
    }

    private func gatherBeforeContext(for msg: IncomingWeChatMessage) -> [String] {
        guard config.enableContextWindow else { return [] }
        let key = normalizedSenderKey(msg.sender)
        let cutoff = msg.receivedAt.addingTimeInterval(-1800)
        var combined: [String] = []

        // 1. Query usernoted for persisted preceding 2 messages from the same chat
        let dbCtx = watcher.fetchSurroundingWeChatContext(
            sender: msg.sender,
            anchorText: msg.previewText,
            anchorRowId: msg.usernotedRowId,
            beforeLimit: 2,
            afterLimit: 0
        )
        for t in dbCtx.before {
            if t != msg.previewText && !combined.contains(t) { combined.append(t) }
        }

        // 2. Merge in-memory live sender buffer (catches AX-only messages not yet in usernoted)
        let memRecent = (recentBySender[key] ?? []).filter { $0.at >= cutoff && $0.text != msg.previewText }.map(\.text)
        for t in memRecent.suffix(2) {
            if !combined.contains(t) { combined.append(t) }
        }

        return Array(combined.suffix(2))
    }

    func handleIncomingMessage(_ msg: IncomingWeChatMessage) {
        let senderKey = normalizedSenderKey(msg.sender)
        archiveMessage(
            sender: msg.sender,
            text: msg.effectiveText,
            timestamp: msg.receivedAt,
            sourceChannel: msg.sourceChannel,
            usernotedRowId: msg.usernotedRowId
        )

        // If an active follow-up collector for the SAME sender is waiting for up to 2 follow-up messages,
        // absorb this message as after-context so the AI gets the complete burst without duplicate calls!
        if config.enableContextWindow,
           let collector = activeFollowUpCollectors[senderKey],
           collector.afterMessages.count < 2,
           msg.previewText != collector.message.previewText,
           !collector.afterMessages.contains(msg.previewText) {
            collector.afterMessages.append(msg.previewText)
            if msg.isImageNotice && config.autoSwitchWeChatForLongText {
                collector.hasFollowUpImage = true
                collector.shouldFetchFullText = true
            }
            recordRecentSenderMessage(sender: msg.sender, text: msg.previewText, at: msg.receivedAt)

            let rawEvent = RawNotificationEvent(
                id: msg.id,
                sender: msg.sender,
                previewText: msg.previewText,
                sourceChannel: msg.sourceChannel,
                passedPreFilter: true,
                reason: "已并入同会话后文联想（\(collector.afterMessages.count)/2）",
                timestamp: msg.receivedAt,
                usernotedRowId: msg.usernotedRowId
            )
            rawEvents.insert(rawEvent, at: 0)
            updateRecord(
                collector.recordId,
                contextAfter: collector.afterMessages,
                detail: "已收集同会话后文 \(collector.afterMessages.count)/2 条，准备交 AI 联想提炼…"
            )

            if collector.afterMessages.count >= 2 {
                flushFollowUpCollector(senderKey: senderKey)
            }
            return
        }

        let beforeCtx = gatherBeforeContext(for: msg)
        recordRecentSenderMessage(sender: msg.sender, text: msg.previewText, at: msg.receivedAt)

        let decision = MessagePreFilter.evaluate(
            sender: msg.sender,
            previewText: msg.previewText,
            config: config,
            contextBefore: beforeCtx
        )
        let rawEvent = RawNotificationEvent(
            id: msg.id,
            sender: msg.sender,
            previewText: msg.previewText,
            sourceChannel: msg.sourceChannel,
            passedPreFilter: decision.shouldProcess,
            reason: decision.reason,
            timestamp: msg.receivedAt,
            usernotedRowId: msg.usernotedRowId
        )
        rawEvents.insert(rawEvent, at: 0)
        persistHistory()

        if !decision.shouldProcess {
            statusBanner = "已捕获微信通知（\(msg.sender)），0-Token 预筛跳过：\(decision.reason)"
            return
        }

        // Open a short follow-up collection window (up to followUpWaitSeconds or 2 messages) for live WeChat notifications
        if config.enableContextWindow && config.followUpWaitSeconds >= 1.0 && !senderKey.isEmpty {
            let rec = CaptureRecord(
                id: msg.id,
                sender: msg.sender,
                previewText: msg.previewText,
                fullText: msg.effectiveText,
                contextBefore: beforeCtx,
                contextAfter: [],
                sourceChannel: msg.sourceChannel,
                usedFullTextFetch: false,
                state: .queued,
                statusDetail: "\(decision.reason) · 等待同会话后文补充（最多 2 条 / \(Int(config.followUpWaitSeconds))s）…"
            )
            records.insert(rec, at: 0)
            persistHistory()

            let collector = FollowUpCollector(
                recordId: rec.id,
                message: msg,
                shouldFetchFullText: decision.shouldFetchFullText,
                contextBefore: beforeCtx
            )
            activeFollowUpCollectors[senderKey] = collector
            let waitSec = config.followUpWaitSeconds
            collector.flushTask = Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(waitSec * 1_000_000_000))
                await MainActor.run {
                    self?.flushFollowUpCollector(senderKey: senderKey)
                }
            }
            return
        }

        enqueueMessage(
            msg,
            shouldFetchFullText: decision.shouldFetchFullText,
            initialReason: decision.reason,
            contextBefore: beforeCtx,
            contextAfter: []
        )
    }

    private func flushFollowUpCollector(senderKey: String) {
        guard let collector = activeFollowUpCollectors.removeValue(forKey: senderKey) else { return }
        collector.flushTask?.cancel()
        collector.flushTask = nil

        let ctxCount = collector.contextBefore.count + collector.afterMessages.count
        let reason = ctxCount > 0
            ? "已携带前后文（前 \(collector.contextBefore.count) / 后 \(collector.afterMessages.count) 条），进入处理队列"
            : "等待结束，进入处理队列"
        updateRecord(
            collector.recordId,
            contextBefore: collector.contextBefore,
            contextAfter: collector.afterMessages,
            detail: reason
        )
        let effectiveMsg = collector.hasFollowUpImage
            ? IncomingWeChatMessage(
                id: collector.message.id,
                sender: collector.message.sender,
                previewText: collector.message.previewText,
                fullText: collector.message.fullText,
                receivedAt: collector.message.receivedAt,
                sourceChannel: collector.message.sourceChannel,
                isImageNotice: true,
                usernotedRowId: collector.message.usernotedRowId
            )
            : collector.message
        jobQueue.append(QueuedJob(
            recordId: collector.recordId,
            message: effectiveMsg,
            shouldFetchFullText: collector.shouldFetchFullText,
            contextBefore: collector.contextBefore,
            contextAfter: collector.afterMessages
        ))
        queuedCount = jobQueue.count
        kickQueueProcessor()
    }

    func forceProcessRawEvent(_ ev: RawNotificationEvent) {
        let msg = IncomingWeChatMessage(
            sender: ev.sender,
            previewText: ev.previewText,
            fullText: nil,
            sourceChannel: ev.sourceChannel,
            usernotedRowId: ev.usernotedRowId
        )
        var beforeCtx: [String] = []
        var afterCtx: [String] = []
        if config.enableContextWindow {
            let surrounding = watcher.fetchSurroundingWeChatContext(
                sender: ev.sender,
                anchorText: ev.previewText,
                anchorRowId: ev.usernotedRowId,
                beforeLimit: 2,
                afterLimit: 2
            )
            beforeCtx = surrounding.before
            afterCtx = surrounding.after
        }
        let looksLong = MessagePreFilter.isLikelyTruncated(ev.previewText)
        let ctxHint = (beforeCtx.isEmpty && afterCtx.isEmpty)
            ? "手动放行原始通知，交 AI 提炼"
            : "手动放行（附前 \(beforeCtx.count) / 后 \(afterCtx.count) 条同会话上下文）"
        enqueueMessage(
            msg,
            shouldFetchFullText: looksLong && config.autoSwitchWeChatForLongText,
            initialReason: ctxHint,
            contextBefore: beforeCtx,
            contextAfter: afterCtx
        )
    }

    func submitManualText(sender: String, text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let msg = IncomingWeChatMessage(
            sender: sender.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "手动输入" : sender,
            previewText: String(trimmed.prefix(120)),
            fullText: trimmed,
            sourceChannel: "manual_input"
        )
        enqueueMessage(msg, shouldFetchFullText: false, initialReason: "手动提交，直接交 AI 提炼")
    }

    func submitImageFile(url: URL) {
        statusBanner = "正在使用本机 Vision OCR 识别图片文字…"
        Task {
            let ocrText = await Task.detached(priority: .userInitiated) {
                VisionOCRHelper.recognizeFullText(from: url)
            }.value
            guard let text = ocrText, !text.isEmpty else {
                statusBanner = "图片中未识别到可读文字"
                return
            }
            let msg = IncomingWeChatMessage(
                sender: "图片通知 · \(url.lastPathComponent)",
                previewText: String(text.prefix(120)),
                fullText: text,
                sourceChannel: "image_ocr",
                isImageNotice: true
            )
            enqueueMessage(msg, shouldFetchFullText: false, initialReason: "本机 Vision OCR 识别完成（\(text.count) 字）")
        }
    }

    private func enqueueMessage(
        _ msg: IncomingWeChatMessage,
        shouldFetchFullText: Bool,
        initialReason: String,
        contextBefore: [String] = [],
        contextAfter: [String] = []
    ) {
        let rec = CaptureRecord(
            id: msg.id,
            sender: msg.sender,
            previewText: msg.previewText,
            fullText: msg.effectiveText,
            contextBefore: contextBefore,
            contextAfter: contextAfter,
            sourceChannel: msg.sourceChannel,
            usedFullTextFetch: false,
            state: .queued,
            statusDetail: initialReason
        )
        records.insert(rec, at: 0)
        persistHistory()

        jobQueue.append(QueuedJob(
            recordId: rec.id,
            message: msg,
            shouldFetchFullText: shouldFetchFullText,
            contextBefore: contextBefore,
            contextAfter: contextAfter
        ))
        queuedCount = jobQueue.count
        kickQueueProcessor()
    }

    private func kickQueueProcessor() {
        guard queueLoopTask == nil else { return }
        queueLoopTask = Task { [weak self] in
            guard let self else { return }
            self.isProcessingQueue = true
            var wokeDisplayForBatch = false
            while !self.jobQueue.isEmpty {
                let job = self.jobQueue.removeFirst()
                self.queuedCount = self.jobQueue.count
                let woke = await self.processJob(job)
                if woke { wokeDisplayForBatch = true }
            }
            // If we temporarily woke a sleeping display for full-text capture, turn the display back off once all queued jobs finish!
            if wokeDisplayForBatch && self.config.reSleepDisplayAfterFetch {
                let slept = await self.fetcher.putDisplayBackToSleepIfIdle()
                if slept {
                    self.statusBanner = "长文提炼已完成，已自动关闭显示器恢复息屏"
                }
            }
            self.isProcessingQueue = false
            self.queueLoopTask = nil
        }
    }

    private func processJob(_ job: QueuedJob) async -> Bool {
        var textToAnalyze = job.message.effectiveText
        var usedFullFetch = false
        var didWakeDisplay = false

        // Step 1: If truncated/long notification, wait for brief user idle (or wake sleeping display) then auto-switch to WeChat & copy full text
        if job.shouldFetchFullText && job.message.fullText == nil {
            if fetcher.isGenuinelyLockedWhileAwake() {
                updateRecord(job.recordId, detail: "当前处于密码锁屏界面，无法操作微信窗口，使用通知预览与前后文提炼")
            } else {
                let sleeping = fetcher.isDisplayAsleep()
                updateRecord(
                    job.recordId,
                    state: .waitingIdle,
                    detail: sleeping ? "检测到显示器息屏，准备临时亮屏切微信抓全文（完成后自动关屏）…" : "等待键鼠空闲 \(Int(config.idleWaitSeconds))s 后自动切微信取全文…"
                )
                let idleReady = await fetcher.waitForIdleWindow(idleSeconds: config.idleWaitSeconds)
                if idleReady {
                    updateRecord(job.recordId, state: .fetchingFullText, detail: "正在自动切微信并定位气泡复制全文…")
                    let outcome = await fetcher.fetchFullText(
                        sender: job.message.sender,
                        previewText: job.message.previewText,
                        isImageNotice: job.message.isImageNotice
                    )
                    if outcome.didWakeDisplay { didWakeDisplay = true }
                    if let fetched = outcome.fullText, !fetched.isEmpty {
                        textToAnalyze = fetched
                        usedFullFetch = true
                        updateRecord(job.recordId, fullText: fetched, usedFullFetch: true, detail: outcome.detail)
                        archiveMessage(
                            sender: job.message.sender,
                            text: fetched,
                            timestamp: job.message.receivedAt,
                            sourceChannel: "full_text_ocr",
                            usernotedRowId: job.message.usernotedRowId
                        )
                    } else {
                        updateRecord(job.recordId, detail: outcome.detail)
                    }
                }
            }
        }

        // Step 2: AI extraction
        guard config.isAIConfigured else {
            updateRecord(job.recordId, state: .failed, detail: "尚未配置 AI 接口与 Key，已保留原文等待重跑")
            return didWakeDisplay
        }

        let ctxSummary = (job.contextBefore.isEmpty && job.contextAfter.isEmpty)
            ? ""
            : "（含前 \(job.contextBefore.count) / 后 \(job.contextAfter.count) 条联想上下文）"
        updateRecord(job.recordId, state: .analyzingAI, detail: "正在调用 \(config.aiModel) 提炼日程\(ctxSummary)…")
        do {
            var extraction = try await extractor.extractSchedule(
                sender: job.message.sender,
                messageText: textToAnalyze,
                contextBefore: job.contextBefore,
                contextAfter: job.contextAfter,
                config: config
            )

            // If AI says the text is still truncated and we haven't tried full-text fetch yet, run a second pass!
            if extraction.needsFullText && !usedFullFetch && job.message.fullText == nil && config.autoSwitchWeChatForLongText && !fetcher.isGenuinelyLockedWhileAwake() {
                updateRecord(job.recordId, state: .waitingIdle, detail: "AI 判定通知不完整，准备自动切微信补抓全文…")
                if await fetcher.waitForIdleWindow(idleSeconds: config.idleWaitSeconds) {
                    updateRecord(job.recordId, state: .fetchingFullText, detail: "补抓微信完整原文中…")
                    let outcome = await fetcher.fetchFullText(
                        sender: job.message.sender,
                        previewText: job.message.previewText,
                        isImageNotice: job.message.isImageNotice
                    )
                    if outcome.didWakeDisplay { didWakeDisplay = true }
                    if let fetched = outcome.fullText, fetched.count > textToAnalyze.count {
                        textToAnalyze = fetched
                        usedFullFetch = true
                        updateRecord(job.recordId, fullText: fetched, usedFullFetch: true, detail: "补抓成功，二次提炼中…")
                        extraction = try await extractor.extractSchedule(
                            sender: job.message.sender,
                            messageText: textToAnalyze,
                            contextBefore: job.contextBefore,
                            contextAfter: job.contextAfter,
                            config: config
                        )
                    }
                }
            }

            guard extraction.isSchedule && !extraction.items.isEmpty else {
                let reason = extraction.summary.isEmpty ? "AI 判定无明确日程安排，已忽略" : extraction.summary
                updateRecord(job.recordId, state: .ignored, detail: reason)
                return didWakeDisplay
            }

            // Step 3: Push extracted items to Cloud Private Inbox (auto_confirmed overlays public schedule immediately!)
            guard config.isCloudBound else {
                updateRecord(
                    job.recordId,
                    state: .failed,
                    detail: "已提炼 \(extraction.items.count) 条日程，但尚未绑定云端服务端",
                    extracted: extraction.items
                )
                return didWakeDisplay
            }

            var cloudIds: [String] = []
            var autoCnt = 0
            var pendCnt = 0
            for item in extraction.items {
                let resp = try await cloud.postInboxItem(
                    item: item,
                    sourceSender: job.message.sender,
                    sourceExcerpt: textToAnalyze,
                    config: config
                )
                if let cid = resp.item?.id { cloudIds.append(cid) }
                if resp.duplicated == true {
                    // Server smart-deduped (or enriched existing near-duplicate); still reflect cleanly without double-counting
                    continue
                }
                if item.action == .autoConfirmed { autoCnt += 1 } else { pendCnt += 1 }
            }

            let finalState: CaptureTaskState = autoCnt > 0 ? .uploadedAutoConfirmed : (pendCnt > 0 ? .uploadedPending : .ignored)
            let totalCnt = autoCnt + pendCnt
            let splitPrefix = totalCnt > 1 ? "已拆分为 \(totalCnt) 条独立日程：" : ""
            let summary: String
            if totalCnt == 0 {
                summary = "云端已存在相同或高度相似日程（已自动去重/补全地点备注）"
            } else if autoCnt > 0 && pendCnt > 0 {
                summary = "\(splitPrefix)自动上云 \(autoCnt) 条重要日程 + 推送 \(pendCnt) 条至手机待确认"
            } else if autoCnt > 0 {
                summary = "\(splitPrefix)已自动同步 \(autoCnt) 条重要日程至网站闲忙（手机同步后自动入日历）"
            } else {
                summary = "\(splitPrefix)已推送 \(pendCnt) 条待确认活动至手机「空隙」等待决定"
            }

            updateRecord(
                job.recordId,
                state: finalState,
                detail: summary,
                cloudIds: cloudIds,
                extracted: extraction.items
            )
            statusBanner = summary
            postLocalNotification(title: "空隙 AI 日程提炼完成", body: summary)
            await refreshCloudInbox()
            return didWakeDisplay
        } catch {
            updateRecord(job.recordId, state: .failed, detail: "处理失败：\(error.localizedDescription)")
            return didWakeDisplay
        }
    }

    func retryRecord(_ rec: CaptureRecord) {
        // If AI already extracted items and only cloud upload was missing, push directly without spending tokens again!
        if !rec.extractedItems.isEmpty && config.isCloudBound {
            updateRecord(rec.id, state: .analyzingAI, detail: "复用已提炼日程，正在补传云端…")
            Task {
                do {
                    var cloudIds: [String] = []
                    var autoCnt = 0
                    var pendCnt = 0
                    let textToSend = rec.fullText.isEmpty ? rec.previewText : rec.fullText
                    for item in rec.extractedItems {
                        let resp = try await cloud.postInboxItem(
                            item: item,
                            sourceSender: rec.sender,
                            sourceExcerpt: textToSend,
                            config: config
                        )
                        if let cid = resp.item?.id { cloudIds.append(cid) }
                        if item.action == .autoConfirmed { autoCnt += 1 } else { pendCnt += 1 }
                    }
                    let finalState: CaptureTaskState = autoCnt > 0 ? .uploadedAutoConfirmed : .uploadedPending
                    let summary: String
                    if autoCnt > 0 && pendCnt > 0 {
                        summary = "已补传 \(autoCnt) 条重要日程上云 + \(pendCnt) 条至手机待确认"
                    } else if autoCnt > 0 {
                        summary = "已补传 \(autoCnt) 条重要日程至网站闲忙（手机同步后自动入日历）"
                    } else {
                        summary = "已补传 \(pendCnt) 条待确认活动至手机「空隙」"
                    }
                    updateRecord(rec.id, state: finalState, detail: summary, cloudIds: cloudIds)
                    statusBanner = summary
                    await refreshCloudInbox()
                } catch {
                    updateRecord(rec.id, state: .failed, detail: "补传失败：\(error.localizedDescription)")
                }
            }
            return
        }

        // Otherwise re-run in-place on the same record without creating duplicates
        let msg = IncomingWeChatMessage(
            id: rec.id,
            sender: rec.sender,
            previewText: rec.previewText,
            fullText: rec.fullText.isEmpty ? rec.previewText : rec.fullText,
            sourceChannel: rec.sourceChannel
        )
        updateRecord(rec.id, state: .queued, detail: "已重新排队等待 AI 提炼")
        jobQueue.append(QueuedJob(
            recordId: rec.id,
            message: msg,
            shouldFetchFullText: false,
            contextBefore: rec.contextBefore,
            contextAfter: rec.contextAfter
        ))
        queuedCount = jobQueue.count
        kickQueueProcessor()
    }

    private func updateRecord(
        _ id: String,
        fullText: String? = nil,
        contextBefore: [String]? = nil,
        contextAfter: [String]? = nil,
        usedFullFetch: Bool? = nil,
        state: CaptureTaskState? = nil,
        detail: String? = nil,
        cloudIds: [String]? = nil,
        extracted: [ExtractedScheduleItem]? = nil
    ) {
        guard let idx = records.firstIndex(where: { $0.id == id }) else { return }
        if let f = fullText { records[idx].fullText = f }
        if let cb = contextBefore { records[idx].contextBefore = cb }
        if let ca = contextAfter { records[idx].contextAfter = ca }
        if let u = usedFullFetch { records[idx].usedFullTextFetch = u }
        if let s = state { records[idx].state = s }
        if let d = detail { records[idx].statusDetail = d }
        if let c = cloudIds { records[idx].cloudItemIds = c }
        if let e = extracted { records[idx].extractedItems = e }
        persistHistory()
    }

    // MARK: - Local Notifications & LaunchAgent

    private func requestLocalNotificationPermission() {
        guard Bundle.main.bundleURL.pathExtension == "app" else { return }
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { _, _ in }
    }

    private func postLocalNotification(title: String, body: String) {
        guard Bundle.main.bundleURL.pathExtension == "app" else { return }
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = body
        let req = UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(req)
    }

    private func updateLaunchAgent(enabled: Bool) {
        let agentsDir = FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/LaunchAgents", isDirectory: true)
        let plistURL = agentsDir.appendingPathComponent("com.freeslot.macos.plist")
        if !enabled {
            try? FileManager.default.removeItem(at: plistURL)
            return
        }
        try? FileManager.default.createDirectory(at: agentsDir, withIntermediateDirectories: true)
        let execPath = Bundle.main.executablePath ?? "/Applications/FreeSlot.app/Contents/MacOS/FreeSlot"
        let plist: [String: Any] = [
            "Label": "com.freeslot.macos",
            "ProgramArguments": [execPath],
            "RunAtLoad": true,
            "KeepAlive": false
        ]
        if let data = try? PropertyListSerialization.data(fromPropertyList: plist, format: .xml, options: 0) {
            try? data.write(to: plistURL, options: .atomic)
        }
    }
}
