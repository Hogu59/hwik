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
        // 메뉴 막대에 계속 떠 있으므로 메모리를 적게 쓰게 한다. 기본값은 전송이 끝난 뒤에도 힙을 크게 잡아 둔다.
        // C1 컴파일러만 쓰면 더 줄지만 암호화 가속이 빠져 전송이 10배 넘게 느려진다.
        jvmArgs("-XX:+UseSerialGC", "-Xms16m", "-Xmx256m")

        nativeDistributions {
            targetFormats(TargetFormat.Dmg)
            packageName = "Hwik"
            packageVersion = "1.1.0"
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
