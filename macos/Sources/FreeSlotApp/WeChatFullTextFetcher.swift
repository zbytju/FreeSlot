import AppKit
import ApplicationServices
import Foundation
import FreeSlotCore
import IOKit.pwr_mgt

struct FullTextFetchOutcome {
    let fullText: String?
    let method: String
    let detail: String
    let didWakeDisplay: Bool

    init(fullText: String?, method: String, detail: String, didWakeDisplay: Bool = false) {
        self.fullText = fullText
        self.method = method
        self.detail = detail
        self.didWakeDisplay = didWakeDisplay
    }
}

/// Serial UI automation worker that waits for brief user idle, switches to WeChat,
/// navigates to the sender's chat, locates the exact message bubble via Apple Vision OCR,
/// right-clicks -> "复制" to obtain 100% lossless full message text, and restores clipboard + previous app.
final class WeChatFullTextFetcher {

    private static let wechatBundleId = "com.tencent.xinWeChat"
    private var wakeAssertionID: IOPMAssertionID = 0
    private var lastFetchCompletedAt: Date = .distantPast
    private var cursorAfterFetch: CGPoint?

    func secondsSinceLastUserInput() -> Double {
        let types: [CGEventType] = [.mouseMoved, .leftMouseDown, .rightMouseDown, .keyDown, .scrollWheel]
        let times = types.map { CGEventSource.secondsSinceLastEventType(.combinedSessionState, eventType: $0) }
        return times.min() ?? 999.0
    }

    func isScreenLocked() -> Bool {
        guard let dict = CGSessionCopyCurrentDictionary() as? [String: Any] else { return false }
        return (dict["CGSSessionScreenIsLocked"] as? Bool) == true
    }

    /// Returns true if all online displays (or the main display) are currently asleep / turned off.
    func isDisplayAsleep() -> Bool {
        var count: UInt32 = 0
        guard CGGetOnlineDisplayList(0, nil, &count) == .success, count > 0 else {
            return CGDisplayIsAsleep(CGMainDisplayID()) != 0
        }
        var ids = [CGDirectDisplayID](repeating: 0, count: Int(count))
        guard CGGetOnlineDisplayList(count, &ids, &count) == .success, count > 0 else {
            return CGDisplayIsAsleep(CGMainDisplayID()) != 0
        }
        return ids.prefix(Int(count)).allSatisfy { CGDisplayIsAsleep($0) != 0 }
    }

    /// Returns true ONLY when the screen is awake and actively locked (password required).
    /// Note: On macOS 14–27, `CGSSessionScreenIsLocked` is often `1` even during passwordless display sleep
    /// (Require password = Never) until the display wakes and receives a user-activity/mouse nudge.
    func isGenuinelyLockedWhileAwake() -> Bool {
        return !isDisplayAsleep() && isScreenLocked()
    }

    /// Wake a sleeping display cleanly via IOKit user activity + a zero-delta mouse nudge
    /// (needed on macOS 14–27 to dismiss the passwordless display-off shield), then wait for both
    /// display wake and shield dismissal.
    func wakeDisplayIfAsleep() async -> Bool {
        guard isDisplayAsleep() else { return false }
        releaseWakeAssertion()
        var assertionID: IOPMAssertionID = 0
        let kr = IOPMAssertionDeclareUserActivity(
            "FreeSlot WeChat full-text capture" as CFString,
            kIOPMUserActiveLocal,
            &assertionID
        )
        if kr == kIOReturnSuccess {
            wakeAssertionID = assertionID
        }
        // Wait for display hardware to wake first
        for _ in 0..<18 {
            if !isDisplayAsleep() { break }
            try? await Task.sleep(nanoseconds: 150_000_000)
        }
        // Post a zero-delta mouse move at current cursor position to dismiss macOS 14–27 passwordless shield
        let curLoc = CGEvent(source: nil)?.location ?? CGPoint(x: 400, y: 400)
        let src = CGEventSource(stateID: .hidSystemState)
        CGEvent(mouseEventSource: src, mouseType: .mouseMoved, mouseCursorPosition: curLoc, mouseButton: .left)?
            .post(tap: .cghidEventTap)

        // Wait up to 1.8s for passwordless shield (`CGSSessionScreenIsLocked`) to clear
        for _ in 0..<12 {
            if !isDisplayAsleep() && !isScreenLocked() {
                try? await Task.sleep(nanoseconds: 200_000_000)
                return true
            }
            try? await Task.sleep(nanoseconds: 150_000_000)
        }
        return true
    }

