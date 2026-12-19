package com.hereliesaz.mcpserved.desktop.cloudflare

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

/**
 * The user's own relay, remembered after [RelayDeployer] sets it up so nothing has to be
 * typed again. Lives beside `pairing.json`; holds no secret (the room is derived from the
 * pairing and the Worker address is not a credential).
 */
@Serializable
data class RelaySettings(val url: String, val epoch: Int = 0) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        val defaultPath: Path = Path.of(System.getProperty("user.home"), ".config", "mcpserved", "relay.json")

        fun load(path: Path = defaultPath): RelaySettings? =
            runCatching { json.decodeFromString<RelaySettings>(Files.readString(path)) }.getOrNull()
                ?.takeIf { it.url.startsWith("wss://") }

        fun save(settings: RelaySettings, path: Path = defaultPath) {
            Files.createDirectories(path.parent)
            Files.writeString(path, json.encodeToString(serializer(), settings))
        }

        /**
         * A new pairing starts a fresh derivation on both ends, so the rotation epoch goes back
         * to zero (the phone does the same when it pairs). Without this a phone that had rotated
         * its room would land in a different room than the desktop after re-pairing.
         */
        fun resetEpoch(path: Path = defaultPath) {
            load(path)?.takeIf { it.epoch != 0 }?.let { save(it.copy(epoch = 0), path) }
        }

        /** A Worker's `https://` address as the `wss://` URL the relay clients dial. */
        fun wssFrom(workerUrl: String): String = "wss://" + workerUrl.removePrefix("https://").trimEnd('/')
    }
}
