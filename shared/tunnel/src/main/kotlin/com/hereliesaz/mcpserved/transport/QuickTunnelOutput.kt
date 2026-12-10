package com.hereliesaz.mcpserved.transport

/**
 * Extracts the assigned Quick Tunnel origin from cloudflared's output.
 * The provisioning API is not a tunnel and URL suffixes must end at a
 * hostname boundary. Supports both plain and JSON log lines.
 */
object QuickTunnelOutput {
    private val pattern = Regex(
        """https://[a-z0-9-]+\.trycloudflare\.com(?=$|[\s|"'<>),/])""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The pinned desktop helper announces its assigned URL on its own table
     * row. Other logged URLs (including error details) are not announcements.
     */
    fun assignedOriginIn(message: String): String? {
        val row = message.trim().removeSurrounding("|").trim()
        return originIn(row)?.takeIf { row.equals(it, ignoreCase = true) }
    }

    /** Exact successful edge-registration message from cloudflared's observer. */
    fun isRegistered(message: String): Boolean = message.trim() == "Registered tunnel connection"

    fun originIn(line: String): String? = pattern.findAll(line)
        .map { it.value.lowercase(java.util.Locale.ROOT) }
        .firstOrNull { it != "https://api.trycloudflare.com" }
}