    private func releaseWakeAssertion() {
        if wakeAssertionID != 0 {
            _ = IOPMAssertionRelease(wakeAssertionID)
            wakeAssertionID = 0
        }
    }

    /// Detect genuine physical human input since `since` (ignoring third-party display-manager IOKit assertions
    /// and our own synthetic automation events prior to `since`).
    private func hasPhysicalHumanInput(since baselineTime: Date, baselineCursor: CGPoint?) -> Bool {
        let elapsedSinceBaseline = max(0.0, Date().timeIntervalSince(baselineTime))
        // Check physical click / key / scroll events strictly newer than baselineTime
        let strongTypes: [CGEventType] = [.leftMouseDown, .rightMouseDown, .keyDown, .scrollWheel]
        let minStrongAge = strongTypes
            .map { CGEventSource.secondsSinceLastEventType(.hidSystemState, eventType: $0) }
            .min() ?? 999.0
        if minStrongAge + 0.15 < elapsedSinceBaseline {
            return true
        }
        // Check real cursor displacement (> 16px) to avoid false positives from zero-delta wake nudges
        if let base = baselineCursor, let nowLoc = CGEvent(source: nil)?.location {
            let dist = hypot(nowLoc.x - base.x, nowLoc.y - base.y)
            if dist > 16.0 {
                return true
            }
        }
        return false
    }

    /// Turn the display back off via native `/usr/bin/pmset displaysleepnow` and VERIFY + RETRY
    /// up to 4 attempts across ~15s (outlasting third-party display-manager wake hooks),
    /// aborting immediately if the user physically touches mouse/keyboard.
    func putDisplayBackToSleepIfIdle() async -> Bool {
        releaseWakeAssertion()
        guard !isDisplayAsleep() else { return true }

        // Let our last synthetic input and window-restore settle first
        try? await Task.sleep(nanoseconds: 850_000_000)
        let baselineTime = max(lastFetchCompletedAt, Date())
        let baselineCursor = cursorAfterFetch ?? CGEvent(source: nil)?.location

        // Retry schedule covers ~15s total so third-party display managers (~10s wake hooks) cannot leave display stuck ON
        let retryDelaysNs: [UInt64] = [0, 2_500_000_000, 4_000_000_000, 5_000_000_000]
        for delayNs in retryDelaysNs {
            if delayNs > 0 {
                try? await Task.sleep(nanoseconds: delayNs)
            }
            if isDisplayAsleep() { return true }
            if hasPhysicalHumanInput(since: baselineTime, baselineCursor: baselineCursor) {
                return false
            }

            let proc = Process()
            proc.executableURL = URL(fileURLWithPath: "/usr/bin/pmset")
            proc.arguments = ["displaysleepnow"]
            _ = try? {
                try proc.run()
                proc.waitUntilExit()
            }()

            // Wait 1.6s and confirm the display actually went to sleep
            try? await Task.sleep(nanoseconds: 1_600_000_000)
            if isDisplayAsleep() {
                return true
            }
        }
        return isDisplayAsleep()
    }

    /// Wait until the user has stopped typing/moving mouse for `idleSeconds`.
    /// When the display is asleep, user is already idle -> return immediately so fetchFullText can wake & verify.
    func waitForIdleWindow(idleSeconds: Double, maxWaitSeconds: Double = 45.0) async -> Bool {
        if isDisplayAsleep() { return true }
        if isScreenLocked() { return false }
        let deadline = Date().addingTimeInterval(maxWaitSeconds)
        let target = max(0.0, idleSeconds)
        while Date() < deadline {
            if isDisplayAsleep() { return true }
            if isScreenLocked() { return false }
            if secondsSinceLastUserInput() >= target {
                return true
            }
            try? await Task.sleep(nanoseconds: 450_000_000)
        }
        return isDisplayAsleep() || !isScreenLocked()
    }

