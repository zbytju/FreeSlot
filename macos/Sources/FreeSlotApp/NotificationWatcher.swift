import AppKit
import ApplicationServices
import Foundation
import FreeSlotCore
import SQLite3

struct PermissionDiagnostics: Equatable {
    let accessibilityGranted: Bool
    let screenRecordingGranted: Bool
    let fullDiskAccessGranted: Bool
}

struct WatcherChannelProbe: Equatable {
    let wechatRunning: Bool
    let notificationCenterRunning: Bool
    let axObserverActive: Bool
    let usernotedReadable: Bool
    let usernotedWeChatCount: Int
    let latestWeChatRecordSummary: String?
    let diagnosticNote: String
}

/// Dual-channel macOS WeChat notification observer:
/// 1. Event-driven AXObserver + 0.4s Accessibility scan on NotificationCenter UI banners (macOS 13–27, ZH/EN)
/// 2. Live WAL-compatible read-only SQLite poll on usernoted db2 (when Full Disk Access is granted, catches DND/missed banners)
final class NotificationWatcher {

    static let usernotedDbPath: String = {
        let home = FileManager.default.homeDirectoryForCurrentUser.path
        return "\(home)/Library/Group Containers/group.com.apple.usernoted/db2/db"
    }()

    var onWeChatNotification: ((IncomingWeChatMessage) -> Void)?
    var onUsernotedRowIdChanged: ((Int64) -> Void)?

    private var timer: Timer?
    private var tickCount: Int = 0
    private var enableUsernotedFallback: Bool = true
    private var usernotedInitialized: Bool = false
    private var persistedUsernotedRowId: Int64 = 0
    private var lastSeenUsernotedRowId: Int64 = 0
    private var recentDedup: [String: Date] = [:]
    private let dedupWindowSec: TimeInterval = 25.0

    // Event-driven AXObserver for NotificationCenter
    private var axObserver: AXObserver?
    private var observedNcPid: pid_t = 0
    private var lastAxScanAt: Date = .distantPast

    static func inspectPermissions() -> PermissionDiagnostics {
        let ax = AXIsProcessTrusted()
        let screen = CGPreflightScreenCaptureAccess()
        let fda = isUsernotedReadable()
        return PermissionDiagnostics(
            accessibilityGranted: ax,
            screenRecordingGranted: screen,
            fullDiskAccessGranted: fda
        )
    }

    static func requestAccessibilityPrompt() {
        let opts = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        _ = AXIsProcessTrustedWithOptions(opts)
    }

    static func requestScreenRecordingPrompt() {
        _ = CGRequestScreenCaptureAccess()
    }

