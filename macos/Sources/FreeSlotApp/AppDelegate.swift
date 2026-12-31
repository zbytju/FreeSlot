import AppKit
import Foundation
import SwiftUI

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate {

    private var statusItem: NSStatusItem!
    private var controller: FreeSlotController!
    private var mainWindow: NSWindow?

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        controller = FreeSlotController()
        setupStatusItem()
        // Show main window on launch when not yet fully configured so first-time setup is effortless
        if !controller.config.isCloudBound || !controller.config.isAIConfigured {
            openMainWindow()
        }
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        openMainWindow()
        return true
    }

    private func setupStatusItem() {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        if let btn = statusItem.button {
            let img = NSImage(systemSymbolName: "calendar.badge.clock", accessibilityDescription: "空隙 FreeSlot")
            img?.isTemplate = true
            btn.image = img
            btn.toolTip = "空隙 · FreeSlot macOS 伴侣"
            btn.target = self
            btn.action = #selector(onStatusBarClick(_:))
            btn.sendAction(on: [.leftMouseUp, .rightMouseUp])
        }
    }

    @objc private func onStatusBarClick(_ sender: NSStatusBarButton) {
        let event = NSApp.currentEvent
        if event?.type == .rightMouseUp || (event?.modifierFlags.contains(.control) == true) {
            let menu = buildContextMenu()
            menu.delegate = self
            statusItem.menu = menu
            statusItem.button?.performClick(nil)
        } else {
            openMainWindow()
        }
    }

    func menuDidClose(_ menu: NSMenu) {
        statusItem.menu = nil
    }

    private func buildContextMenu() -> NSMenu {
        let menu = NSMenu()
        let titleItem = NSMenuItem(
            title: controller.config.monitoringEnabled ? "空隙 · 微信通知监听中" : "空隙 · 监听已暂停",
            action: nil,
            keyEquivalent: ""
        )
        titleItem.isEnabled = false
        menu.addItem(titleItem)
        menu.addItem(.separator())

        let openItem = NSMenuItem(title: "打开主工作台…", action: #selector(openMainWindow), keyEquivalent: "o")
        openItem.target = self
        menu.addItem(openItem)

        let toggleItem = NSMenuItem(
            title: controller.config.monitoringEnabled ? "暂停微信监听" : "恢复微信监听",
            action: #selector(toggleMonitoring),
            keyEquivalent: ""
        )
        toggleItem.target = self
        menu.addItem(toggleItem)

        let pasteItem = NSMenuItem(title: "提炼当前剪贴板文本", action: #selector(analyzeClipboardNow), keyEquivalent: "v")
        pasteItem.target = self
        menu.addItem(pasteItem)

        menu.addItem(.separator())
        let quitItem = NSMenuItem(title: "退出空隙", action: #selector(quitApp), keyEquivalent: "q")
        quitItem.target = self
        menu.addItem(quitItem)
        return menu
    }

    @objc func openMainWindow() {
        if let win = mainWindow {
            win.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
            controller.refreshPermissions()
            return
        }
        let view = WorkbenchView(controller: controller)
        let hosting = NSHostingController(rootView: view)
        let win = NSWindow(contentViewController: hosting)
        win.title = "空隙 · FreeSlot macOS 伴侣"
        win.styleMask = [.titled, .closable, .miniaturizable, .resizable]
        win.setContentSize(NSSize(width: 820, height: 600))
        win.center()
        win.isReleasedWhenClosed = false
        mainWindow = win
        win.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    @objc private func toggleMonitoring() {
        var next = controller.config
        next.monitoringEnabled.toggle()
        controller.saveConfig(next)
    }

    @objc private func analyzeClipboardNow() {
        let txt = NSPasteboard.general.string(forType: .string) ?? ""
        guard !txt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            openMainWindow()
            controller.statusBanner = "剪贴板为空，无法提炼"
            return
        }
        controller.submitManualText(sender: "剪贴板快捷提炼", text: txt)
        openMainWindow()
    }

    @objc private func quitApp() {
        NSApp.terminate(nil)
    }
}