    func fetchFullText(
        sender: String,
        previewText: String,
        isImageNotice: Bool
    ) async -> FullTextFetchOutcome {
        if isGenuinelyLockedWhileAwake() {
            return FullTextFetchOutcome(fullText: nil, method: "screen_locked", detail: "当前处于密码锁屏界面，无法操作微信窗口，已退回通知预览")
        }
        guard AXIsProcessTrusted() else {
            return FullTextFetchOutcome(fullText: nil, method: "no_ax", detail: "缺少辅助功能权限，已退回通知预览")
        }
        guard let wechatApp = NSRunningApplication.runningApplications(withBundleIdentifier: Self.wechatBundleId).first else {
            return FullTextFetchOutcome(fullText: nil, method: "wechat_not_running", detail: "微信未运行，已退回通知预览")
        }

        let wokeDisplay = await wakeDisplayIfAsleep()

        // After waking the display, check if macOS STILL requires a password (genuinely locked via Ctrl+Cmd+Q)
        if isScreenLocked() {
            return FullTextFetchOutcome(
                fullText: nil,
                method: "screen_locked",
                detail: "唤醒后检测到密码锁屏界面，已跳过切微信并准备恢复息屏",
                didWakeDisplay: wokeDisplay
            )
        }

        let previousApp = await MainActor.run { NSWorkspace.shared.frontmostApplication }
        let savedClipboard = await MainActor.run { NSPasteboard.general.string(forType: .string) }

        let rawOutcome = await performFetchInsideWeChat(
            wechatApp: wechatApp,
            sender: sender,
            previewText: previewText,
            isImageNotice: isImageNotice
        )

        // Synchronously restore clipboard and previous frontmost app BEFORE returning to the serial queue
        await MainActor.run {
            if let saved = savedClipboard {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(saved, forType: .string)
            }
            if let prev = previousApp, prev.processIdentifier != wechatApp.processIdentifier {
                prev.activate(options: [.activateIgnoringOtherApps])
            }
        }
        // Record settled timestamp & cursor position so putDisplayBackToSleepIfIdle ignores our own synthetic input
        try? await Task.sleep(nanoseconds: 250_000_000)
        lastFetchCompletedAt = Date()
        cursorAfterFetch = CGEvent(source: nil)?.location
        return FullTextFetchOutcome(
            fullText: rawOutcome.fullText,
            method: rawOutcome.method,
            detail: wokeDisplay ? "\(rawOutcome.detail)（已临时亮屏抓取）" : rawOutcome.detail,
            didWakeDisplay: wokeDisplay
        )
    }

