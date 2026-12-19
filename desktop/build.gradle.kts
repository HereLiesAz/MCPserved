import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.bundling.Zip

val skillSourceDir = rootProject.layout.projectDirectory.dir(".agents/skills/android-avd-mcpserved")

tasks.register<Zip>("packageSkillBundle") {
    group = "distribution"
    description = "Packages the android-avd-mcpserved skill bundle as a standalone zip asset."
    from(skillSourceDir)
    into("android-avd-mcpserved")
    archiveFileName.set("android-avd-mcpserved.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))

    val skillFile = skillSourceDir.file("SKILL.md").asFile
    doFirst {
        require(skillFile.isFile) {
            "Missing skill definition at $skillFile"
        }
    }
}


tasks.register<Exec>("installSkillBundle") {
    group = "distribution"
    description = "Installs the android-avd-mcpserved skill bundle into local AI host directories."
    dependsOn("packageSkillBundle")
    val isWindows = System.getProperty("os.name").lowercase().contains("win")
    val scriptsDir = rootProject.layout.projectDirectory.dir("scripts").asFile
    if (isWindows) {
        commandLine(
            "powershell",
            "-NoProfile",
            "-ExecutionPolicy", "Bypass",
            "-File", scriptsDir.resolve("install-skill.ps1").absolutePath,
            "-Scope", "Global"
        )
    } else {
        commandLine(
            "bash",
            scriptsDir.resolve("install-skill.sh").absolutePath,
            "--scope", "global"
        )
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
}

kotlin {
    jvmToolchain(21)
    sourceSets.named("main") {
        kotlin.srcDir(rootProject.file("shared/oauth/src/main/kotlin"))
        kotlin.srcDir(rootProject.file("shared/session/src/main/kotlin"))
        kotlin.srcDir(rootProject.file("shared/tunnel/src/main/kotlin"))
    }
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.foundation)
    implementation(compose.material3)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.serialization.json)
    // Public tunnel discovery and probes share Android's multi-address HTTPS transport.
    implementation(libs.okhttp)

    // Shared with the Android side: X25519 / HKDF / ChaCha20-Poly1305 so the
    // sealed-frame wire format matches byte for byte.
    implementation(libs.bouncycastle)
    // QR rendering for the pairing screen.
    implementation(libs.zxing.core)
    // mDNS / DNS-SD: browse for devices the phone advertises over the LAN.
    implementation(libs.jmdns)
    testImplementation(libs.junit)
}

/**
 * Public product version is MAJOR.MINOR.PATCH.BUILD, shared by every platform.
 * Windows MSI has only three numeric fields; encode its lifetime build in the
 * third field rather than adding a second, unrelated CI run counter.
 */
val desktopPackageVersion = rootProject.extra["mcpservedResolvedVersion"] as String
val desktopVersionParts = desktopPackageVersion.split(".")
val desktopShortVersion = desktopVersionParts.take(3).joinToString(".")
val desktopBuildNumber = desktopVersionParts[3].toInt()
val windowsBuildField = desktopBuildNumber
require(windowsBuildField in 1..65535) { "Windows Installer build field exceeds 65535: $windowsBuildField" }
val windowsInstallerVersion = "${desktopVersionParts[0]}.${desktopVersionParts[1]}.$windowsBuildField"
val macInstallerBuildVersion = "${maxOf(1, desktopBuildNumber)}.0.0"
// jpackage validates --app-version as CFBundleVersion before using Compose's
// generated Info.plist. The placeholder is macOS-only and never a release version.
val macJpackageVersion = if (desktopVersionParts[0] == "0") "1.0.0" else desktopShortVersion
val desktopNativeVersion = when {
    System.getProperty("os.name").startsWith("Windows", ignoreCase = true) -> windowsInstallerVersion
    System.getProperty("os.name").startsWith("Mac", ignoreCase = true) -> macJpackageVersion
    else -> desktopPackageVersion
}

