import java.util.Properties
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// Patched floors for transitive libraries on the build's own plugin classpath
// (pulled in by the Android Gradle plugin and friends, not shipped in the app).
// Dependabot reports them against settings.gradle.kts; the plugins pin older
// versions, so raise them here. `strictly` would fail the build if a plugin ever
// needed something older; `require` just lifts the floor.
buildscript {
    dependencies {
        constraints {
            classpath("org.bouncycastle:bcprov-jdk18on:1.85") // GHSA-574f / 9pwp / qp49
            classpath("org.bouncycastle:bcpkix-jdk18on:1.85") // GHSA-wg6q (needs >= 1.84)
            classpath("org.jdom:jdom2:2.0.6.1")               // GHSA-2363 (XXE)
            classpath("com.google.guava:guava:33.7.2-jre")    // GHSA-xxph
            classpath("org.bitbucket.b_c:jose4j:0.9.6")       // GHSA-3677
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.jetbrains.compose) apply false
}

// Same floors for the project's own configurations (lint tool, unit-test
// runtime, Robolectric's classpath), which the buildscript constraints above
// don't reach. Only raises; anything already newer is left alone.
allprojects {
    val patchedFloors = mapOf(
        "org.bouncycastle:bcprov-jdk18on" to "1.85",
        "org.bouncycastle:bcpkix-jdk18on" to "1.85",
        "org.jdom:jdom2" to "2.0.6.1",
        "com.google.guava:guava" to "33.7.2-jre",
        "org.bitbucket.b_c:jose4j" to "0.9.6",
    )
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            patchedFloors["${requested.group}:${requested.name}"]?.let { useVersion(it) }
        }
    }
}

// Resolve once per Gradle invocation, so compiling Android and desktop together
// cannot increment the same source counters twice. Release CI supplies the
// centrally allocated exact version and must not allocate again in Gradle.
val versionFile = file("version.properties")
val suppliedVersion = providers.gradleProperty("mcpservedVersion").orNull
    ?: providers.gradleProperty("desktopPackageVersion").orNull
val versionFields = Properties().apply { versionFile.inputStream().use { load(it) } }
val major = versionFields.getProperty("versionMajor").toInt()
val minor = versionFields.getProperty("versionMinor").toInt()
val newMinor = versionFields.getProperty("versionMinorLast", minor.toString()).toInt() != minor
val patch = if (newMinor) 0 else versionFields.getProperty("versionPatch").toInt()
val build = versionFields.getProperty("versionBuild").toInt()
val buildVerbs = listOf("assemble", "bundle", "install", "package", "compile", "test", "check", "lint", "verify", "connected", "run", "createDistributable")
val compiles = !gradle.startParameter.isDryRun && gradle.startParameter.taskNames.any { task ->
    val leaf = task.substringAfterLast(':').lowercase()
    leaf != "verifycloudflaredbinaries" && (leaf == "build" || buildVerbs.any { leaf.startsWith(it.lowercase()) })
}
val resolvedVersion = suppliedVersion ?: if (compiles) {
    val nextPatch = if (newMinor) 0 else Math.addExact(patch, 1)
    val nextBuild = Math.addExact(build, 1)
    require(nextBuild in 1..2_100_000_000)
    versionFields.setProperty("versionPatch", nextPatch.toString())
    versionFields.setProperty("versionBuild", nextBuild.toString())
    versionFields.setProperty("versionMinorLast", minor.toString())
    val temporary = Files.createTempFile(versionFile.parentFile.toPath(), "version-", ".tmp")
    try {
        Files.newOutputStream(temporary).use { versionFields.store(it, "Auto-incremented on compile") }
        Files.move(temporary, versionFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally { Files.deleteIfExists(temporary) }
    "$major.$minor.$nextPatch.$nextBuild"
} else "$major.$minor.$patch.$build"
require(resolvedVersion.split(".").size == 4 && resolvedVersion.split(".").all { it.matches(Regex("0|[1-9][0-9]*")) }) {
    "MCPserved version must be MAJOR.MINOR.PATCH.BUILD"
}
extra["mcpservedResolvedVersion"] = resolvedVersion
