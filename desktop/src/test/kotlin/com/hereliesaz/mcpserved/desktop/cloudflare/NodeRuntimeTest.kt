package com.hereliesaz.mcpserved.desktop.cloudflare

import org.junit.Assert.*
import org.junit.Test

class NodeRuntimeTest {
    @Test fun picksThePinnedAssetPerPlatform() {
        assertEquals("node-v${NodeRuntime.PIN_VERSION}-linux-x64.tar.gz", NodeRuntime.assetFor("Linux", "amd64")?.file)
        assertEquals("node-v${NodeRuntime.PIN_VERSION}-darwin-arm64.tar.gz", NodeRuntime.assetFor("Mac OS X", "aarch64")?.file)
        assertEquals("node-v${NodeRuntime.PIN_VERSION}-win-x64.zip", NodeRuntime.assetFor("Windows 11", "amd64")?.file)
        assertEquals("node-v${NodeRuntime.PIN_VERSION}-win-arm64.zip", NodeRuntime.assetFor("Windows 11", "aarch64")?.file)
    }

    @Test fun refusesPlatformsNodeDoesNotShip() {
        assertNull(NodeRuntime.assetFor("FreeBSD", "amd64"))
        assertNull(NodeRuntime.assetFor("Linux", "riscv64"))
    }

    @Test fun everyPinnedDigestIsAFullSha256() {
        listOf("Linux" to "amd64", "Linux" to "aarch64", "Mac OS X" to "amd64", "Mac OS X" to "aarch64",
            "Windows 11" to "amd64", "Windows 11" to "aarch64").forEach { (os, arch) ->
            val a = requireNotNull(NodeRuntime.assetFor(os, arch)) { "$os/$arch" }
            assertTrue(a.sha256, Regex("[0-9a-f]{64}").matches(a.sha256))
        }
    }

    @Test fun readsNodeMajorVersion() {
        assertEquals(22, NodeRuntime.majorVersion("v22.18.0\n"))
        assertEquals(26, NodeRuntime.majorVersion("v26.15.1"))
        assertNull(NodeRuntime.majorVersion("command not found"))
    }

    @Test fun archiveDirNameMatchesTheExtractedFolder() {
        assertEquals("node-v${NodeRuntime.PIN_VERSION}-win-x64", NodeRuntime.assetFor("Windows 11", "amd64")?.dirName)
        assertEquals("node-v${NodeRuntime.PIN_VERSION}-linux-x64", NodeRuntime.assetFor("Linux", "amd64")?.dirName)
    }
}
