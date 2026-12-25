import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(projects.shared)
    implementation(libs.compose.components.resources)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "io.github.hogu59.hwik.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = "Hwik"
            packageVersion = "1.0.0"
            macOS {
                bundleID = "io.github.hogu59.hwik"
                dockName = "휙"
                iconFile.set(project.file("icon.icns"))
                infoPlist {
                    extraKeysRawXml = """
                        <key>CFBundleDisplayName</key>
                        <string>휙</string>
                        <key>NSLocalNetworkUsageDescription</key>
                        <string>같은 Wi-Fi에 있는 기기를 찾고 파일을 주고받는 데 사용합니다.</string>
                    """.trimIndent()
                }
            }
        }
    }
}