    private func performFetchInsideWeChat(
        wechatApp: NSRunningApplication,
        sender: String,
        previewText: String,
        isImageNotice: Bool
    ) async -> FullTextFetchOutcome {
        // 1. Bring WeChat main window to foreground (openApplication reopens closed/hidden main window!)
        let broughtUp = await bringWeChatToForeground(wechatApp)
        if !broughtUp {
            return FullTextFetchOutcome(fullText: nil, method: "activate_failed", detail: "无法唤起微信主窗口，已退回通知预览")
        }

        let searchTarget = sender.trimmingCharacters(in: .whitespacesAndNewlines)
        if !searchTarget.isEmpty && searchTarget != "微信消息" && searchTarget != "微信通知" {
            postKeyCombo(keyCode: 3, flags: .maskCommand) // Cmd+F
            try? await Task.sleep(nanoseconds: 240_000_000)
            postKeyCombo(keyCode: 0, flags: .maskCommand) // Cmd+A (clear any leftover search text)
            try? await Task.sleep(nanoseconds: 80_000_000)
            await MainActor.run {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(searchTarget, forType: .string)
            }
            postKeyCombo(keyCode: 9, flags: .maskCommand) // Cmd+V
            try? await Task.sleep(nanoseconds: 450_000_000)
            postKeyCombo(keyCode: 36, flags: [])          // Return
            try? await Task.sleep(nanoseconds: 450_000_000)
        }

        // 2. Capture WeChat front window via CGWindowListCreateImage (requires Screen Recording)
        guard CGPreflightScreenCaptureAccess() else {
            return FullTextFetchOutcome(fullText: nil, method: "no_screen_perm", detail: "缺少屏幕录制权限，无法定位消息气泡，已使用通知预览")
        }
        guard let (windowImage, windowBounds) = await captureWeChatMainWindowWithRetry(pid: wechatApp.processIdentifier) else {
            return FullTextFetchOutcome(fullText: nil, method: "window_not_visible", detail: "未检测到可见的微信聊天主窗口，已使用通知预览")
        }

        let boxes = VisionOCRHelper.recognizeTextLines(in: windowImage)
        if isImageNotice {
            // For image notices, aggregate right-pane OCR text as fallback context
            let rightPaneText = boxes
                .filter { $0.normalizedRect.minX > 0.28 && $0.normalizedRect.midY > 0.20 }
                .sorted { $0.normalizedRect.midY > $1.normalizedRect.midY }
                .map { $0.text }
                .joined(separator: "\n")
            if rightPaneText.count > previewText.count {
                return FullTextFetchOutcome(fullText: rightPaneText, method: "vision_pane_ocr", detail: "已通过本机 OCR 提取聊天区文字")
            }
            return FullTextFetchOutcome(fullText: nil, method: "image_unexpanded", detail: "图片消息未展开，已保留原预览")
        }

        let anchor = MessagePreFilter.extractBubbleAnchor(from: previewText)
        guard let matchedBox = VisionOCRHelper.findBestMatchingMessageBox(anchor: anchor, in: boxes) else {
            return FullTextFetchOutcome(fullText: nil, method: "bubble_not_found", detail: "未在当前聊天区定位到对应气泡，已退回通知预览")
        }

        // 3. Right-click the matched bubble -> OCR context menu -> click "复制"
        let sentinel = "__FREESLOT_SENTINEL_\(UUID().uuidString)__"
        await MainActor.run {
            NSPasteboard.general.clearContents()
            NSPasteboard.general.setString(sentinel, forType: .string)
        }

        let bubblePt = VisionOCRHelper.screenPoint(for: matchedBox.normalizedRect, inside: windowBounds)
        postRightClick(at: bubblePt)
        try? await Task.sleep(nanoseconds: 320_000_000)

        let menuRect = CGRect(
            x: max(0, bubblePt.x - 40),
            y: max(0, bubblePt.y - 240),
            width: 300,
            height: 460
        )
        if let menuImg = CGWindowListCreateImage(menuRect, .optionOnScreenOnly, kCGNullWindowID, [.bestResolution]) {
            let menuBoxes = VisionOCRHelper.recognizeTextLines(in: menuImg)
            if let copyBox = VisionOCRHelper.findCopyMenuItem(in: menuBoxes) {
                let copyPt = VisionOCRHelper.screenPoint(for: copyBox.normalizedRect, inside: menuRect)
                postLeftClick(at: copyPt)
                try? await Task.sleep(nanoseconds: 220_000_000)

                let copied = await MainActor.run { NSPasteboard.general.string(forType: .string) }
                if let copied, copied != sentinel, !copied.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    return FullTextFetchOutcome(
                        fullText: copied,
                        method: "ocr_right_click_copy",
                        detail: "已通过 OCR 定位气泡并完整复制（\(copied.count) 字）"
                    )
                }
            }
        }

        // Dismiss open context menu if copy wasn't clicked
        postKeyCombo(keyCode: 53, flags: []) // Escape

        // Fallback: stitch right-pane OCR text around the matched bubble
        let nearbyOCR = boxes
            .filter { $0.normalizedRect.minX > 0.28 && abs($0.normalizedRect.midY - matchedBox.normalizedRect.midY) < 0.28 }
            .sorted { $0.normalizedRect.midY > $1.normalizedRect.midY }
            .map { $0.text }
            .joined(separator: "\n")
        if nearbyOCR.count > previewText.count + 8 {
            return FullTextFetchOutcome(fullText: nearbyOCR, method: "vision_fallback_ocr", detail: "右键复制未命中，已降级为气泡区域 OCR（\(nearbyOCR.count) 字）")
        }