    static func openSystemSettings(pane: String) {
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?\(pane)") {
            NSWorkspace.shared.open(url)
        }
    }

    /// Open usernoted SQLite database in live WAL-compatible read-only mode (WITHOUT immutable=1,
    /// because immutable=1 ignores db-wal and misses live notifications!).
    /// Falls back to immutable=1 only if WAL read-only open fails.
    private static func openUsernotedDatabase() -> OpaquePointer? {
        var db: OpaquePointer?
        let liveURI = "file:\(usernotedDbPath)?mode=ro"
        if sqlite3_open_v2(liveURI, &db, SQLITE_OPEN_READONLY | SQLITE_OPEN_URI, nil) == SQLITE_OK, let db {
            sqlite3_busy_timeout(db, 150)
            // Verify we can actually read a table (macOS TCC blocks sqlite3_step even if open succeeded)
            var stmt: OpaquePointer?
            let ok = sqlite3_prepare_v2(db, "SELECT 1 FROM sqlite_master LIMIT 1;", -1, &stmt, nil) == SQLITE_OK
            if let stmt { sqlite3_finalize(stmt) }
            if ok { return db }
            sqlite3_close(db)
        } else if db != nil {
            sqlite3_close(db)
        }

        // Fallback to immutable mode if -shm cannot be accessed
        var fallbackDb: OpaquePointer?
        let immURI = "file:\(usernotedDbPath)?mode=ro&immutable=1"
        if sqlite3_open_v2(immURI, &fallbackDb, SQLITE_OPEN_READONLY | SQLITE_OPEN_URI, nil) == SQLITE_OK, let fallbackDb {
            var stmt: OpaquePointer?
            let ok = sqlite3_prepare_v2(fallbackDb, "SELECT 1 FROM sqlite_master LIMIT 1;", -1, &stmt, nil) == SQLITE_OK
            if let stmt { sqlite3_finalize(stmt) }
            if ok { return fallbackDb }
            sqlite3_close(fallbackDb)
        } else if fallbackDb != nil {
            sqlite3_close(fallbackDb)
        }
        return nil
    }

    static func isUsernotedReadable() -> Bool {
        guard let db = openUsernotedDatabase() else { return false }
        sqlite3_close(db)
        return true
    }

    func start(enableUsernotedFallback: Bool, initialUsernotedRowId: Int64 = 0) {
        stop()
        self.enableUsernotedFallback = enableUsernotedFallback
        self.persistedUsernotedRowId = initialUsernotedRowId
        self.tickCount = 0
        self.usernotedInitialized = false

        if AXIsProcessTrusted() {
            ensureAXObserverAttached()
        }
        if enableUsernotedFallback {
            ensureUsernotedWatermarkInitialized()
        }

        timer = Timer.scheduledTimer(withTimeInterval: 0.4, repeats: true) { [weak self] _ in
            self?.tick()
        }
        if let timer {
            RunLoop.main.add(timer, forMode: .common)
        }
    }

    func fetchRecentWeChatNotifications(limit: Int = 5) -> [IncomingWeChatMessage] {
        guard let db = Self.openUsernotedDatabase() else { return [] }
        defer { sqlite3_close(db) }

        let sql = """
        SELECT r.rec_id, r.data
        FROM record r
        JOIN app a ON r.app_id = a.app_id
        WHERE LOWER(a.identifier) LIKE '%xinwechat%' OR LOWER(a.identifier) LIKE '%wechat%'
        ORDER BY r.rec_id DESC
        LIMIT ?;
        """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }
        sqlite3_bind_int(stmt, 1, Int32(max(1, min(limit, 20))))

        var items: [IncomingWeChatMessage] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            let recId = sqlite3_column_int64(stmt, 0)
            guard let bytes = sqlite3_column_blob(stmt, 1) else { continue }
            let len = Int(sqlite3_column_bytes(stmt, 1))
            guard len > 0 else { continue }
            let data = Data(bytes: bytes, count: len)
            if let (title, body) = decodeNotificationPlist(data) {
                let cleanSender = title.trimmingCharacters(in: .whitespacesAndNewlines)
                let cleanBody = body.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !cleanBody.isEmpty else { continue }
                let isImg = cleanBody == "[图片]" || cleanBody.contains("[图片]") || cleanBody.lowercased().contains("[image]")
                items.append(IncomingWeChatMessage(
                    sender: cleanSender.isEmpty ? "微信通知" : cleanSender,
                    previewText: cleanBody,
                    fullText: nil,
                    receivedAt: Date(),
                    sourceChannel: "usernoted_history",
                    isImageNotice: isImg,
                    usernotedRowId: recId
                ))
            }
        }
        return items
    }

    /// Read ALL WeChat notifications with real delivery timestamps from usernoted SQLite (no row cap).
    /// Dynamically checks `PRAGMA table_info(record)` for `delivered_date` (CoreFoundation epoch 2001-01-01) and falls back to plist `date`.
    func fetchWeChatMessagesFromUsernoted() -> [ArchivedChatMessage] {
        guard let db = Self.openUsernotedDatabase() else { return [] }
        defer { sqlite3_close(db) }

        var hasDeliveredDate = false
        var pragmaStmt: OpaquePointer?
        if sqlite3_prepare_v2(db, "PRAGMA table_info(record);", -1, &pragmaStmt, nil) == SQLITE_OK, let pragmaStmt {
            while sqlite3_step(pragmaStmt) == SQLITE_ROW {
                if let cName = sqlite3_column_text(pragmaStmt, 1) {
                    if String(cString: cName) == "delivered_date" {
                        hasDeliveredDate = true
                        break
                    }
                }
            }
            sqlite3_finalize(pragmaStmt)
        }

        let sql: String
        if hasDeliveredDate {
            sql = """
            SELECT r.rec_id, r.data, r.delivered_date
            FROM record r
            JOIN app a ON r.app_id = a.app_id
            WHERE LOWER(a.identifier) LIKE '%xinwechat%' OR LOWER(a.identifier) LIKE '%wechat%'
            ORDER BY r.rec_id ASC;
            """
        } else {
            sql = """
            SELECT r.rec_id, r.data, 0
            FROM record r
            JOIN app a ON r.app_id = a.app_id
            WHERE LOWER(a.identifier) LIKE '%xinwechat%' OR LOWER(a.identifier) LIKE '%wechat%'
            ORDER BY r.rec_id ASC;
            """
        }

        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return [] }
        defer { sqlite3_finalize(stmt) }

        var results: [ArchivedChatMessage] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            let recId = sqlite3_column_int64(stmt, 0)
            guard let bytes = sqlite3_column_blob(stmt, 1) else { continue }
            let len = Int(sqlite3_column_bytes(stmt, 1))
            guard len > 0 else { continue }
            let data = Data(bytes: bytes, count: len)

            var ts: Date?
            if hasDeliveredDate && sqlite3_column_type(stmt, 2) != SQLITE_NULL {
                let rawDate = sqlite3_column_double(stmt, 2)
                if rawDate > 100_000_000 {
                    ts = Date(timeIntervalSinceReferenceDate: rawDate)
                }
            }

            if let (title, body, plistDate) = decodeNotificationPlistWithDate(data) {
                let cleanSender = title.trimmingCharacters(in: .whitespacesAndNewlines)
                let cleanBody = body.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !cleanBody.isEmpty else { continue }
                let finalDate = ts ?? plistDate ?? Date()
                results.append(ArchivedChatMessage(
                    id: "un_\(recId)",
                    sender: cleanSender.isEmpty ? "微信通知" : cleanSender,
                    text: cleanBody,
                    timestamp: finalDate,
                    sourceChannel: "usernoted",
                    usernotedRowId: recId
                ))
            }
        }
        return results
    }

    /// Query usernoted SQLite for up to `beforeLimit` preceding and `afterLimit` following messages
    /// from the same WeChat sender around the anchor notification.
    func fetchSurroundingWeChatContext(
        sender: String,
        anchorText: String,
        anchorRowId: Int64? = nil,
        beforeLimit: Int = 2,
        afterLimit: Int = 2
    ) -> (before: [String], after: [String]) {
        let normSender = sender.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !normSender.isEmpty,
              normSender != "微信消息",
              normSender != "微信通知",
              normSender != "手动输入",
              let db = Self.openUsernotedDatabase() else {
            return ([], [])
        }
        defer { sqlite3_close(db) }

        let sql = """
        SELECT r.rec_id, r.data
        FROM record r
        JOIN app a ON r.app_id = a.app_id
        WHERE LOWER(a.identifier) LIKE '%xinwechat%' OR LOWER(a.identifier) LIKE '%wechat%'
        ORDER BY r.rec_id DESC
        LIMIT 60;
        """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return ([], []) }
        defer { sqlite3_finalize(stmt) }

        var sameSenderChrono: [(rowId: Int64, body: String)] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            let recId = sqlite3_column_int64(stmt, 0)
            guard let bytes = sqlite3_column_blob(stmt, 1) else { continue }
            let len = Int(sqlite3_column_bytes(stmt, 1))
            guard len > 0 else { continue }
            let data = Data(bytes: bytes, count: len)
            if let (title, body) = decodeNotificationPlist(data) {
                let s = title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let b = body.trimmingCharacters(in: .whitespacesAndNewlines)
                if s == normSender && !b.isEmpty {
                    sameSenderChrono.append((recId, b))
                }
            }
        }
        sameSenderChrono.reverse() // oldest -> newest
        guard !sameSenderChrono.isEmpty else { return ([], []) }

        let anchorPrefix = String(anchorText.trimmingCharacters(in: .whitespacesAndNewlines).prefix(32))
        var anchorIdx: Int?
        if let rid = anchorRowId {
            anchorIdx = sameSenderChrono.firstIndex(where: { $0.rowId == rid })
        }
        if anchorIdx == nil && !anchorPrefix.isEmpty {
            anchorIdx = sameSenderChrono.lastIndex(where: {
                $0.body.hasPrefix(anchorPrefix) || anchorText.hasPrefix(String($0.body.prefix(32)))
            })
        }

        if let idx = anchorIdx {
            let beforeStart = max(0, idx - beforeLimit)
            let beforeSlice = Array(sameSenderChrono[beforeStart..<idx]).map(\.body)
            let afterEnd = min(sameSenderChrono.count, idx + 1 + afterLimit)
            let afterSlice = (idx + 1 < afterEnd) ? Array(sameSenderChrono[(idx + 1)..<afterEnd]).map(\.body) : []
            return (beforeSlice, afterSlice)
        } else {
            // Anchor not yet flushed into usernoted (e.g. AX banner fired first): return latest N as before-context
            let filtered = sameSenderChrono.map(\.body).filter { $0 != anchorText }
            let beforeSlice = Array(filtered.suffix(beforeLimit))
            return (beforeSlice, [])
        }
    }

    func stop() {
        timer?.invalidate()
        timer = nil
        detachAXObserver()
    }

    func probeWeChatChannel() -> WatcherChannelProbe {
        let wxRunning = !NSRunningApplication.runningApplications(withBundleIdentifier: "com.tencent.xinWeChat").isEmpty
        let ncRunning = !NSRunningApplication.runningApplications(withBundleIdentifier: "com.apple.notificationcenterui").isEmpty
        if AXIsProcessTrusted() {
            ensureAXObserverAttached()
        }

        var count = 0
        var latestSummary: String?
        var readable = false
        var note = ""

        if let db = Self.openUsernotedDatabase() {
            readable = true
            defer { sqlite3_close(db) }

            let countSQL = """
            SELECT COUNT(*)
            FROM record r
            JOIN app a ON r.app_id = a.app_id
            WHERE LOWER(a.identifier) LIKE '%xinwechat%' OR LOWER(a.identifier) LIKE '%wechat%';
            """
            var cStmt: OpaquePointer?
            if sqlite3_prepare_v2(db, countSQL, -1, &cStmt, nil) == SQLITE_OK, let cStmt {
                if sqlite3_step(cStmt) == SQLITE_ROW {
                    count = Int(sqlite3_column_int64(cStmt, 0))
                }
                sqlite3_finalize(cStmt)
            }

            let latestSQL = """
            SELECT r.rec_id, r.data
            FROM record r
            JOIN app a ON r.app_id = a.app_id
            WHERE LOWER(a.identifier) LIKE '%xinwechat%' OR LOWER(a.identifier) LIKE '%wechat%'
            ORDER BY r.rec_id DESC
            LIMIT 1;
            """
            var lStmt: OpaquePointer?
            if sqlite3_prepare_v2(db, latestSQL, -1, &lStmt, nil) == SQLITE_OK, let lStmt {
                if sqlite3_step(lStmt) == SQLITE_ROW, let bytes = sqlite3_column_blob(lStmt, 1) {
                    let len = Int(sqlite3_column_bytes(lStmt, 1))
                    if len > 0 {
                        let data = Data(bytes: bytes, count: len)
                        if let (sender, body) = decodeNotificationPlist(data) {
                            let s = sender.isEmpty ? "微信" : sender
                            latestSummary = "[\(s)] \(String(body.prefix(40)))"
                        }
                    }
                }
                sqlite3_finalize(lStmt)
            }

            if count > 0 {
                note = "双通道正常：系统通知库已读取到 \(count) 条微信历史通知，AX 横幅监听\(axObserver != nil ? "已挂载" : "轮询中")"
            } else {
                note = "通道连通，但通知库中暂无微信记录（请确认 macOS 系统通知与微信「新消息通知+显示详情」已开启）"
            }
        } else {
            note = axObserver != nil
                ? "AX 横幅实时监听已挂载（通知库只读通道未就绪）"
                : "正在通过辅助功能轮询监听通知横幅"
        }

        return WatcherChannelProbe(
            wechatRunning: wxRunning,
            notificationCenterRunning: ncRunning,
            axObserverActive: axObserver != nil,
            usernotedReadable: readable,
            usernotedWeChatCount: count,
            latestWeChatRecordSummary: latestSummary,
            diagnosticNote: note
        )
    }

    private func tick() {
        tickCount += 1
        pruneDedup()

        if AXIsProcessTrusted() {
            ensureAXObserverAttached()
            scanNotificationCenterBanners()
        }

        // Poll usernoted live WAL every ~0.8s (every 2 ticks)
        if enableUsernotedFallback && (tickCount % 2 == 0) {
            pollUsernotedDatabase()
        }
    }

    private func pruneDedup() {
        let now = Date()
        recentDedup = recentDedup.filter { now.timeIntervalSince($0.value) < dedupWindowSec }
    }

    private func emitIfFresh(sender: String, body: String, channel: String, usernotedRowId: Int64? = nil) {
        let cleanSender = sender.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanBody = body.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanBody.isEmpty else { return }

        // Cross-channel dedup key (normalize sender + leading body so ax_banner and usernoted don't double-fire)
        let bodyCore = MessagePreFilter.stripGroupSenderPrefix(cleanBody)
            .replacingOccurrences(of: "\n", with: " ")
            .prefix(40)
            .lowercased()
        let key = "\(cleanSender.lowercased())|\(bodyCore)"
        if recentDedup[key] != nil { return }
        recentDedup[key] = Date()

        let isImg = cleanBody == "[图片]" || cleanBody.contains("[图片]") || cleanBody.lowercased().contains("[image]") || cleanBody.lowercased().contains("[photo]")
        let msg = IncomingWeChatMessage(
            sender: cleanSender.isEmpty ? "微信通知" : cleanSender,
            previewText: cleanBody,
            fullText: nil,
            receivedAt: Date(),
            sourceChannel: channel,
            isImageNotice: isImg,
            usernotedRowId: usernotedRowId
        )
        onWeChatNotification?(msg)
    }

    // MARK: - Channel 1: NotificationCenter AXObserver + Per-Banner Scan

    private func ensureAXObserverAttached() {
        guard let ncPid = NSRunningApplication.runningApplications(withBundleIdentifier: "com.apple.notificationcenterui").first?.processIdentifier else {
            detachAXObserver()
            return
        }
        if axObserver != nil && observedNcPid == ncPid {
            return
        }
        detachAXObserver()

        var observer: AXObserver?
        let callback: AXObserverCallback = { _, _, _, refcon in
            guard let refcon else { return }
            let watcher = Unmanaged<NotificationWatcher>.fromOpaque(refcon).takeUnretainedValue()
            watcher.handleAXEventTriggered()
        }
        let err = AXObserverCreate(ncPid, callback, &observer)
        guard err == .success, let observer else { return }

        let appElem = AXUIElementCreateApplication(ncPid)
        let selfPtr = Unmanaged.passUnretained(self).toOpaque()
        _ = AXObserverAddNotification(observer, appElem, kAXWindowCreatedNotification as CFString, selfPtr)
        _ = AXObserverAddNotification(observer, appElem, kAXLayoutChangedNotification as CFString, selfPtr)
        CFRunLoopAddSource(CFRunLoopGetMain(), AXObserverGetRunLoopSource(observer), .commonModes)

        self.axObserver = observer
        self.observedNcPid = ncPid
    }

    private func detachAXObserver() {
        if let obs = axObserver {
            CFRunLoopRemoveSource(CFRunLoopGetMain(), AXObserverGetRunLoopSource(obs), .commonModes)
        }
        axObserver = nil
        observedNcPid = 0
    }

    private func handleAXEventTriggered() {
        let now = Date()
        if now.timeIntervalSince(lastAxScanAt) < 0.15 { return }
        lastAxScanAt = now
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.08) { [weak self] in
            self?.scanNotificationCenterBanners()
        }
    }

    private func scanNotificationCenterBanners() {
        let ncApps = NSRunningApplication.runningApplications(withBundleIdentifier: "com.apple.notificationcenterui")
        guard let ncPid = ncApps.first?.processIdentifier else { return }
        let appElem = AXUIElementCreateApplication(ncPid)

        var windowsRef: CFTypeRef?
        guard AXUIElementCopyAttributeValue(appElem, kAXWindowsAttribute as CFString, &windowsRef) == .success,
              let windows = windowsRef as? [AXUIElement],
              !windows.isEmpty else {
            return
        }

        for win in windows {
            // Isolate individual banner subtrees inside the NotificationCenter window so multiple apps never mix
            var bannerNodes: [AXUIElement] = []
            findBannerNodes(in: win, into: &bannerNodes, depth: 0)
            let targets = bannerNodes.isEmpty ? [win] : bannerNodes

            for banner in targets {
                parseBannerNode(banner)
            }
        }
    }

    private func findBannerNodes(in element: AXUIElement, into out: inout [AXUIElement], depth: Int) {
        if depth > 8 || out.count >= 12 { return }
        let subrole = axString(element, kAXSubroleAttribute) ?? ""
        let identifier = axString(element, "AXIdentifier") ?? ""

        if subrole == "AXNotificationCenterBanner" ||
           subrole == "AXNotificationCenterAlert" ||
           subrole == "AXNotificationCenterBannerStack" ||
           identifier.localizedCaseInsensitiveContains("notification") && subrole.contains("Banner") {
            out.append(element)
            return
        }

        var childrenRef: CFTypeRef?
        if AXUIElementCopyAttributeValue(element, kAXChildrenAttribute as CFString, &childrenRef) == .success,
           let children = childrenRef as? [AXUIElement] {
            for child in children {
                findBannerNodes(in: child, into: &out, depth: depth + 1)
            }
        }
    }

    private func parseBannerNode(_ banner: AXUIElement) {
        var staticTexts: [String] = []
        var containerHints: [String] = []
        collectBannerInfo(element: banner, staticTexts: &staticTexts, containerHints: &containerHints, depth: 0)

        let allSignals = staticTexts + containerHints
        guard !allSignals.isEmpty else { return }

        // Check if this banner belongs to WeChat (Chinese or English macOS)
        let isWeChat = allSignals.contains { isWeChatSignal($0) }
        guard isWeChat else { return }

        let chromeWords: Set<String> = [
            "微信", "wechat", "现在", "刚刚", "now", "关闭", "close",
            "选项", "options", "回复", "reply", "通知", "notification",
            "清除", "clear", "clear all", "全部清除", "show less", "show more",
            "收起", "展开", "more", "更多"
        ]

        // Prefer child static texts first
        var meaningful = staticTexts.filter { t in
            let trimmed = t.trimmingCharacters(in: .whitespacesAndNewlines)
            return !trimmed.isEmpty && !chromeWords.contains(trimmed.lowercased())
        }

        // On macOS 15–27, a banner AXGroup often stores the whole message inside AXDescription
        // like "WeChat, 班级通知群, 明天下午两点开班会" while staticTexts are sparse or empty.
        if meaningful.isEmpty {
            for hint in containerHints where isWeChatSignal(hint) {
                let parts = splitCombinedBannerDescription(hint).filter { part in
                    let p = part.trimmingCharacters(in: .whitespacesAndNewlines)
                    return !p.isEmpty && !chromeWords.contains(p.lowercased())
                }
                if !parts.isEmpty {
                    meaningful = parts
                    break
                }
            }
        }

        guard !meaningful.isEmpty else { return }

        if meaningful.count == 1 {
            emitIfFresh(sender: "微信消息", body: meaningful[0], channel: "ax_banner")
        } else {
            let sender = meaningful[0]
            let body = meaningful.dropFirst().joined(separator: "\n")
            emitIfFresh(sender: sender, body: body, channel: "ax_banner")
        }
    }

    private func isWeChatSignal(_ text: String) -> Bool {
        let lower = text.lowercased()
        return text.contains("微信") || lower.contains("wechat") || lower.contains("xinwechat")
    }

    private func splitCombinedBannerDescription(_ raw: String) -> [String] {
        // Normalize Chinese/English banner separators
        let normalized = raw
            .replacingOccurrences(of: "，", with: ", ")
            .replacingOccurrences(of: "\r\n", with: "\n")
        var pieces: [String] = []
        for line in normalized.components(separatedBy: "\n") {
            let sub = line.components(separatedBy: ", ")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            pieces.append(contentsOf: sub)
        }
        return pieces
    }

    private func collectBannerInfo(
        element: AXUIElement,
        staticTexts: inout [String],
        containerHints: inout [String],
        depth: Int
    ) {
        if depth > 14 || (staticTexts.count + containerHints.count) > 36 { return }

        let role = axString(element, kAXRoleAttribute) ?? ""

        if role == (kAXStaticTextRole as String) || role == "AXHeading" {
            for attr in [kAXValueAttribute, kAXTitleAttribute, kAXDescriptionAttribute] {
                if let str = axString(element, attr), !str.isEmpty, !staticTexts.contains(str) {
                    staticTexts.append(str)
                }
            }
        } else {
            for attr in [kAXDescriptionAttribute, kAXTitleAttribute, "AXIdentifier", kAXHelpAttribute] {
                if let str = axString(element, attr), !str.isEmpty, !containerHints.contains(str) {
                    containerHints.append(str)
                }
            }
        }

        var childrenRef: CFTypeRef?
        if AXUIElementCopyAttributeValue(element, kAXChildrenAttribute as CFString, &childrenRef) == .success,
           let children = childrenRef as? [AXUIElement] {
            for child in children {
                collectBannerInfo(element: child, staticTexts: &staticTexts, containerHints: &containerHints, depth: depth + 1)
            }
        }
    }

    private func axString(_ element: AXUIElement, _ attr: String) -> String? {
        var ref: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attr as CFString, &ref) == .success,
              let str = ref as? String else {
            return nil
        }
        let trimmed = str.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    // MARK: - Channel 2: Live WAL-Compatible Read-Only usernoted SQLite Poll

    private func ensureUsernotedWatermarkInitialized() {
        guard !usernotedInitialized else { return }
        guard let db = Self.openUsernotedDatabase() else { return }
        defer { sqlite3_close(db) }

        var stmt: OpaquePointer?
        let sql = "SELECT COALESCE(MAX(rec_id), 0) FROM record;"
        if sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt {
            var currentMax: Int64 = 0
            if sqlite3_step(stmt) == SQLITE_ROW {
                currentMax = sqlite3_column_int64(stmt, 0)
            }
            sqlite3_finalize(stmt)

            // If we have a persisted watermark close to currentMax (<= 15 rows gap, e.g. app restart),
            // resume from it so notifications arriving during restart are NOT lost!
            if persistedUsernotedRowId > 0 && persistedUsernotedRowId <= currentMax && (currentMax - persistedUsernotedRowId) <= 15 {
                lastSeenUsernotedRowId = persistedUsernotedRowId
            } else {
                lastSeenUsernotedRowId = currentMax
                onUsernotedRowIdChanged?(currentMax)
            }
            usernotedInitialized = true
        }
    }

    private func pollUsernotedDatabase() {
        if !usernotedInitialized {
            ensureUsernotedWatermarkInitialized()
            return
        }
        guard let db = Self.openUsernotedDatabase() else { return }
        defer { sqlite3_close(db) }

        let sql = """
        SELECT r.rec_id, r.data
        FROM record r
        JOIN app a ON r.app_id = a.app_id
        WHERE (LOWER(a.identifier) LIKE '%xinwechat%' OR LOWER(a.identifier) LIKE '%wechat%')
          AND r.rec_id > ?
        ORDER BY r.rec_id ASC
        LIMIT 20;
        """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK, let stmt else { return }
        defer { sqlite3_finalize(stmt) }
        sqlite3_bind_int64(stmt, 1, lastSeenUsernotedRowId)

        var advanced = false
        while sqlite3_step(stmt) == SQLITE_ROW {
            let recId = sqlite3_column_int64(stmt, 0)
            if recId > lastSeenUsernotedRowId {
                lastSeenUsernotedRowId = recId
                advanced = true
            }
            guard let bytes = sqlite3_column_blob(stmt, 1) else { continue }
            let length = Int(sqlite3_column_bytes(stmt, 1))
            guard length > 0 else { continue }
            let data = Data(bytes: bytes, count: length)
            if let (title, body) = decodeNotificationPlist(data) {
                emitIfFresh(sender: title, body: body, channel: "usernoted", usernotedRowId: recId)
            }
        }
        if advanced {
            persistedUsernotedRowId = lastSeenUsernotedRowId
            onUsernotedRowIdChanged?(lastSeenUsernotedRowId)
        }
    }

    private func decodeNotificationPlist(_ data: Data) -> (String, String)? {
        guard let (sender, body, _) = decodeNotificationPlistWithDate(data) else { return nil }
        return (sender, body)
    }

    private func decodeNotificationPlistWithDate(_ data: Data) -> (String, String, Date?)? {
        guard let obj = try? PropertyListSerialization.propertyList(from: data, options: [], format: nil) as? [String: Any] else {
            return nil
        }

        let plistDate: Date? = {
            if let d = obj["date"] as? Date { return d }
            if let num = obj["date"] as? Double, num > 100_000_000 {
                return Date(timeIntervalSinceReferenceDate: num)
            }
            return nil
        }()

        // Standard macOS usernoted record plist: obj["req"] = { "titl": ..., "subt": ..., "body": ... }
        if let req = obj["req"] as? [String: Any] {
            let title = (req["titl"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let subtitle = (req["subt"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let body = (req["body"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if !body.isEmpty {
                let sender = title.isEmpty ? subtitle : title
                let fullBody: String
                if !title.isEmpty && !subtitle.isEmpty && subtitle != title && !body.hasPrefix(subtitle) {
                    fullBody = "\(subtitle): \(body)"
                } else {
                    fullBody = body
                }
                return (sender, fullBody, plistDate)
            }
            if !title.isEmpty || !subtitle.isEmpty {
                return (title.isEmpty ? "微信通知" : title, subtitle.isEmpty ? title : subtitle, plistDate)
            }
        }

        // Fallback: aps.alert or top-level title/body
        if let aps = obj["aps"] as? [String: Any], let alert = aps["alert"] as? [String: Any] {
            let title = (alert["title"] as? String) ?? ""
            let body = (alert["body"] as? String) ?? ""
            if !body.isEmpty { return (title, body, plistDate) }
        }
        if let body = obj["body"] as? String, !body.isEmpty {
            let title = (obj["title"] as? String) ?? ""
            return (title, body, plistDate)
        }
        return nil
    }
}
