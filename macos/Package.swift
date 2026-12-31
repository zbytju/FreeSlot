// swift-tools-version: 5.10
import PackageDescription

let package = Package(
    name: "FreeSlot",
    platforms: [
        .macOS(.v13)
    ],
    products: [
        .library(name: "FreeSlotCore", targets: ["FreeSlotCore"]),
        .executable(name: "FreeSlot", targets: ["FreeSlotApp"]),
        .executable(name: "FreeSlotCoreSelfTest", targets: ["FreeSlotCoreSelfTest"])
    ],
    targets: [
        .target(
            name: "FreeSlotCore",
            path: "Sources/FreeSlotCore",
            linkerSettings: [
                .linkedFramework("Foundation"),
                .linkedLibrary("sqlite3")
            ]
        ),
        .executableTarget(
            name: "FreeSlotApp",
            dependencies: ["FreeSlotCore"],
            path: "Sources/FreeSlotApp",
            linkerSettings: [
                .linkedFramework("AppKit"),
                .linkedFramework("SwiftUI"),
                .linkedFramework("Foundation"),
                .linkedFramework("ApplicationServices"),
                .linkedFramework("Vision"),
                .linkedFramework("UserNotifications"),
                .linkedLibrary("sqlite3")
            ]
        ),
        .executableTarget(
            name: "FreeSlotCoreSelfTest",
            dependencies: ["FreeSlotCore"],
            path: "Sources/FreeSlotCoreSelfTest"
        )
    ]
)