// Stage a verified native helper in the installed app resources, not on the user's PATH.
val cloudflaredResources = layout.buildDirectory.dir("generated/cloudflared")
val prepareCloudflared = tasks.register<Exec>("prepareCloudflared") {
    val script = layout.projectDirectory.file("prepare_cloudflared.py")
    inputs.file(script)
    inputs.property("os", System.getProperty("os.name"))
    inputs.property("arch", System.getProperty("os.arch"))
    outputs.dir(cloudflaredResources)
    val python = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "python" else "python3"
    commandLine(python, script.asFile.absolutePath, cloudflaredResources.get().asFile.absolutePath)
}
// Compose takes exactly one appResourcesRootDir, so merge the checked-in resources
// with the generated cloudflared helper. (Setting both on the property made the last
// assignment win and silently dropped cloudflared from the installers.)
val stagedAppResources = layout.buildDirectory.dir("generated/appResources")
val stageAppResources = tasks.register<Sync>("stageAppResources") {
    // appResources/common is filled by syncAvdHostScripts (declared further down).
    dependsOn(prepareCloudflared, "syncAvdHostScripts")
    from(cloudflaredResources)
    from(layout.projectDirectory.dir("appResources"))
    into(stagedAppResources)
}
tasks.matching { it.name == "prepareAppResources" }.configureEach {
    dependsOn(stageAppResources)
}

// The relay Worker the desktop deploys to the user's own Cloudflare account is the same
// file relay/cloudflare ships; copy it into the jar instead of keeping a second copy.
val relayWorkerResources = layout.buildDirectory.dir("generated/relayWorker")
val syncRelayWorker = tasks.register<Sync>("syncRelayWorker") {
    from(rootProject.layout.projectDirectory.file("relay/cloudflare/worker.js"))
    into(relayWorkerResources.map { it.dir("relay") })
}
sourceSets.named("main") { resources.srcDir(relayWorkerResources) }
tasks.named("processResources") { dependsOn(syncRelayWorker) }

compose.desktop {
    application {
        mainClass = "com.hereliesaz.mcpserved.desktop.MainKt"

        // A user's JAVA_TOOL_OPTIONS / _JAVA_OPTIONS may carry flags this JVM no longer
        // knows (CMS, MaxPermSize, ...). Unrecognized options then abort JVM creation, and
        // the Windows launcher can only say "Failed to launch JVM". Ignore them instead.
        // verify_packages.py exercises this with a hostile JAVA_TOOL_OPTIONS.
        jvmArgs += "-XX:+IgnoreUnrecognizedVMOptions"

        nativeDistributions {
            // Deb + Rpm cover the common Linux packaging; Dmg and Msi are the
            // native installers macOS and Windows users expect. The matching CI
            // job runs on each OS because jpackage can only build for the host it
            // runs on.
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "MCPserved"
            appResourcesRootDir.set(stagedAppResources)

            packageVersion = desktopShortVersion
            description = "Desktop MCP server for MCPserved — control an authorized Android device"
            vendor = "hereliesaz"
            copyright = "© hereliesaz"

            // java.net.http: the opt-in relay path's WebSocket client (RelayFrameStream).
            modules("java.naming", "java.management", "jdk.crypto.ec", "java.net.http", "jdk.httpserver")

            // The launcher icon is derived from the Android app's, so the phone
            // and the desktop present the same mark. jpackage wants a different
            // container per OS: .png (Linux), .ico (Windows), .icns (macOS).
            linux {
                shortcut = true
                packageVersion = desktopPackageVersion
                menuGroup = "Development"
                iconFile.set(project.file("icons/icon.png"))
            }
            windows {
                packageVersion = windowsInstallerVersion
                menuGroup = "MCPserved"
                // A stable UUID keeps upgrades in place instead of installing
                // side-by-side copies.
                upgradeUuid = "6f3a1c2e-8d54-4f2b-9a1d-2c7e5b0d9f11"
                iconFile.set(project.file("icons/icon.ico"))
            }
            macOS {
                packageVersion = macJpackageVersion
                bundleID = "com.hereliesaz.mcpserved.desktop"
                // CFBundleVersion is a positive build identifier, not the product major.
                packageBuildVersion = macInstallerBuildVersion
                iconFile.set(project.file("icons/icon.icns"))
            }
        }
    }
}

