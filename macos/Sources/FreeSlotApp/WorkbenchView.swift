import AppKit
import Foundation
import FreeSlotCore
import SwiftUI
import UniformTypeIdentifiers

enum WorkbenchTab: String, CaseIterable, Identifiable {
    case overview = "任务队列与记录"
    case inbox = "云端收件箱"
    case groupSummary = "群聊总结"
    case ai = "AI 引擎"
    case filter = "监听与过滤"
    case cloud = "云端绑定"

    var id: String { rawValue }
}

final class WorkbenchUIState: ObservableObject {
    @Published var selectedTab: WorkbenchTab = .overview
    @Published var manualSender: String = ""
    @Published var manualText: String = ""
    @Published var bindInput: String = ""
    @Published var newListEntry: String = ""
    @Published var showApiKey: Bool = false
    @Published var showSyncToken: Bool = false

    // Group summary tab state (preserved across tab switches)
    @Published var summaryGroupQuery: String = ""
    @Published var summaryStartTime: Date = Date().addingTimeInterval(-3 * 3600)
    @Published var summaryEndTime: Date = Date()
    @Published var summaryCustomFocus: String = ""
    @Published var summaryExtraText: String = ""
    @Published var showSummaryPreviewMessages: Bool = false
}

struct WorkbenchView: View {
    @ObservedObject var controller: FreeSlotController
    @StateObject private var ui = WorkbenchUIState()

    var body: some View {
        VStack(spacing: 0) {
            headerBar
            Divider()
            HStack(spacing: 0) {
                sidebar
                Divider()
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        switch ui.selectedTab {
                        case .overview: overviewSection
                        case .inbox: cloudInboxSection
                        case .groupSummary: groupSummarySection
                        case .ai: aiSection
                        case .filter: filterSection
                        case .cloud: cloudBindSection
                        }
                    }
                    .padding(20)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            Divider()
            footerStatusBar
        }
        .frame(minWidth: 780, minHeight: 560)
        .onAppear {
            controller.refreshPermissions()
        }
    }

