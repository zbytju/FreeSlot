#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
APP_NAME="FreeSlot"
VERSION="1.0.0"
BUILD_NUM="10000"
BUILD_CONFIG="release"
INSTALL_APP=false
LAUNCH_APP=false
RUN_TESTS=false
UNIVERSAL=false

for arg in "$@"; do
    case "$arg" in
        debug|release) BUILD_CONFIG="$arg" ;;
        --install) INSTALL_APP=true ;;
        --launch) LAUNCH_APP=true ;;
        --test) RUN_TESTS=true ;;
        --universal) UNIVERSAL=true ;;
        --native) UNIVERSAL=false ;;
        *)
            echo "Unknown argument: $arg" >&2
            exit 1
            ;;
    esac
done

cd "$ROOT_DIR"

if $RUN_TESTS; then
    echo "==> Running FreeSlotCoreSelfTest..."
    swift run FreeSlotCoreSelfTest
fi

APP_DIR="$ROOT_DIR/dist/${APP_NAME}.app"
CONTENTS="$APP_DIR/Contents"
rm -rf "$APP_DIR"
mkdir -p "$CONTENTS/MacOS" "$CONTENTS/Resources"

if $UNIVERSAL; then
    echo "==> Building ${APP_NAME} v${VERSION} (${BUILD_CONFIG}, Universal arm64 + x86_64)..."
    swift build -c "$BUILD_CONFIG" --arch arm64 --arch x86_64 --product "$APP_NAME"
    BIN_PATH="$(swift build -c "$BUILD_CONFIG" --arch arm64 --arch x86_64 --show-bin-path)/${APP_NAME}"
else
    echo "==> Building ${APP_NAME} v${VERSION} (${BUILD_CONFIG}, native $(uname -m))..."
    swift build -c "$BUILD_CONFIG" --product "$APP_NAME"
    BIN_PATH="$(swift build -c "$BUILD_CONFIG" --show-bin-path)/${APP_NAME}"
fi

cp "$BIN_PATH" "$CONTENTS/MacOS/${APP_NAME}"
chmod +x "$CONTENTS/MacOS/${APP_NAME}"

# Generate native macOS AppIcon.icns matching FreeSlot brand palette
ICONSET_DIR="$ROOT_DIR/.build/AppIcon.iconset"
rm -rf "$ICONSET_DIR"
mkdir -p "$ICONSET_DIR"

swift - "$ICONSET_DIR" << 'SWIFT_EOF'
import AppKit
import Foundation

let outDir = CommandLine.arguments[1]
let sizes: [(String, CGFloat)] = [
    ("icon_16x16.png", 16), ("icon_16x16@2x.png", 32),
    ("icon_32x32.png", 32), ("icon_32x32@2x.png", 64),
    ("icon_128x128.png", 128), ("icon_128x128@2x.png", 256),
    ("icon_256x256.png", 256), ("icon_256x256@2x.png", 512),
    ("icon_512x512.png", 512), ("icon_512x512@2x.png", 1024),
]

