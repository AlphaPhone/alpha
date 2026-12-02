// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "AlphaMac",
    platforms: [
        .macOS(.v14),
    ],
    products: [
        .library(
            name: "AlphaMacCore",
            targets: ["AlphaMacCore"]
        ),
        .executable(
            name: "AlphaMac",
            targets: ["AlphaMac"]
        ),
    ],
    targets: [
        .target(
            name: "AlphaMacCore",
            dependencies: [],
            linkerSettings: [
                .linkedFramework("AppKit"),
                .linkedFramework("ApplicationServices"),
                .linkedFramework("Carbon"),
                .linkedFramework("CoreGraphics"),
                .linkedFramework("CoreImage"),
                .linkedFramework("Network"),
                .linkedFramework("Security"),
                .linkedFramework("WebKit"),
            ]
        ),
        .executableTarget(
            name: "AlphaMac",
            dependencies: ["AlphaMacCore"],
            linkerSettings: [
                .linkedFramework("AppKit"),
                .linkedFramework("SwiftUI"),
                .linkedFramework("WebKit"),
            ]
        ),
        .testTarget(
            name: "AlphaMacCoreTests",
            dependencies: ["AlphaMacCore"]
        ),
    ]
)