    private var headerBar: some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 9, style: .continuous)
                    .fill(LinearGradient(
                        colors: [Color(red: 0.35, green: 0.34, blue: 0.84), Color(red: 0.06, green: 0.73, blue: 0.51)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    ))
                    .frame(width: 32, height: 32)
                Image(systemName: "calendar.badge.clock")
                    .foregroundColor(.white)
                    .font(.system(size: 15, weight: .semibold))
            }
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text("空隙 · FreeSlot macOS 伴侣")
                        .font(.headline)
                    Text(controller.config.monitoringEnabled ? "监听中" : "已暂停")
                        .font(.caption2.bold())
                        .padding(.horizontal, 7)
                        .padding(.vertical, 2)
                        .background(controller.config.monitoringEnabled ? Color.green.opacity(0.15) : Color.secondary.opacity(0.15))
                        .foregroundColor(controller.config.monitoringEnabled ? .green : .secondary)
                        .clipShape(Capsule())
                    if controller.isProcessingQueue || controller.queuedCount > 0 {
                        Text("队列处理中 (\(controller.queuedCount))")
                            .font(.caption2.bold())
                            .padding(.horizontal, 7)
                            .padding(.vertical, 2)
                            .background(Color.indigo.opacity(0.15))
                            .foregroundColor(.indigo)
                            .clipShape(Capsule())
                    }
                }
                Text("微信通知智能监听 · 闲时自动切窗复制长文 · AI 提炼日程并同步云端与手机")
                    .font(.caption)
                    .foregroundColor(.secondary)
            }
            Spacer()
            Toggle("自动监听", isOn: Binding(
                get: { controller.config.monitoringEnabled },
                set: { val in
                    var next = controller.config
                    next.monitoringEnabled = val
                    controller.saveConfig(next)
                }
            ))
            .toggleStyle(.switch)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .background(Color(nsColor: .windowBackgroundColor))
    }

    private var sidebar: some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(WorkbenchTab.allCases) { tab in
                let active = ui.selectedTab == tab
                Button {
                    ui.selectedTab = tab
                    if tab == .inbox {
                        Task { await controller.refreshCloudInbox() }
                    } else if tab == .overview {
                        controller.refreshPermissions()
                    } else if tab == .groupSummary {
                        controller.syncChatArchiveFromUsernoted()
                        ui.summaryEndTime = Date()
                        if ui.summaryGroupQuery.isEmpty, let first = controller.knownGroups.first {
                            ui.summaryGroupQuery = first.name
                        }
                    }
                } label: {
                    HStack {
                        Image(systemName: iconName(for: tab))
                            .frame(width: 18)
                        Text(tab.rawValue)
                            .font(.system(size: 13, weight: active ? .semibold : .regular))
                        Spacer()
                        if tab == .inbox {
                            let pend = controller.cloudInboxItems.filter { $0.state == "pending" }.count
                            if pend > 0 {
                                Text("\(pend)")
                                    .font(.caption2.bold())
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 1)
                                    .background(Color.orange.opacity(0.2))
                                    .foregroundColor(.orange)
                                    .clipShape(Capsule())
                            }
                        }
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 8)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(active ? Color.accentColor.opacity(0.14) : Color.clear)
                    .foregroundColor(active ? .accentColor : .primary)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                }
                .buttonStyle(.plain)
            }
            Spacer()
        }
        .padding(10)
        .frame(width: 168)
        .background(Color(nsColor: .controlBackgroundColor).opacity(0.55))
    }

    private func iconName(for tab: WorkbenchTab) -> String {
        switch tab {
        case .overview: return "bolt.horizontal.circle"
        case .inbox: return "tray.and.arrow.down"
        case .groupSummary: return "bubble.left.and.text.bubble.right"
        case .ai: return "sparkles"
        case .filter: return "line.3.horizontal.decrease.circle"
        case .cloud: return "icloud.and.arrow.up"
        }
    }

    // MARK: - Tab 1: Overview & Queue

    private var overviewSection: some View {
        VStack(alignment: .leading, spacing: 16) {
            GroupBox("系统权限自检") {
                VStack(alignment: .leading, spacing: 8) {
                    permissionRow(
                        title: "辅助功能（必需）",
                        subtitle: "监听系统通知横幅 + 长文时自动切微信右键复制完整正文",
                        granted: controller.permissions.accessibilityGranted,
                        actionTitle: "申请 / 打开设置"
                    ) {
                        NotificationWatcher.requestAccessibilityPrompt()
                        NotificationWatcher.openSystemSettings(pane: "Privacy_Accessibility")
                    }
                    Divider()
                    permissionRow(
                        title: "屏幕录制（长文自动复制必需）",
                        subtitle: "仅在需要补抓长文时本地 Vision OCR 定位气泡与「复制」按钮，绝不上传截图",
                        granted: controller.permissions.screenRecordingGranted,
                        actionTitle: "授权 / 打开设置"
                    ) {
                        NotificationWatcher.requestScreenRecordingPrompt()
                        NotificationWatcher.openSystemSettings(pane: "Privacy_ScreenCapture")
                    }
                    Divider()
                    permissionRow(
                        title: "完全磁盘访问（可选补漏）",
                        subtitle: "开启后支持读取系统通知库，勿扰模式或横幅已消失时也能补抓",
                        granted: controller.permissions.fullDiskAccessGranted,
                        actionTitle: "打开设置"
                    ) {
                        NotificationWatcher.openSystemSettings(pane: "Privacy_AllFiles")
                    }
                    if let probe = controller.channelProbe {
                        Divider()
                        VStack(alignment: .leading, spacing: 4) {
                            HStack(spacing: 8) {
                                Image(systemName: (probe.wechatRunning && (probe.axObserverActive || probe.usernotedReadable)) ? "antenna.radiowaves.left.and.right" : "exclamationmark.circle")
                                    .foregroundColor(probe.wechatRunning ? .indigo : .orange)
                                Text(probe.wechatRunning ? "微信运行中" : "未检测到微信进程")
                                    .font(.caption.bold())
                                    .foregroundColor(probe.wechatRunning ? .primary : .orange)
                                Text("·")
                                    .foregroundColor(.secondary)
                                Text(probe.diagnosticNote)
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                                    .lineLimit(2)
                            }
                            if let latest = probe.latestWeChatRecordSummary {
                                Text("通知库最近一条微信记录：\(latest)")
                                    .font(.caption2)
                                    .foregroundColor(.secondary)
                                    .lineLimit(1)
                            }
                        }
                        .padding(.top, 2)
                    }
                    HStack {
                        Text("提示：请在微信「设置 → 通知」中开启「新消息通知」与「通知显示消息详情」。")
                            .font(.caption)
                            .foregroundColor(.secondary)
                        Spacer()
                        Button("检测微信通道") { controller.runChannelProbe() }
                            .controlSize(.small)
                        Button("刷新状态") { controller.refreshPermissions() }
                            .controlSize(.small)
                    }
                    .padding(.top, 2)
                }
                .padding(6)
            }

            GroupBox("快速测试 / 手动喂给 AI（支持粘贴长通知或导入截图）") {
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 8) {
                        TextField("来源会话（可选，如：班级群）", text: $ui.manualSender)
                            .textFieldStyle(.roundedBorder)
                        Button("选图 OCR 提炼") {
                            let panel = NSOpenPanel()
                            panel.allowedContentTypes = [.png, .jpeg, .heic, .tiff]
                            panel.allowsMultipleSelection = false
                            if panel.runModal() == .OK, let url = panel.url {
                                controller.submitImageFile(url: url)
                            }
                        }
                        Button("提交 AI 提炼") {
                            controller.submitManualText(sender: ui.manualSender, text: ui.manualText)
                            ui.manualText = ""
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(ui.manualText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                    TextEditor(text: $ui.manualText)
                        .font(.system(size: 12.5))
                        .frame(height: 68)
                        .overlay(RoundedRectangle(cornerRadius: 6).stroke(Color.secondary.opacity(0.25)))
                    Text("例：明天下午 14:30 在 B座 201 会议室开例会，全员必须参加；另：本周六晚 19:00 有开源分享沙龙，感兴趣可自愿报名。")
                        .font(.caption2)
                        .foregroundColor(.secondary)
                }
                .padding(6)
            }

            GroupBox {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("实时微信通知探针（最近原始捕获 \(controller.rawEvents.count) 条 · 重启自动保留）")
                            .font(.caption.bold())
                            .foregroundColor(.secondary)
                        Spacer()
                        Button("拉取最近 5 条微信通知") { controller.pullRecentWeChatHistory(limit: 5) }
                            .controlSize(.mini)
                    }
                    if controller.rawEvents.isEmpty {
                        Text("等待新微信通知到达… 只要微信弹出新消息通知（哪怕是普通“测试”消息），都会第一时间显示在这里；也可点右上角回溯最近 5 条系统通知库记录。")
                            .font(.caption)
                            .foregroundColor(.secondary)
                            .frame(maxWidth: .infinity, alignment: .center)
                            .padding(.vertical, 10)
                    } else {
                        VStack(alignment: .leading, spacing: 6) {
                            ForEach(controller.rawEvents.prefix(10)) { ev in
                                HStack(alignment: .top, spacing: 8) {
                                    Text(ev.sourceChannel == "usernoted" ? "通知库" : "横幅AX")
                                        .font(.caption2.bold())
                                        .padding(.horizontal, 6)
                                        .padding(.vertical, 2)
                                        .background(Color.indigo.opacity(0.12))
                                        .foregroundColor(.indigo)
                                        .clipShape(Capsule())
                                    VStack(alignment: .leading, spacing: 2) {
                                        HStack(spacing: 6) {
                                            Text(ev.sender).font(.caption.bold())
                                            Text(ev.passedPreFilter ? "已进入 AI 队列" : "已过滤：\(ev.reason)")
                                                .font(.caption2)
                                                .foregroundColor(ev.passedPreFilter ? .green : .secondary)
                                        }
                                        Text(ev.previewText)
                                            .font(.caption)
                                            .foregroundColor(.primary.opacity(0.85))
                                            .lineLimit(2)
                                    }
                                    Spacer()
                                    Button("交 AI 提炼") { controller.forceProcessRawEvent(ev) }
                                        .controlSize(.mini)
                                }
                                .padding(.vertical, 4)
                                if ev.id != controller.rawEvents.prefix(10).last?.id {
                                    Divider()
                                }
                            }
                        }
                    }
                }
                .padding(6)
            }

            GroupBox {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text("最近捕获与任务队列记录（\(controller.records.count) · 本地持久化）")
                            .font(.caption.bold())
                            .foregroundColor(.secondary)
                        Spacer()
                        if !controller.records.isEmpty || !controller.rawEvents.isEmpty {
                            Button("清空历史") { controller.clearHistory() }
                                .controlSize(.mini)
                        }
                    }
                    if controller.records.isEmpty {
                        Text("暂无捕获记录。收到含日程特征的微信通知，或在上方手动粘贴测试通知后将在此实时显示处理进度。")
                            .font(.caption)
                            .foregroundColor(.secondary)
                            .frame(maxWidth: .infinity, alignment: .center)
                            .padding(.vertical, 18)
                    } else {
                        VStack(alignment: .leading, spacing: 10) {
                            ForEach(controller.records.prefix(50)) { rec in
                                recordCard(rec)
                            }
                        }
                    }
                }
                .padding(6)
            }
        }
    }

    private func permissionRow(
        title: String,
        subtitle: String,
        granted: Bool,
        actionTitle: String,
        action: @escaping () -> Void
    ) -> some View {
        HStack(spacing: 10) {
            Image(systemName: granted ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                .foregroundColor(granted ? .green : .orange)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.system(size: 13, weight: .semibold))
                Text(subtitle).font(.caption).foregroundColor(.secondary)
            }
            Spacer()
            if granted {
                Text("已授权").font(.caption.bold()).foregroundColor(.green)
            } else {
                Button(actionTitle, action: action).controlSize(.small)
            }
        }
    }

    private func recordCard(_ rec: CaptureRecord) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(rec.sender).font(.system(size: 13, weight: .bold))
                if rec.usedFullTextFetch {
                    Text("已取全文")
                        .font(.caption2.bold())
                        .padding(.horizontal, 6)
                        .padding(.vertical, 1)
                        .background(Color.indigo.opacity(0.14))
                        .foregroundColor(.indigo)
                        .clipShape(Capsule())
                }
                if !rec.contextBefore.isEmpty || !rec.contextAfter.isEmpty {
                    Text("前\(rec.contextBefore.count)/后\(rec.contextAfter.count)联想")
                        .font(.caption2.bold())
                        .padding(.horizontal, 6)
                        .padding(.vertical, 1)
                        .background(Color.teal.opacity(0.14))
                        .foregroundColor(.teal)
                        .clipShape(Capsule())
                }
                if rec.extractedItems.count > 1 {
                    Text("拆分 \(rec.extractedItems.count) 条")
                        .font(.caption2.bold())
                        .padding(.horizontal, 6)
                        .padding(.vertical, 1)
                        .background(Color.purple.opacity(0.14))
                        .foregroundColor(.purple)
                        .clipShape(Capsule())
                }
                Spacer()
                Text(stateBadgeText(rec.state))
                    .font(.caption2.bold())
                    .padding(.horizontal, 7)
                    .padding(.vertical, 2)
                    .background(stateBadgeColor(rec.state).opacity(0.14))
                    .foregroundColor(stateBadgeColor(rec.state))
                    .clipShape(Capsule())
            }
            Text(rec.fullText.isEmpty ? rec.previewText : rec.fullText)
                .font(.caption)
                .lineLimit(3)
                .foregroundColor(.primary.opacity(0.85))
            HStack {
                Text(rec.statusDetail).font(.caption2).foregroundColor(.secondary)
                Spacer()
                if rec.state == .failed {
                    Button("重试") { controller.retryRecord(rec) }.controlSize(.mini)
                }
            }
            if !rec.extractedItems.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(Array(rec.extractedItems.enumerated()), id: \.offset) { _, it in
                        HStack(spacing: 6) {
                            Text(it.action == .autoConfirmed ? "自动上云" : "手机待确认")
                                .font(.caption2.bold())
                                .foregroundColor(it.action == .autoConfirmed ? .red : .orange)
                            Text("\(it.date) \(it.start)–\(it.end) · \(it.title)")
                                .font(.caption)
                            if !it.location.isEmpty {
                                Text("@\(it.location)").font(.caption2).foregroundColor(.secondary)
                            }
                        }
                    }
                }
                .padding(8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color.secondary.opacity(0.07))
                .clipShape(RoundedRectangle(cornerRadius: 8))
            }
        }
        .padding(10)
        .background(Color(nsColor: .controlBackgroundColor))
        .clipShape(RoundedRectangle(cornerRadius: 10))
    }

    private func stateBadgeText(_ s: CaptureTaskState) -> String {
        switch s {
        case .queued: return "排队中"
        case .waitingIdle: return "等待空闲"
        case .fetchingFullText: return "切窗取全文"
        case .analyzingAI: return "AI 提炼中"
        case .uploadedAutoConfirmed: return "已自动上云"
        case .uploadedPending: return "已发手机待确认"
        case .ignored: return "已忽略"
        case .failed: return "失败"
        }
    }

    private func stateBadgeColor(_ s: CaptureTaskState) -> Color {
        switch s {
        case .uploadedAutoConfirmed: return .green
        case .uploadedPending: return .orange
        case .failed: return .red
        case .ignored: return .secondary
        default: return .indigo
        }
    }

    // MARK: - Tab 2: Cloud Inbox

    private var cloudInboxSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("云端私密日程收件箱").font(.headline)
                    Text("仅通过独立同步令牌访问，绝不出现在公网日程页中。不确定活动可在手机「空隙」或此处确认/忽略。")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
                Spacer()
                Button("刷新") { Task { await controller.refreshCloudInbox() } }
            }

            if !controller.config.isCloudBound {
                Text("尚未绑定云端服务端，请先前往「云端绑定」粘贴 freeslot://bind 口令。")
                    .font(.caption)
                    .foregroundColor(.orange)
            } else if controller.cloudInboxItems.isEmpty {
                Text("收件箱为空。")
                    .font(.caption)
                    .foregroundColor(.secondary)
                    .padding(.vertical, 24)
            } else {
                ForEach(controller.cloudInboxItems) { item in
                    VStack(alignment: .leading, spacing: 6) {
                        HStack {
                            Text(item.title).font(.system(size: 13.5, weight: .bold))
                            Spacer()
                            Text(cloudStateLabel(item.state, phoneSynced: item.phoneSynced ?? false))
                                .font(.caption2.bold())
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(cloudStateColor(item.state).opacity(0.14))
                                .foregroundColor(cloudStateColor(item.state))
                                .clipShape(Capsule())
                        }
                        Text("\(item.date)  \(item.start)–\(item.end)  ·  \(item.slotStatus == "tentative" ? "轻忙" : "忙碌")" + ((item.location ?? "").isEmpty ? "" : "  ·  \(item.location!)"))
                            .font(.caption.monospacedDigit())
                            .foregroundColor(.primary)
                        if let reason = item.decisionReason, !reason.isEmpty {
                            Text("AI 判断：\(reason)").font(.caption2).foregroundColor(.secondary)
                        }
                        if let sender = item.sourceSender, !sender.isEmpty {
                            Text("来源：\(sender)").font(.caption2).foregroundColor(.secondary)
                        }
                        HStack(spacing: 8) {
                            if item.state == "pending" {
                                Button("直接确认上云") {
                                    Task { await controller.performCloudItemAction(itemId: item.id, action: "accept") }
                                }
                                .controlSize(.small)
                                .buttonStyle(.borderedProminent)
                                Button("忽略") {
                                    Task { await controller.performCloudItemAction(itemId: item.id, action: "dismiss") }
                                }
                                .controlSize(.small)
                            } else if item.state == "auto_confirmed" || item.state == "accepted" {
                                Button("撤销此日程") {
                                    Task { await controller.performCloudItemAction(itemId: item.id, action: "revert") }
                                }
                                .controlSize(.small)
                            }
                        }
                    }
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color(nsColor: .controlBackgroundColor))
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                }
            }
        }
    }

    private func cloudStateLabel(_ state: String, phoneSynced: Bool) -> String {
        switch state {
        case "auto_confirmed": return phoneSynced ? "已自动生效 · 手机已入日历" : "已自动生效 · 待手机写入日历"
        case "pending": return "等待手机确认"
        case "accepted": return phoneSynced ? "已确认 · 手机已入日历" : "已确认 · 待手机写入日历"
        case "dismissed": return "已忽略"
        case "reverted": return "已撤销"
        default: return state
        }
    }

    private func cloudStateColor(_ state: String) -> Color {
        switch state {
        case "auto_confirmed", "accepted": return .green
        case "pending": return .orange
        default: return .secondary
        }
    }

    // MARK: - Tab 3: Group Chat AI Summary

    private var groupSummarySection: some View {
        let groups = controller.knownGroups
        let matchedMessages = controller.messagesForGroupSummary(
            groupQuery: ui.summaryGroupQuery,
            start: ui.summaryStartTime,
            end: ui.summaryEndTime
        )
        let hasExtra = !ui.summaryExtraText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty

        return VStack(alignment: .leading, spacing: 14) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("群聊时段 AI 总结").font(.headline)
                    Text("本地 SQLite 永久全量归档所有捕获的微信消息（不限条数与天数，已累计归档 \(controller.totalArchivedMessageCount) 条，0600 私有存储）。")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
                Spacer()
                Button("刷新归档") {
                    controller.syncChatArchiveFromUsernoted()
                    ui.summaryEndTime = Date()
                }
                .controlSize(.small)
            }

            GroupBox("选择目标群聊与时间段") {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 8) {
                        Text("目标群聊")
                            .font(.system(size: 13, weight: .medium))
                            .frame(width: 64, alignment: .leading)
                        TextField("输入群名关键词，或从右侧下拉选择（留空汇总全部）", text: $ui.summaryGroupQuery)
                            .textFieldStyle(.roundedBorder)
                        Menu {
                            Button("全部已捕获群聊（\(controller.totalArchivedMessageCount) 条）") {
                                ui.summaryGroupQuery = ""
                            }
                            if !groups.isEmpty { Divider() }
                            ForEach(groups, id: \.name) { g in
                                Button("\(g.name)（\(g.count) 条）") {
                                    ui.summaryGroupQuery = g.name
                                }
                            }
                        } label: {
                            Label("选群 (\(groups.count))", systemImage: "chevron.down.circle")
                        }
                        .frame(width: 118)
                    }

                    HStack(spacing: 6) {
                        Text("快捷时段")
                            .font(.system(size: 13, weight: .medium))
                            .frame(width: 64, alignment: .leading)
                        Button("近 1 小时") { applySummaryRange(hoursBack: 1) }.controlSize(.small)
                        Button("近 3 小时") { applySummaryRange(hoursBack: 3) }.controlSize(.small)
                        Button("今天") { applySummaryToday() }.controlSize(.small)
                        Button("昨天") { applySummaryYesterday() }.controlSize(.small)
                        Button("近 3 天") { applySummaryRange(hoursBack: 72) }.controlSize(.small)
                        Spacer()
                    }

                    HStack(spacing: 12) {
                        Text("自定义")
                            .font(.system(size: 13, weight: .medium))
                            .frame(width: 64, alignment: .leading)
                        DatePicker("从", selection: $ui.summaryStartTime, displayedComponents: [.date, .hourAndMinute])
                            .labelsHidden()
                        Text("至").foregroundColor(.secondary)
                        DatePicker("至", selection: $ui.summaryEndTime, displayedComponents: [.date, .hourAndMinute])
                            .labelsHidden()
                        Spacer()
                    }

                    HStack(spacing: 8) {
                        Text("重点提问")
                            .font(.system(size: 13, weight: .medium))
                            .frame(width: 64, alignment: .leading)
                        TextField("可选，如：有没有提到作业截止时间、考试范围或点名安排？", text: $ui.summaryCustomFocus)
                            .textFieldStyle(.roundedBorder)
                    }

                    VStack(alignment: .leading, spacing: 4) {
                        Text("补充粘贴聊天记录（可选：若该群开了免打扰导致无系统通知，可在微信多选复制后粘贴到此处一起总结）")
                            .font(.caption)
                            .foregroundColor(.secondary)
                        TextEditor(text: $ui.summaryExtraText)
                            .font(.system(size: 12))
                            .frame(height: 58)
                            .overlay(RoundedRectangle(cornerRadius: 6).stroke(Color.secondary.opacity(0.25)))
                    }

                    HStack(spacing: 10) {
                        Label("命中该时段消息 \(matchedMessages.count) 条", systemImage: "text.bubble")
                            .font(.caption.bold())
                            .foregroundColor(matchedMessages.isEmpty ? .secondary : .indigo)
                        if !matchedMessages.isEmpty {
                            Button(ui.showSummaryPreviewMessages ? "收起消息预览" : "预览原始消息") {
                                ui.showSummaryPreviewMessages.toggle()
                            }
                            .controlSize(.mini)
                        }
                        Spacer()
                        Button {
                            Task {
                                await controller.generateGroupSummary(
                                    groupQuery: ui.summaryGroupQuery,
                                    start: ui.summaryStartTime,
                                    end: ui.summaryEndTime,
                                    extraPastedText: ui.summaryExtraText,
                                    customFocus: ui.summaryCustomFocus
                                )
                            }
                        } label: {
                            HStack(spacing: 6) {
                                if controller.isSummarizingGroup {
                                    ProgressView().controlSize(.small)
                                }
                                Text(controller.isSummarizingGroup ? "AI 总结中…" : "生成 AI 群聊总结")
                            }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(controller.isSummarizingGroup || (matchedMessages.isEmpty && !hasExtra))
                    }

                    if ui.showSummaryPreviewMessages && !matchedMessages.isEmpty {
                        Divider()
                        ScrollView {
                            VStack(alignment: .leading, spacing: 4) {
                                ForEach(matchedMessages.suffix(60)) { m in
                                    Text("[\(formatShortTime(m.timestamp))] \(m.text)")
                                        .font(.caption2.monospacedDigit())
                                        .foregroundColor(.secondary)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                }
                            }
                        }
                        .frame(maxHeight: 130)
                        .padding(6)
                        .background(Color.secondary.opacity(0.06))
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                    }
                }
                .padding(8)
            }

            GroupBox("AI 群聊总结记录（\(controller.groupSummaries.count) · 本地持久化）") {
                if controller.groupSummaries.isEmpty {
                    Text("暂无总结记录。在上方选好群聊与时间段，点击「生成 AI 群聊总结」即可快速梳理爬楼内容。")
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .frame(maxWidth: .infinity, alignment: .center)
                        .padding(.vertical, 20)
                } else {
                    VStack(alignment: .leading, spacing: 12) {
                        ForEach(controller.groupSummaries) { sum in
                            groupSummaryCard(sum)
                        }
                    }
                    .padding(4)
                }
            }
        }
    }

    private func groupSummaryCard(_ sum: GroupSummaryRecord) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(sum.groupName).font(.system(size: 13.5, weight: .bold))
                Text("\(formatShortTime(sum.startTime)) ～ \(formatShortTime(sum.endTime))")
                    .font(.caption2.monospacedDigit())
                    .foregroundColor(.secondary)
                Text("\(sum.messageCount) 条")
                    .font(.caption2.bold())
                    .padding(.horizontal, 6)
                    .padding(.vertical, 1)
                    .background(Color.indigo.opacity(0.12))
                    .foregroundColor(.indigo)
                    .clipShape(Capsule())
                Spacer()
                Button("复制总结") {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(sum.summaryMarkdown, forType: .string)
                    controller.statusBanner = "已复制「\(sum.groupName)」总结到剪贴板"
                }
                .controlSize(.mini)
                Button("提炼日程上云") {
                    controller.extractSchedulesFromSummary(sum)
                    ui.selectedTab = .overview
                }
                .controlSize(.mini)
                Button("删除") {
                    controller.deleteGroupSummary(sum.id)
                }
                .controlSize(.mini)
            }
            Divider()
            Text(sum.summaryMarkdown)
                .font(.system(size: 12.5))
                .textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(12)
        .background(Color(nsColor: .controlBackgroundColor))
        .clipShape(RoundedRectangle(cornerRadius: 10))
    }

    private func applySummaryRange(hoursBack: Double) {
        let now = Date()
        ui.summaryEndTime = now
        ui.summaryStartTime = now.addingTimeInterval(-hoursBack * 3600)
    }

    private func applySummaryToday() {
        let now = Date()
        ui.summaryStartTime = Calendar.current.startOfDay(for: now)
        ui.summaryEndTime = now
    }

    private func applySummaryYesterday() {
        let cal = Calendar.current
        let todayStart = cal.startOfDay(for: Date())
        ui.summaryStartTime = cal.date(byAdding: .day, value: -1, to: todayStart) ?? todayStart.addingTimeInterval(-86400)
        ui.summaryEndTime = todayStart.addingTimeInterval(-1)
    }

    private func formatShortTime(_ date: Date) -> String {
        let df = DateFormatter()
        df.dateFormat = "MM-dd HH:mm"
        return df.string(from: date)
    }

    // MARK: - Tab 3: AI Engine

    private var aiSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            GroupBox("模型服务商（BYOK，本地 0600 权限存储）") {
                VStack(alignment: .leading, spacing: 10) {
                    Picker("预设厂商", selection: Binding(
                        get: { controller.config.aiProvider },
                        set: { controller.applyPreset($0) }
                    )) {
                        ForEach(AIProviderPreset.allCases) { p in
                            Text(p.displayName).tag(p)
                        }
                    }
                    .pickerStyle(.segmented)

                    LabeledContent("Base URL") {
                        TextField("https://api.deepseek.com/v1", text: binding(\.aiBaseURL))
                            .textFieldStyle(.roundedBorder)
                    }
                    LabeledContent("Model") {
                        TextField("deepseek-chat", text: binding(\.aiModel))
                            .textFieldStyle(.roundedBorder)
                    }
                    LabeledContent("API Key") {
                        HStack {
                            if ui.showApiKey {
                                TextField("sk-...", text: binding(\.aiApiKey))
                                    .textFieldStyle(.roundedBorder)
                            } else {
                                SecureField("sk-...（Ollama 本地模式可留空）", text: binding(\.aiApiKey))
                                    .textFieldStyle(.roundedBorder)
                            }
                            Button(ui.showApiKey ? "隐藏" : "显示") { ui.showApiKey.toggle() }
                                .controlSize(.small)
                        }
                    }

                    HStack {
                        Button(controller.isTestingAI ? "测试中…" : "测试 AI 连接") {
                            Task { await controller.testAIConnection() }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(controller.isTestingAI)
                        Spacer()
                        Text("图片通知默认先用本机 Apple Vision 免费 OCR 再送模型")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                }
                .padding(8)
            }

            GroupBox("自动上云 vs 手机待确认 判定规则（可自定义）") {
                VStack(alignment: .leading, spacing: 6) {
                    TextEditor(text: binding(\.customClassificationRules))
                        .font(.system(size: 12.5))
                        .frame(height: 110)
                        .overlay(RoundedRectangle(cornerRadius: 6).stroke(Color.secondary.opacity(0.25)))
                    Text("提示：AI 会结合上述规则与当前日期，返回 auto_confirmed（立即上云并同步手机日历）或 pending（发到手机「空隙」等待确认）。")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
                .padding(8)
            }
        }
    }

    // MARK: - Tab 4: Capture & Filter

    private var filterSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            GroupBox("长文自动切窗复制与避让设置") {
                VStack(alignment: .leading, spacing: 10) {
                    Toggle("收到被截断 / 长文通知时，自动切到微信 OCR 定位并右键复制全文", isOn: binding(\.autoSwitchWeChatForLongText))
                    Toggle("息屏期间收到长文临时亮屏抓取全文，处理完成后自动关闭显示器（pmset displaysleepnow）", isOn: binding(\.reSleepDisplayAfterFetch))
                    HStack {
                        Text("操作避让：等待键鼠空闲 \(Int(controller.config.idleWaitSeconds)) 秒后再切窗")
                            .font(.system(size: 13))
                        Slider(value: binding(\.idleWaitSeconds), in: 0...10, step: 1)
                            .frame(width: 200)
                    }
                    Toggle("启用系统通知库（usernoted）只读补漏（需授予完全磁盘访问权限）", isOn: binding(\.enableUsernotedFallback))
                    Toggle("启用本地零 Token 关键词与时间特征预筛（强烈建议开启，过滤普通闲聊）", isOn: binding(\.enableLocalPreFilter))
                    Divider()
                    Toggle("启用前后文联想（向 AI 额外附带同一会话前后各最多 2 条消息）", isOn: binding(\.enableContextWindow))
                    if controller.config.enableContextWindow {
                        HStack {
                            Text("后文补充等待窗口：\(Int(controller.config.followUpWaitSeconds)) 秒（收满 2 条自动提前触发）")
                                .font(.system(size: 13))
                            Slider(value: binding(\.followUpWaitSeconds), in: 0...20, step: 1)
                                .frame(width: 180)
                        }
                    }
                }
                .padding(8)
            }

            GroupBox("微信会话黑白名单") {
                VStack(alignment: .leading, spacing: 10) {
                    Picker("监听范围", selection: binding(\.filterMode)) {
                        ForEach(FilterMode.allCases) { m in
                            Text(m.label).tag(m)
                        }
                    }
                    .pickerStyle(.segmented)

                    let isWhitelist = controller.config.filterMode == .whitelistOnly
                    let currentList = isWhitelist ? controller.config.whitelistSenders : controller.config.blacklistSenders

                    HStack {
                        TextField(isWhitelist ? "输入要监听的群名或联系人关键词" : "输入要屏蔽的群名或联系人关键词", text: $ui.newListEntry)
                            .textFieldStyle(.roundedBorder)
                        Button("添加") {
                            let val = ui.newListEntry.trimmingCharacters(in: .whitespacesAndNewlines)
                            guard !val.isEmpty else { return }
                            var next = controller.config
                            if isWhitelist {
                                if !next.whitelistSenders.contains(val) { next.whitelistSenders.append(val) }
                            } else {
                                if !next.blacklistSenders.contains(val) { next.blacklistSenders.append(val) }
                            }
                            controller.saveConfig(next, applyServices: false)
                            ui.newListEntry = ""
                        }
                    }

                    if currentList.isEmpty {
                        Text(isWhitelist ? "白名单为空（白名单模式下暂不处理任何会话，请先添加关键词）" : "黑名单为空（当前监听全部微信通知）")
                            .font(.caption)
                            .foregroundColor(.secondary)
                    } else {
                        ForEach(currentList, id: \.self) { entry in
                            HStack {
                                Text(entry).font(.system(size: 13))
                                Spacer()
                                Button("移除") {
                                    var next = controller.config
                                    if isWhitelist {
                                        next.whitelistSenders.removeAll { $0 == entry }
                                    } else {
                                        next.blacklistSenders.removeAll { $0 == entry }
                                    }
                                    controller.saveConfig(next, applyServices: false)
                                }
                                .controlSize(.small)
                            }
                            .padding(.vertical, 2)
                        }
                    }
                }
                .padding(8)
            }
        }
    }

    // MARK: - Tab 5: Cloud Binding

    private var cloudBindSection: some View {
        VStack(alignment: .leading, spacing: 14) {
            GroupBox("一键粘贴绑定口令（与手机端空隙共用同一令牌）") {
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        TextField("freeslot://bind?endpoint=...&token=...&page=...", text: $ui.bindInput)
                            .textFieldStyle(.roundedBorder)
                        Button("从剪贴板导入") {
                            let clip = NSPasteboard.general.string(forType: .string) ?? ""
                            ui.bindInput = clip
                            _ = controller.importBindURI(clip)
                        }
                        Button("解析导入") {
                            _ = controller.importBindURI(ui.bindInput)
                        }
                        .buttonStyle(.borderedProminent)
                    }
                    Text("在你的网页后台「日程同步」点击复制绑定口令，粘贴到此处即可与手机端共用同一套云端通道。")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
                .padding(8)
            }

            GroupBox("手动连接配置") {
                VStack(alignment: .leading, spacing: 10) {
                    LabeledContent("同步接口") {
                        TextField("https://example.com/api/schedule/sync", text: binding(\.syncEndpoint))
                            .textFieldStyle(.roundedBorder)
                    }
                    LabeledContent("Sync Token") {
                        HStack {
                            if ui.showSyncToken {
                                TextField("fs_...", text: binding(\.syncToken))
                                    .textFieldStyle(.roundedBorder)
                            } else {
                                SecureField("fs_...", text: binding(\.syncToken))
                                    .textFieldStyle(.roundedBorder)
                            }
                            Button(ui.showSyncToken ? "隐藏" : "显示") { ui.showSyncToken.toggle() }
                                .controlSize(.small)
                        }
                    }
                    LabeledContent("公开日程页") {
                        TextField("https://example.com/schedule/", text: binding(\.previewPageUrl))
                            .textFieldStyle(.roundedBorder)
                    }
                    HStack {
                        Button(controller.isTestingCloud ? "测试中…" : "测试云端连接") {
                            Task { await controller.testCloudConnection() }
                        }
                        .buttonStyle(.borderedProminent)
                        .disabled(controller.isTestingCloud)

                        if !controller.config.previewPageUrl.isEmpty,
                           let url = URL(string: controller.config.previewPageUrl) {
                            Button("打开日程网页") {
                                NSWorkspace.shared.open(url)
                            }
                        }
                        Spacer()
                        Toggle("登录时自动启动", isOn: binding(\.launchAtLogin))
                    }
                }
                .padding(8)
            }
        }
    }

    private var footerStatusBar: some View {
        HStack {
            Circle()
                .fill(controller.config.isCloudBound && controller.config.isAIConfigured ? Color.green : Color.orange)
                .frame(width: 8, height: 8)
            Text(controller.statusBanner)
                .font(.caption)
                .foregroundColor(.secondary)
                .lineLimit(1)
            Spacer()
            Text("v1.0.0")
                .font(.caption2.monospacedDigit())
                .foregroundColor(.secondary)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .background(Color(nsColor: .windowBackgroundColor))
    }

    private func binding<T>(_ keyPath: WritableKeyPath<AppConfig, T>) -> Binding<T> {
        Binding(
            get: { controller.config[keyPath: keyPath] },
            set: { val in
                var next = controller.config
                next[keyPath: keyPath] = val
                controller.saveConfig(next, applyServices: false)
            }
        )
    }
}