for (name, px) in sizes {
    guard let rep = NSBitmapImageRep(
        bitmapDataPlanes: nil, pixelsWide: Int(px), pixelsHigh: Int(px),
        bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
        colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0
    ) else { continue }
    rep.size = NSSize(width: px, height: px)

    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)

    let rect = NSRect(x: 0, y: 0, width: px, height: px)
    let cardRect = rect.insetBy(dx: px * 0.08, dy: px * 0.08)
    let cardPath = NSBezierPath(roundedRect: cardRect, xRadius: px * 0.22, yRadius: px * 0.22)

    let gradient = NSGradient(
        colors: [
            NSColor(calibratedRed: 0.345, green: 0.337, blue: 0.839, alpha: 1.0),
            NSColor(calibratedRed: 0.486, green: 0.227, blue: 0.929, alpha: 1.0),
            NSColor(calibratedRed: 0.063, green: 0.725, blue: 0.506, alpha: 1.0),
        ]
    )
    gradient?.draw(in: cardPath, angle: -45)

    // Minimal white schedule card inside
    let inner = NSRect(x: px * 0.22, y: px * 0.24, width: px * 0.56, height: px * 0.46)
    NSColor.white.withAlphaComponent(0.95).setFill()
    NSBezierPath(roundedRect: inner, xRadius: px * 0.08, yRadius: px * 0.08).fill()

    // Busy red slot bar
    NSColor(calibratedRed: 0.937, green: 0.267, blue: 0.267, alpha: 1.0).setFill()
    NSBezierPath(roundedRect: NSRect(x: px * 0.28, y: px * 0.48, width: px * 0.28, height: px * 0.10), xRadius: px * 0.04, yRadius: px * 0.04).fill()

    // Tentative amber dot
    NSColor(calibratedRed: 0.961, green: 0.620, blue: 0.043, alpha: 1.0).setFill()
    NSBezierPath(roundedRect: NSRect(x: px * 0.60, y: px * 0.48, width: px * 0.12, height: px * 0.10), xRadius: px * 0.04, yRadius: px * 0.04).fill()

    // Free emerald slot bar
    NSColor(calibratedRed: 0.063, green: 0.725, blue: 0.506, alpha: 1.0).setFill()
    NSBezierPath(roundedRect: NSRect(x: px * 0.28, y: px * 0.32, width: px * 0.44, height: px * 0.10), xRadius: px * 0.04, yRadius: px * 0.04).fill()

    NSGraphicsContext.restoreGraphicsState()
    if let png = rep.representation(using: .png, properties: [:]) {
        try? png.write(to: URL(fileURLWithPath: "\(outDir)/\(name)"))
    }
}
SWIFT_EOF

iconutil -c icns "$ICONSET_DIR" -o "$CONTENTS/Resources/AppIcon.icns"
rm -rf "$ICONSET_DIR"

cat > "$CONTENTS/Info.plist" << PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>zh_CN</string>
    <key>CFBundleDisplayName</key>
    <string>空隙 FreeSlot</string>
    <key>CFBundleExecutable</key>
    <string>${APP_NAME}</string>
    <key>CFBundleIconFile</key>
    <string>AppIcon</string>
    <key>CFBundleIdentifier</key>
    <string>com.freeslot.macos</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>${APP_NAME}</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>${VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${BUILD_NUM}</string>
    <key>LSMinimumSystemVersion</key>
    <string>13.0</string>
    <key>LSUIElement</key>
    <true/>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSAppleEventsUsageDescription</key>
    <string>用于在收到长文日程通知时切换到微信并复制完整正文。</string>
</dict>
</plist>
PLIST

resolve_local_sign_identity() {
    if [ -n "${SIGN_IDENTITY:-}" ]; then
        echo "$SIGN_IDENTITY"
        return
    fi
    local found
    found="$(security find-identity -p codesigning 2>/dev/null | sed -n 's/.*"\(.*Local Dev.*\)".*/\1/p' | head -n 1 || true)"
    if [ -n "$found" ]; then
        echo "$found"
    else
        echo "-"
    fi
}

LOCAL_SIGN="$(resolve_local_sign_identity)"
echo "==> Signing ${APP_DIR} with identity: ${LOCAL_SIGN}..."
codesign --force --deep --sign "$LOCAL_SIGN" "$APP_DIR"
lipo -info "$CONTENTS/MacOS/${APP_NAME}"
echo "==> Built: ${APP_DIR}"

if $INSTALL_APP; then
    echo "==> Installing to /Applications/${APP_NAME}.app..."
    pkill -x "$APP_NAME" 2>/dev/null || true
    rm -rf "/Applications/${APP_NAME}.app"
    ditto "$APP_DIR" "/Applications/${APP_NAME}.app"
    codesign --force --deep --sign "$LOCAL_SIGN" "/Applications/${APP_NAME}.app"
    echo "==> Installed: /Applications/${APP_NAME}.app (signed with: ${LOCAL_SIGN})"
fi

if $LAUNCH_APP; then
    if $INSTALL_APP; then
        open "/Applications/${APP_NAME}.app"
    else
        open "$APP_DIR"
    fi
    echo "==> Launched ${APP_NAME}."
fi
