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

    fun originIn(line: String): String? = pattern.findAll(line)
        .map { it.value.lowercase(java.util.Locale.ROOT) }
        .firstOrNull { it != "https://api.trycloudflare.com" }
}