        return FullTextFetchOutcome(fullText: nil, method: "copy_failed", detail: "未获取到更长正文，已使用通知原文")
    }

    private func bringWeChatToForeground(_ wechatApp: NSRunningApplication) async -> Bool {
        if let appURL = wechatApp.bundleURL {
            let cfg = NSWorkspace.OpenConfiguration()
            cfg.activates = true
            _ = try? await NSWorkspace.shared.openApplication(at: appURL, configuration: cfg)
        }
        let activated = await MainActor.run {
            wechatApp.unhide()
            return wechatApp.activate(options: [.activateIgnoringOtherApps])
        }
        try? await Task.sleep(nanoseconds: 350_000_000)
        return activated
    }

    private func captureWeChatMainWindowWithRetry(pid: pid_t) async -> (CGImage, CGRect)? {
        for attempt in 0..<5 {
            if let captured = captureWeChatMainWindow(pid: pid) {
                return captured
            }
            if attempt < 4 {
                try? await Task.sleep(nanoseconds: 180_000_000)
            }
        }
        return nil
    }

    private func captureWeChatMainWindow(pid: pid_t) -> (CGImage, CGRect)? {
        guard let infoList = CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]] else {
            return nil
        }
        var bestId: CGWindowID?
        var bestBounds: CGRect = .zero
        var bestArea: CGFloat = 0

        for info in infoList {
            guard let ownerPid = info[kCGWindowOwnerPID as String] as? pid_t, ownerPid == pid,
                  let layer = info[kCGWindowLayer as String] as? Int, layer == 0,
                  let winNum = info[kCGWindowNumber as String] as? CGWindowID,
                  let boundsDict = info[kCGWindowBounds as String] as? NSDictionary,
                  let rect = CGRect(dictionaryRepresentation: boundsDict) else {
                continue
            }
            let area = rect.width * rect.height
            if rect.width >= 420 && rect.height >= 320 && area > bestArea {
                bestArea = area
                bestId = winNum
                bestBounds = rect
            }
        }

        guard let winId = bestId,
              let img = CGWindowListCreateImage(.null, .optionIncludingWindow, winId, [.boundsIgnoreFraming, .bestResolution]) else {
            return nil
        }
        return (img, bestBounds)
    }

    private func postKeyCombo(keyCode: CGKeyCode, flags: CGEventFlags) {
        let src = CGEventSource(stateID: .hidSystemState)
        if let down = CGEvent(keyboardEventSource: src, virtualKey: keyCode, keyDown: true) {
            down.flags = flags
            down.post(tap: .cghidEventTap)
        }
        if let up = CGEvent(keyboardEventSource: src, virtualKey: keyCode, keyDown: false) {
            up.flags = flags
            up.post(tap: .cghidEventTap)
        }
    }

    private func postRightClick(at pt: CGPoint) {
        let src = CGEventSource(stateID: .hidSystemState)
        CGEvent(mouseEventSource: src, mouseType: .mouseMoved, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
        usleep(40_000)
        CGEvent(mouseEventSource: src, mouseType: .rightMouseDown, mouseCursorPosition: pt, mouseButton: .right)?.post(tap: .cghidEventTap)
        usleep(40_000)
        CGEvent(mouseEventSource: src, mouseType: .rightMouseUp, mouseCursorPosition: pt, mouseButton: .right)?.post(tap: .cghidEventTap)
    }

    private func postLeftClick(at pt: CGPoint) {
        let src = CGEventSource(stateID: .hidSystemState)
        CGEvent(mouseEventSource: src, mouseType: .mouseMoved, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
        usleep(35_000)
        CGEvent(mouseEventSource: src, mouseType: .leftMouseDown, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
        usleep(35_000)
        CGEvent(mouseEventSource: src, mouseType: .leftMouseUp, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
    }
}