// Restore public macOS version before packaging the app image into a DMG.
// The current desktop build has no Developer ID signing; refresh the ad-hoc
// signature after changing Info.plist, without modifying nested runtime signatures.
// Once production signing is configured, this must run before Developer ID signing.
if (System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) {
    val bundle = layout.buildDirectory.dir("compose/binaries/main/app/MCPserved.app").get().asFile.absolutePath
    val visibleVersion = desktopShortVersion
    val bundleBuildVersion = macInstallerBuildVersion
    tasks.matching { it.name == "createDistributable" }.configureEach {
        inputs.property("mcpservedPublicMacVersion", visibleVersion)
        inputs.property("mcpservedMacBuildVersion", bundleBuildVersion)
        doLast {
            val plist = "$bundle/Contents/Info.plist"
            for (command in listOf(
                listOf("/usr/libexec/PlistBuddy", "-c", "Set :CFBundleShortVersionString $visibleVersion", plist),
                listOf("/usr/libexec/PlistBuddy", "-c", "Set :CFBundleVersion $bundleBuildVersion", plist),
                listOf("/usr/bin/codesign", "--force", "--sign", "-", "--timestamp=none", "--preserve-metadata=entitlements,flags", bundle),
                listOf("/usr/bin/codesign", "--verify", "--strict", bundle),
            )) {
                check(ProcessBuilder(command).inheritIO().start().waitFor() == 0) {
                    "Failed to restore the public macOS bundle version: ${command.first()}"
                }
            }
        }
    }
}

// Windows Installer must lay down all private application files on upgrade,
// including unversioned JARs with identities shared by the preceding build.
if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
    val configureMsi = layout.projectDirectory.file("configure_windows_msi.ps1")
    val msiDirectory = layout.buildDirectory.dir("compose/binaries/main/msi")
    // Capture a plain value in the task action, rather than the Gradle script instance.
    val msiVersionSuffix = "-$windowsInstallerVersion"
    tasks.matching { it.name == "packageMsi" }.configureEach {
        inputs.file(configureMsi)
        doLast {
            val msi = msiDirectory.get().asFile.listFiles().orEmpty()
                .single { it.isFile && it.extension.equals("msi", ignoreCase = true) && it.nameWithoutExtension.endsWith(msiVersionSuffix) }
            check(ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-File", configureMsi.asFile.absolutePath, "-Msi", msi.absolutePath,
            ).inheritIO().start().waitFor() == 0) { "Failed to configure Windows Installer file replacement." }
        }
    }
}

// jpackage's Linux launcher omits the X11 window class needed by the Ubuntu dock.
if (System.getProperty("os.name") == "Linux") {
    val configureDeb = layout.projectDirectory.file("configure_linux_deb.py").asFile
    val packageRoot = layout.buildDirectory.dir("compose/binaries/main")
    val installerVersion = desktopNativeVersion
    tasks.matching { it.name == "packageDeb" }.configureEach {
        inputs.file(configureDeb)
        inputs.file(layout.projectDirectory.file("verify_packages.py"))
        doLast {
            check(ProcessBuilder(
                "python3", configureDeb.absolutePath, packageRoot.get().asFile.absolutePath, installerVersion,
            ).inheritIO().start().waitFor() == 0) { "Failed to configure Ubuntu desktop integration." }
        }
    }
}

// Exercise the actual installer payload on CI's native OS, not only JVM classes.
// Keep local packaging independent of Python; developers can opt in after packaging.
val smokeDesktopPackages = tasks.register<Exec>("smokeDesktopPackages") {
    group = "verification"
    description = "Extract native installers and verify the live Quick Tunnel and packaged MCP stdio handshake."
    val python = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "python" else "python3"
    commandLine(
        python,
        layout.projectDirectory.file("verify_packages.py").asFile.absolutePath,
        layout.buildDirectory.dir("compose/binaries/main").get().asFile.absolutePath,
        desktopNativeVersion,
        desktopPackageVersion,
        macInstallerBuildVersion,
    )
}
if (providers.environmentVariable("CI").orNull == "true") {
    tasks.matching { it.name == "packageDistributionForCurrentOS" }.configureEach {
        finalizedBy(smokeDesktopPackages)
    }
}
val syncAvdHostScripts = tasks.register<Copy>("syncAvdHostScripts") {
    from(rootProject.layout.projectDirectory.file("scripts/up.ps1"))
    from(rootProject.layout.projectDirectory.file(".agents/skills/android-avd-mcpserved/scripts/connect-or-boot.sh"))
    into(layout.projectDirectory.dir("appResources/common"))
}

tasks.matching {
    it.name == "prepareAppResources" || it.name == "processResources"
}.configureEach {
    dependsOn(syncAvdHostScripts)
}
