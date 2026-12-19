package com.hereliesaz.mcpserved.desktop.cloudflare

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class RelaySettingsTest {
    @Test fun aNewPairingResetsTheEpochAndKeepsTheUrl() {
        val path = Files.createTempDirectory("rs").resolve("relay.json")
        RelaySettings.save(RelaySettings("wss://r.ada.workers.dev", epoch = 3), path)
        RelaySettings.resetEpoch(path)
        assertEquals(RelaySettings("wss://r.ada.workers.dev", 0), RelaySettings.load(path))
    }

    @Test fun resetWithNothingSavedDoesNothing() {
        val path = Files.createTempDirectory("rs").resolve("relay.json")
        RelaySettings.resetEpoch(path)
        assertFalse(Files.exists(path))
    }
}
